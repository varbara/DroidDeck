package com.droiddeck.launcher.session

import android.content.Context
import android.os.Build
import android.os.Environment
import com.droiddeck.launcher.core.GameEnvironment
import com.droiddeck.launcher.gpu.GpuInfo
import com.droiddeck.launcher.gpu.LinuxVulkanDriverManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object GameProfileBackup {
    private const val VERSION = 2
    private val COMPAT_DATA_PATH = Regex("""(?i)(?:^|\s)STEAM_COMPAT_DATA_PATH=(?:"[^"]*"|'[^']*'|\S+)""")
    private val SPACES = Regex("\\s+")

    fun configsDir(): File = File(
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
        "DroidDeck/Configs",
    )

    private fun stamp() = SimpleDateFormat("yyyy-MM-dd_HHmm", Locale.US).format(Date())
    private fun safe(name: String) = name.replace(Regex("[/\\\\:*?\"<>|]"), "_").trim().ifEmpty { "game" }

    fun cleanLaunchOptions(raw: String): String =
        raw.replace(COMPAT_DATA_PATH, " ").replace(SPACES, " ").trim()

    fun hardwareInfo(context: Context): JSONObject {
        val gpu = runCatching { GpuInfo.detect() }.getOrNull()
        val driver = runCatching {
            val id = SessionPrefs.linuxDriver(context)
            if (id.isEmpty()) "system" else {
                val linux = LinuxVulkanDriverManager(context)
                "${linux.getDriverName(id)} ${linux.getDriverVersion(id)}".trim()
            }
        }.getOrDefault("system")
        return JSONObject()
            .put("device", Build.MODEL.orEmpty())
            .put("manufacturer", Build.MANUFACTURER.orEmpty())
            .put("android", Build.VERSION.RELEASE.orEmpty())
            .put("gpu", gpu?.name.orEmpty())
            .put("soc", gpu?.soc.orEmpty())
            .put("driver", driver)
    }

    fun buildConfigJson(
        context: Context,
        gameName: String,
        scope: String,
        store: String = "",
        launchOptions: String = "",
        note: String = "",
    ): Pair<JSONObject, Int> {
        require(scope.isNotEmpty() && GameEnvironment.validScope(scope))
        val environment = GameEnvironmentStore.read(context)
        val envEntries = environment.games[scope].orEmpty()
        val protonDir = runCatching { ProtonDefault.gameChoice(context, scope)?.dir }.getOrNull()
        val winPicks = runCatching { WinComponents.picks(context, scope) }.getOrDefault(emptyList())
        val dxvkConfig = environment.dxvkConfigGames[scope].orEmpty()
            .ifBlank { GameEnvironmentStore.publishedDxvkConfig(context, scope) }
            .trim()
        val cleanedLaunchOptions = cleanLaunchOptions(launchOptions)
        val cleanStore = store.trim()
        val cleanNote = note.trim()

        val envJson = JSONObject()
        envEntries.forEach { (k, v) -> envJson.put(k, v ?: JSONObject.NULL) }

        val root = JSONObject()
            .put("version", VERSION)
            .put("gameName", gameName)
            .put("scope", scope)
            .put("exportedAt", System.currentTimeMillis())
            .put("hardware", hardwareInfo(context))
            .put("env", envJson)
        if (cleanStore.isNotEmpty()) root.put("store", cleanStore)
        if (dxvkConfig.isNotEmpty()) root.put("dxvkConfig", dxvkConfig)
        if (cleanedLaunchOptions.isNotEmpty()) root.put("launchOptions", cleanedLaunchOptions)
        if (!protonDir.isNullOrBlank()) root.put("proton", protonDir)
        if (winPicks.isNotEmpty()) root.put("winComponents", JSONArray(winPicks))
        if (cleanNote.isNotEmpty()) root.put("note", cleanNote)

        val count = envEntries.size +
            (if (dxvkConfig.isNotEmpty()) 1 else 0) +
            (if (cleanedLaunchOptions.isNotEmpty()) 1 else 0) +
            (if (!protonDir.isNullOrBlank()) 1 else 0) +
            winPicks.size
        return root to count
    }

    fun export(
        context: Context,
        gameName: String,
        scope: String,
        dir: File,
        store: String = "",
        launchOptions: String = "",
        note: String = "",
    ): Pair<File, Int> {
        val (root, count) = buildConfigJson(context, gameName, scope, store, launchOptions, note)
        dir.mkdirs()
        val out = File(dir, "${safe(gameName)}_config_${stamp()}.json")
        out.writeText(root.toString(2), Charsets.UTF_8)
        return out to count
    }

    fun import(
        context: Context,
        scope: String,
        file: File,
        applyLaunchOptions: ((String) -> Unit)? = null,
    ): Int {
        require(scope.isNotEmpty() && GameEnvironment.validScope(scope))
        val json = JSONObject(file.readText(Charsets.UTF_8))
        val version = json.optInt("version", -1)
        require(version == 1 || version == VERSION) { "Unsupported config version" }

        val envObj = json.optJSONObject("env")
        val envEntries = buildMap<String, String?> {
            envObj?.keys()?.forEach { rawName ->
                require(GameEnvironment.validName(rawName)) { "Invalid variable name: $rawName" }
                val rawVal = envObj.get(rawName)
                require(rawVal == JSONObject.NULL || (rawVal is String && GameEnvironment.validValue(rawVal))) {
                    "Invalid variable value for $rawName"
                }
                val name = GameEnvironment.currentName(rawName)
                put(name, if (rawVal == JSONObject.NULL) null else rawVal as String)
            }
        }
        val dxvkConfig = json.optString("dxvkConfig", "").trim().takeIf { it.isNotEmpty() }
        if (dxvkConfig != null) require(GameEnvironment.validValue(dxvkConfig)) { "Invalid DXVK config" }

        val current = GameEnvironmentStore.read(context)
        val nextDxvk = current.dxvkConfigGames.toMutableMap()
        if (dxvkConfig != null) nextDxvk[scope] = dxvkConfig
        GameEnvironmentStore.save(
            context,
            current.withEntries(scope, envEntries).copy(dxvkConfigGames = nextDxvk),
        )

        var applied = envEntries.size + (if (dxvkConfig != null) 1 else 0)
        val protonKey = json.optString("proton", "").trim()
        if (protonKey.isNotEmpty()) {
            val matched = runCatching {
                ComponentsManager.protons(context).firstOrNull {
                    it.dir.name == protonKey || it.id == protonKey || it.name == protonKey
                }
            }.getOrNull()
            if (matched != null) {
                runCatching { ProtonDefault.requestGame(context, scope, matched) }
                applied++
            }
        }
        val winArr = json.optJSONArray("winComponents")
        if (winArr != null) {
            val picks = buildList {
                for (i in 0 until winArr.length()) {
                    val id = winArr.optString(i, "").trim()
                    if (id.isNotEmpty() && WinComponents.validId(id)) add(id)
                }
            }
            if (picks.isNotEmpty()) {
                runCatching { WinComponents.setPicks(context, scope, picks) }
                applied += picks.size
            }
        }
        val launchOptions = cleanLaunchOptions(json.optString("launchOptions", ""))
        if (launchOptions.isNotEmpty() && applyLaunchOptions != null) {
            applyLaunchOptions(launchOptions)
            applied++
        }
        return applied
    }

    fun summarize(json: JSONObject): String {
        val lines = ArrayList<String>()
        val store = json.optString("store", "").trim()
        if (store.isNotEmpty()) lines += "Store: ${store.replaceFirstChar { it.uppercase() }}"
        val hw = json.optJSONObject("hardware")
        val device = hw?.optString("device", "").orEmpty().trim()
        val gpu = hw?.optString("gpu", "").orEmpty().trim()
        val deviceGpu = listOf(device, gpu).filter { it.isNotBlank() }.joinToString(" / ")
        if (deviceGpu.isNotEmpty()) lines += "Device/GPU: $deviceGpu"
        val launchOptions = json.optString("launchOptions", "").trim()
        if (launchOptions.isNotEmpty()) lines += "Launch options: $launchOptions"
        val env = json.optJSONObject("env")
        val resolution = env?.optString(GameEnvironment.GAME_RESOLUTION, "").orEmpty().trim()
        if (resolution.isNotEmpty()) lines += "Resolution: $resolution"
        val lowSpec = env?.optString(GameEnvironment.LOW_SPEC_PRESET, "").orEmpty().trim()
        if (lowSpec.isNotEmpty()) lines += "Low-Spec: $lowSpec"
        val dxvkConfig = json.optString("dxvkConfig", "").trim()
        if (dxvkConfig.isNotEmpty()) lines += "DXVK config: $dxvkConfig"
        if (env != null && env.length() > 0) {
            val keys = env.keys().asSequence().toList().sorted()
            lines += "Env vars (${keys.size}): ${keys.joinToString(", ")}"
        }
        val proton = json.optString("proton", "").trim()
        if (proton.isNotEmpty()) lines += "Proton: $proton"
        val winArr = json.optJSONArray("winComponents")
        if (winArr != null) {
            val picks = (0 until winArr.length()).mapNotNull {
                winArr.optString(it, "").trim().takeIf { id -> id.isNotEmpty() }
            }
            if (picks.isNotEmpty()) lines += "Win components: ${picks.joinToString(", ")}"
        }
        val note = json.optString("note", "").trim()
        if (note.isNotEmpty()) lines += "Note: $note"
        return if (lines.isEmpty()) "No settings in this config." else lines.joinToString("\n")
    }
}
