package com.droiddeck.launcher.session

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import com.droiddeck.launcher.BuildConfig
import com.droiddeck.launcher.gpu.GpuInfo
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

object GitHubCompat {
    const val REPO = "varbara/DroidDeck-Compat"
    private const val RAW_BASE = "https://raw.githubusercontent.com/$REPO/main"
    private const val ISSUES_NEW = "https://github.com/$REPO/issues/new"
    private const val TIMEOUT_MS = 8000

    data class RemoteConfig(
        val file: String,
        val path: String,
        val gameName: String,
        val device: String,
        val gpu: String,
        val driver: String,
        val exportedAt: Long,
        val store: String = "",
        val note: String = "",
    )

    private fun httpGet(url: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            requestMethod = "GET"
            setRequestProperty("User-Agent", "DroidDeck/${BuildConfig.VERSION_NAME}")
        }
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) error("HTTP $code")
            body
        } finally {
            conn.disconnect()
        }
    }

    fun fetchConfigs(scope: String, localGpu: String = ""): List<RemoteConfig> {
        val json = JSONObject(httpGet("$RAW_BASE/configs/index.json"))
        val arr = json.optJSONObject("games")?.optJSONArray(scope) ?: return emptyList()
        val gpu = localGpu.trim().ifEmpty { runCatching { GpuInfo.detect().name }.getOrDefault("") }.lowercase()
        return buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val path = obj.optString("path", "").trim()
                if (path.isEmpty() || ".." in path) continue
                add(
                    RemoteConfig(
                        file = obj.optString("file", ""),
                        path = path,
                        gameName = obj.optString("gameName", ""),
                        device = obj.optString("device", ""),
                        gpu = obj.optString("gpu", ""),
                        driver = obj.optString("driver", ""),
                        exportedAt = obj.optLong("exportedAt", 0L),
                        store = obj.optString("store", "").trim(),
                        note = obj.optString("note", "").trim(),
                    ),
                )
            }
        }.sortedWith(
            compareByDescending<RemoteConfig> { cfg ->
                val g = cfg.gpu.lowercase()
                when {
                    gpu.isNotEmpty() && g == gpu -> 2
                    gpu.isNotEmpty() && (g.contains(gpu) || gpu.contains(g)) -> 1
                    else -> 0
                }
            }.thenByDescending { it.exportedAt },
        )
    }

    fun downloadConfigJson(path: String): JSONObject {
        require(path.startsWith("configs/") && ".." !in path) { "Invalid config path" }
        return JSONObject(httpGet("$RAW_BASE/$path"))
    }

    fun importJson(
        context: Context,
        scope: String,
        json: JSONObject,
        applyLaunchOptions: ((String) -> Unit)? = null,
    ): Int {
        val tmp = File.createTempFile("dd-compat-", ".json", context.cacheDir)
        return try {
            tmp.writeText(json.toString(2), Charsets.UTF_8)
            GameProfileBackup.import(context, scope, tmp, applyLaunchOptions)
        } finally {
            tmp.delete()
        }
    }

    fun downloadAndImport(
        context: Context,
        scope: String,
        path: String,
        applyLaunchOptions: ((String) -> Unit)? = null,
    ): Int {
        val json = downloadConfigJson(path)
        return importJson(context, scope, json, applyLaunchOptions)
    }

    fun copyToClipboard(context: Context, label: String, text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
    }

    private fun storeBadge(store: String): String = when (store.trim().lowercase()) {
        "steam" -> "Steam"
        "epic" -> "Epic"
        "gog" -> "GOG"
        "ubisoft" -> "Ubisoft"
        "ea" -> "EA"
        "custom" -> "Custom"
        else -> store.trim().replaceFirstChar { it.uppercase() }
    }

    fun buildConfigIssueIntent(
        context: Context,
        gameName: String,
        scope: String,
        store: String = "",
        launchOptions: String = "",
        note: String = "",
    ): Intent {
        val (root, _) = GameProfileBackup.buildConfigJson(context, gameName, scope, store, launchOptions, note)
        val hw = root.optJSONObject("hardware")
        val gpu = hw?.optString("gpu", "").orEmpty()
        val device = hw?.optString("device", "").orEmpty()
        val cleanStore = store.trim()
        val cleanNote = note.trim()
        val jsonText = root.toString(2)
        val body = buildString {
            appendLine("### Steam AppID / Scope")
            appendLine(scope)
            appendLine()
            if (cleanStore.isNotEmpty()) {
                appendLine("### Store")
                appendLine(cleanStore)
                appendLine()
            }
            appendLine("### Device & GPU")
            appendLine("$device / $gpu".trim(' ', '/'))
            appendLine()
            if (cleanNote.isNotEmpty()) {
                appendLine("### Note")
                appendLine(cleanNote)
                appendLine()
            }
            appendLine("### Config JSON")
            appendLine("```json")
            appendLine(jsonText)
            appendLine("```")
        }
        copyToClipboard(context, "DroidDeck Config", body)
        val title = if (cleanStore.isNotEmpty()) {
            "[Config][${storeBadge(cleanStore)}] $gameName ($scope)"
        } else {
            "[Config] $gameName ($scope)"
        }
        return issueIntent(title, "config-submission", body, fallbackNote = "Config copied to clipboard — paste below:\n\n```json\n$jsonText\n```")
    }

    fun buildLogIssueIntent(context: Context, gameName: String?, scope: String?, sessionDirOverride: File? = null): Intent {
        val hw = GameProfileBackup.hardwareInfo(context)
        val sessionDir = sessionDirOverride ?: SessionLogShare.latest(context)
        val envText = scope?.let { s ->
            runCatching {
                val entries = GameEnvironmentStore.read(context).games[s].orEmpty()
                if (entries.isEmpty()) "none" else JSONObject(entries).toString()
            }.getOrDefault("unavailable")
        } ?: "n/a"

        val sessionHighlights = sessionDir?.let { extractErrorLines(File(it, "session.log"), 50) }.orEmpty()
        val sessionTail = sessionDir?.let { tailLines(File(it, "session.log"), 12) }.orEmpty()
        val debugSnippet = sessionDir?.let { latestGameDebugSnippet(it, 40) }.orEmpty()
        val appTail = sessionDir?.let { tailLines(File(it, "app.log"), 12) }.orEmpty()
        val crashLog = sessionDir?.let { dir ->
            val file = File(dir, "crash.log")
            if (!file.isFile) "" else runCatching {
                val lines = file.readLines(Charsets.UTF_8)
                if (lines.any { it.contains("crash buffer is empty") }) ""
                else lines.filter { it.isNotBlank() }.take(20).joinToString("\n")
            }.getOrDefault("")
        }.orEmpty()

        val rawReport = buildString {
            appendLine("- **App:** DroidDeck ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine("- **Game:** ${gameName ?: "Unknown"} (${scope ?: "n/a"})")
            appendLine("- **Device:** ${hw.optString("device")} (${hw.optString("manufacturer")}), Android ${hw.optString("android")}")
            appendLine("- **GPU / SoC:** ${hw.optString("gpu")} / ${hw.optString("soc")}")
            appendLine("- **Driver:** ${hw.optString("driver")}")
            appendLine("- **Game env:** `$envText`")
            if (sessionDir != null) appendLine("- **Session folder:** `${sessionDir.name}`")
            if (sessionHighlights.isNotBlank()) {
                appendLine()
                appendLine("### session.log (errors / proton / launch)")
                appendLine("```")
                appendLine(sessionHighlights)
                appendLine("```")
            }
            if (crashLog.isNotBlank()) {
                appendLine()
                appendLine("### crash.log")
                appendLine("```")
                appendLine(crashLog)
                appendLine("```")
            }
            if (debugSnippet.isNotBlank()) {
                appendLine()
                appendLine("### game-debug / wine log")
                appendLine("```")
                appendLine(debugSnippet)
                appendLine("```")
            }
            if (sessionTail.isNotBlank()) {
                appendLine()
                appendLine("### session.log (tail)")
                appendLine("```")
                appendLine(sessionTail)
                appendLine("```")
            }
            if (appTail.isNotBlank()) {
                appendLine()
                appendLine("### app.log (tail)")
                appendLine("```")
                appendLine(appTail)
                appendLine("```")
            }
        }
        val clean = redact(rawReport)
        copyToClipboard(context, "DroidDeck Log Report", clean)
        val title = "[Log] ${gameName ?: "Session"} (${scope ?: "general"})"
        return issueIntent(title, "bug-log", clean, fallbackNote = "Full log copied to clipboard — please paste here.")
    }

    private val ERROR_LINE = Regex(
        "(?i)(err:|warn:seh:|dispatch_exception|EXCEPTION_|nested exception|virtual_setup_exception|wine: failed|executable override|droiddeck-game-env:|droiddeck-proton:|ProtonFixes|wined3d|dxvk|vkd3d|d3d8|ddraw|dinput|segfault|sigsegv|fatal|crash|Primary child shut down|exited rc=)"
    )

    private val NOISE_LINE = Regex(
        "(?i)(gameoverlayrenderer\\.so|BLUETOOTH_CONNECT|Steam's D3D driver query|breakpad exception handler|RtlGetExtendedContextLength2|trace:unwind:|Failed to load RealtimeKit|lspci: not found|wpctl: not found|xdg-user-dir: not found|ProtonFixes.*INFO: Running checks|ProtonFixes.*INFO: All checks successful|ProtonFixes.*WARN: Section)"
    )

    private fun extractErrorLines(file: File, maxLines: Int): String {
        if (!file.isFile) return ""
        return runCatching {
            file.readLines(Charsets.UTF_8)
                .filter { line -> ERROR_LINE.containsMatchIn(line) && !NOISE_LINE.containsMatchIn(line) }
                .fold(mutableListOf<String>()) { acc, line ->
                    if (acc.lastOrNull() != line) acc.add(line)
                    acc
                }
                .takeLast(maxLines)
                .joinToString("\n")
        }.getOrDefault("")
    }

    private fun latestGameDebugSnippet(sessionDir: File, maxLines: Int): String {
        val skipNames = setOf("memory-pressure.log", "audio.log", "session.log", "app.log")
        fun skipped(file: File) = file.name in skipNames || file.name.startsWith("entry-")

        fun steamLogs(dir: File): List<File> =
            dir.takeIf { it.isDirectory }?.listFiles()
                ?.filter { it.isFile && it.name.startsWith("steam-") && it.name.endsWith(".log") && it.length() > 0 && !skipped(it) }
                .orEmpty()

        val steam = (steamLogs(sessionDir) + steamLogs(File(sessionDir, "steam")))
            .sortedByDescending { it.lastModified() }
        val gameDebug = File(sessionDir, "game-debug").takeIf { it.isDirectory }?.listFiles()
            ?.filter { it.isFile && it.length() > 0 && !skipped(it) }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()
        val wayland = File(sessionDir, "wayland.log")
            .takeIf { it.isFile && it.length() > 0 && !skipped(it) }
            ?.let { listOf(it) }
            .orEmpty()

        val newest = (steam + gameDebug + wayland).firstOrNull() ?: return ""
        val errs = extractErrorLines(newest, maxLines)
        val body = errs.ifBlank { tailLines(newest, maxLines) }
        return if (body.isBlank()) "" else "# ${newest.name}\n$body"
    }

    private fun tailLines(file: File, maxLines: Int): String {
        if (!file.isFile) return ""
        return runCatching {
            val lines = file.readLines(Charsets.UTF_8)
            lines.takeLast(maxLines).joinToString("\n")
        }.getOrDefault("")
    }

    private fun redact(text: String): String = text
        .replace(Regex("7656119[0-9]{10}"), "<steamid>")
        .replace(Regex("(?i)(bearer|token|password|secret|cookie)\\s*[:=]\\s*\\S+"), "$1=<redacted>")

    private fun issueIntent(title: String, label: String, body: String, fallbackNote: String): Intent {
        val maxUrlLength = 6000
        fun buildUri(candidate: String): Uri = Uri.parse(ISSUES_NEW).buildUpon()
            .appendQueryParameter("title", title)
            .appendQueryParameter("labels", label)
            .appendQueryParameter("body", candidate)
            .build()

        var uri = buildUri(body)
        if (uri.toString().length > maxUrlLength) {
            val suffix = "\n\n...\n$fallbackNote"
            var low = 0
            var high = body.length
            var best = buildUri(fallbackNote)
            while (low <= high) {
                val mid = (low + high) / 2
                val candidate = if (mid == 0) fallbackNote else body.take(mid) + suffix
                val testUri = buildUri(candidate)
                if (testUri.toString().length <= maxUrlLength) {
                    best = testUri
                    low = mid + 1
                } else {
                    high = mid - 1
                }
            }
            uri = best
        }
        return Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
