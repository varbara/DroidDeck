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

    fun fetchConfigs(scope: String): List<RemoteConfig> {
        val json = JSONObject(httpGet("$RAW_BASE/configs/index.json"))
        val arr = json.optJSONObject("games")?.optJSONArray(scope) ?: return emptyList()
        val localGpu = runCatching { GpuInfo.detect().name.lowercase() }.getOrDefault("")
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
                    ),
                )
            }
        }.sortedByDescending { cfg ->
            val g = cfg.gpu.lowercase()
            when {
                localGpu.isNotEmpty() && g == localGpu -> 2
                localGpu.isNotEmpty() && (g.contains(localGpu) || localGpu.contains(g)) -> 1
                else -> 0
            }
        }
    }

    fun downloadAndImport(context: Context, scope: String, path: String): Int {
        require(path.startsWith("configs/") && ".." !in path) { "Invalid config path" }
        val body = httpGet("$RAW_BASE/$path")
        val tmp = File.createTempFile("dd-compat-", ".json", context.cacheDir)
        return try {
            tmp.writeText(body, Charsets.UTF_8)
            GameProfileBackup.import(context, scope, tmp)
        } finally {
            tmp.delete()
        }
    }

    fun copyToClipboard(context: Context, label: String, text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
    }

    fun buildConfigIssueIntent(context: Context, gameName: String, scope: String): Intent {
        val (root, _) = GameProfileBackup.buildConfigJson(context, gameName, scope)
        val hw = root.optJSONObject("hardware")
        val gpu = hw?.optString("gpu", "").orEmpty()
        val device = hw?.optString("device", "").orEmpty()
        val jsonText = root.toString(2)
        val body = buildString {
            appendLine("### Steam AppID / Scope")
            appendLine(scope)
            appendLine()
            appendLine("### Device & GPU")
            appendLine("$device / $gpu".trim(' ', '/'))
            appendLine()
            appendLine("### Config JSON")
            appendLine("```json")
            appendLine(jsonText)
            appendLine("```")
        }
        copyToClipboard(context, "DroidDeck Config", body)
        val title = "[Config] $gameName ($scope)"
        return issueIntent(title, "config-submission", body, fallbackNote = "Config copied to clipboard — paste below:\n\n```json\n$jsonText\n```")
    }

    fun buildLogIssueIntent(context: Context, gameName: String?, scope: String?): Intent {
        val hw = GameProfileBackup.hardwareInfo(context)
        val sessionDir = SessionLogShare.latest(context)
        val envText = scope?.let { s ->
            runCatching {
                val entries = GameEnvironmentStore.read(context).games[s].orEmpty()
                if (entries.isEmpty()) "none" else JSONObject(entries).toString()
            }.getOrDefault("unavailable")
        } ?: "n/a"

        val sessionHighlights = sessionDir?.let { extractErrorLines(File(it, "session.log"), 40) }.orEmpty()
        val sessionTail = sessionDir?.let { tailLines(File(it, "session.log"), 15) }.orEmpty()
        val debugSnippet = sessionDir?.let { latestGameDebugSnippet(it, 30) }.orEmpty()
        val appTail = sessionDir?.let { tailLines(File(it, "app.log"), 15) }.orEmpty()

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
        "(?i)(err:|seh:|fixme:.*(unimpl|stub)|unhandled|exception|segfault|sigsegv|fatal|crash|executable override|droiddeck-game-env:|droiddeck-proton:|protonfixes|wined3d|dxvk|vkd3d|d3d8|ddraw|fex|assert|failed to|cannot open|not found)"
    )

    private fun extractErrorLines(file: File, maxLines: Int): String {
        if (!file.isFile) return ""
        return runCatching {
            file.readLines(Charsets.UTF_8)
                .filter { line ->
                    ERROR_LINE.containsMatchIn(line) &&
                        !line.contains("gameoverlayrenderer.so") &&
                        !line.contains("BLUETOOTH_CONNECT")
                }
                .takeLast(maxLines)
                .joinToString("\n")
        }.getOrDefault("")
    }

    private fun latestGameDebugSnippet(sessionDir: File, maxLines: Int): String {
        val candidates = buildList {
            File(sessionDir, "game-debug").takeIf { it.isDirectory }?.listFiles()
                ?.filter { it.isFile && it.length() > 0 }?.let(::addAll)
            sessionDir.listFiles()
                ?.filter { it.isFile && it.name.endsWith(".log") && it.name !in setOf("session.log", "app.log") && it.length() > 0 }
                ?.let(::addAll)
        }.sortedByDescending { it.lastModified() }
        val newest = candidates.firstOrNull() ?: return ""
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
        val safeBody = if (body.length <= 4500) body else body.take(4000) + "\n\n...\n$fallbackNote"
        val uri = Uri.parse(ISSUES_NEW).buildUpon()
            .appendQueryParameter("title", title)
            .appendQueryParameter("labels", label)
            .appendQueryParameter("body", safeBody)
            .build()
        return Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
