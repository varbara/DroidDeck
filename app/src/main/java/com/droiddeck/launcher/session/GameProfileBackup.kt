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
    private const val VERSION = 1

    fun configsDir(): File = File(
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
        "DroidDeck/Configs",
    )

    private fun stamp() = SimpleDateFormat("yyyy-MM-dd_HHmm", Locale.US).format(Date())
    private fun safe(name: String) = name.replace(Regex("[/\\\\:*?\"<>|]"), "_").trim().ifEmpty { "game" }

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

    fun buildConfigJson(context: Context, gameName: String, scope: String): Pair<JSONObject, Int> {
        require(scope.isNotEmpty() && GameEnvironment.validScope(scope))
        val envEntries = GameEnvironmentStore.read(context).games[scope].orEmpty()
        val protonDir = runCatching { ProtonDefault.gameChoice(context, scope)?.dir }.getOrNull()
        val winPicks = runCatching { WinComponents.picks(context, scope) }.getOrDefault(emptyList())

        val envJson = JSONObject()
        envEntries.forEach { (k, v) -> envJson.put(k, v ?: JSONObject.NULL) }

        val root = JSONObject()
            .put("version", VERSION)
            .put("gameName", gameName)
            .put("scope", scope)
            .put("exportedAt", System.currentTimeMillis())
            .put("hardware", hardwareInfo(context))
            .put("env", envJson)
        if (!protonDir.isNullOrBlank()) root.put("proton", protonDir)
        if (winPicks.isNotEmpty()) root.put("winComponents", JSONArray(winPicks))

        val count = envEntries.size + (if (!protonDir.isNullOrBlank()) 1 else 0) + winPicks.size
        return root to count
    }

    fun export(context: Context, gameName: String, scope: String, dir: File): Pair<File, Int> {
        val (root, count) = buildConfigJson(context, gameName, scope)
        dir.mkdirs()
        val out = File(dir, "${safe(gameName)}_config_${stamp()}.json")
        out.writeText(root.toString(2), Charsets.UTF_8)
        return out to count
    }

    fun import(context: Context, scope: String, file: File): Int {
        require(scope.isNotEmpty() && GameEnvironment.validScope(scope))
        val json = JSONObject(file.readText(Charsets.UTF_8))
        require(json.optInt("version", -1) == VERSION) { "Unsupported config version" }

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
        GameEnvironmentStore.save(
            context,
            GameEnvironmentStore.read(context).withEntries(scope, envEntries),
        )

        var applied = envEntries.size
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
        return applied
    }
}
