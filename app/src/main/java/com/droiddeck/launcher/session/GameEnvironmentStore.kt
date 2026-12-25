package com.droiddeck.launcher.session

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import com.droiddeck.launcher.core.GameEnvironment
import com.droiddeck.launcher.core.LowSpecPreset
import com.droiddeck.launcher.core.TextureFiltering
import com.droiddeck.launcher.runtime.LinuxRuntime
import org.json.JSONObject
import java.io.File

object GameEnvironmentStore {
    private const val TAG = "GameEnvironmentStore"
    private const val SETTINGS = "game-environment.json"
    private const val GUEST_FILE = "root/.config/droiddeck/game-environment.json"
    private const val GAME_CORES_FILE = "root/.config/droiddeck/game-cores"
    const val DXVK_CONFIG = "dxvkConfig"
    const val DXVK_CONFIG_GAMES = "dxvkConfigGames"
    const val GAME_DEBUG_LOGS = "gameDebugLogs"

    @Synchronized
    fun read(context: Context): GameEnvironment.Config {
        val file = AtomicFile(File(context.filesDir, SETTINGS))
        val bytes = try { file.readFully() } catch (_: java.io.FileNotFoundException) { return GameEnvironment.Config() }
        return try {
            decode(JSONObject(bytes.toString(Charsets.UTF_8)))
        } catch (error: Exception) {
            if (error !is org.json.JSONException && error !is IllegalArgumentException) throw error
            val aside = File(context.filesDir, "$SETTINGS.unreadable")
            Log.w(TAG, "game environment settings are unreadable, set aside as ${aside.name}", error)
            aside.delete()
            file.baseFile.renameTo(aside)
            GameEnvironment.Config()
        }
    }

    fun decode(json: JSONObject): GameEnvironment.Config {
        require(json.getInt("version") == 1)
        fun entries(value: JSONObject?): Map<String, String?> = buildMap {
            value?.keys()?.forEach { name ->
                require(GameEnvironment.validName(name))
                val entry = value.get(name)
                require(entry == JSONObject.NULL || entry is String && GameEnvironment.validValue(entry))
                val current = GameEnvironment.currentName(name)
                if (current == name || !value.has(current)) put(current, if (entry == JSONObject.NULL) null else entry as String)
            }
        }
        val games = json.optJSONObject("games")
        val dxvkGames = json.optJSONObject(DXVK_CONFIG_GAMES)
        return GameEnvironment.Config(entries(json.optJSONObject("shared")), buildMap {
            games?.keys()?.forEach { id ->
                require(id.isNotEmpty() && GameEnvironment.validScope(id))
                put(id, entries(games.getJSONObject(id)))
            }
        }, buildMap {
            dxvkGames?.keys()?.forEach { id ->
                require(id.isNotEmpty() && GameEnvironment.validScope(id))
                val value = dxvkGames.optString(id, "")
                if (value.isNotEmpty()) {
                    require(GameEnvironment.validValue(value))
                    put(id, value)
                }
            }
        })
    }

    fun encode(config: GameEnvironment.Config): JSONObject {
        fun entries(values: Map<String, String?>) = JSONObject().apply {
            values.forEach { (key, value) -> put(key, value ?: JSONObject.NULL) }
        }
        val root = JSONObject().put("version", 1).put("shared", entries(config.shared)).put("games", JSONObject().apply {
            config.games.forEach { (id, values) -> put(id, entries(values)) }
        })
        if (config.dxvkConfigGames.isNotEmpty()) {
            root.put(DXVK_CONFIG_GAMES, JSONObject().apply {
                config.dxvkConfigGames.forEach { (id, value) -> if (value.isNotEmpty()) put(id, value) }
            })
        }
        return root
    }

    @Synchronized
    fun setGameDxvkConfig(context: Context, scope: String, value: String?) {
        require(scope.isNotEmpty() && GameEnvironment.validScope(scope))
        val normalized = value?.trim()?.takeIf { it.isNotEmpty() }
        if (normalized != null) require(GameEnvironment.validValue(normalized))
        val config = read(context)
        val next = config.dxvkConfigGames.toMutableMap()
        if (normalized == null) next.remove(scope) else next[scope] = normalized
        save(context, config.copy(dxvkConfigGames = next))
    }

    fun publishedDxvkConfig(context: Context, scope: String): String = runCatching {
        val file = File(LinuxRuntime.rootDir(context), GUEST_FILE)
        if (!file.isFile) return ""
        JSONObject(file.readText(Charsets.UTF_8)).optJSONObject(DXVK_CONFIG_GAMES)?.optString(scope, "").orEmpty()
    }.getOrDefault("")

    @Synchronized
    fun save(context: Context, config: GameEnvironment.Config) {
        val normalized = decode(encode(config))
        write(File(context.filesDir, SETTINGS), encode(normalized).toString())
        publish(context, normalized)
    }

    @Synchronized
    fun setGameFexPreset(context: Context, scope: String, preset: String?): GameEnvironment.Config {
        val config = GameEnvironment.withGameFexPreset(read(context), scope, preset)
        save(context, config)
        return config
    }

    @Synchronized
    fun setGameSync(context: Context, scope: String, backend: String?): GameEnvironment.Config {
        val config = GameEnvironment.withGameSync(read(context), scope, backend)
        save(context, config)
        return config
    }

    @Synchronized
    fun setGameNoSteam(context: Context, scope: String, on: Boolean): GameEnvironment.Config {
        val config = GameEnvironment.withGameNoSteam(read(context), scope, on)
        save(context, config)
        return config
    }
    @Synchronized
    fun gameSharedPrefix(context: Context, scope: String): Boolean =
        GameEnvironment.gameSharedPrefix(read(context), scope)

    @Synchronized
    fun setGameSharedPrefix(context: Context, scope: String, enabled: Boolean): GameEnvironment.Config {
        val config = GameEnvironment.withGameSharedPrefix(read(context), scope, enabled)
        save(context, config)
        return config
    }

    @Synchronized
    fun gameLowSpecPreset(context: Context, scope: String): LowSpecPreset.Mode =
        GameEnvironment.gameLowSpecPreset(read(context), scope)

    @Synchronized
    fun setGameLowSpecPreset(context: Context, scope: String, mode: LowSpecPreset.Mode): GameEnvironment.Config {
        val config = GameEnvironment.withGameLowSpecPreset(read(context), scope, mode)
        save(context, config)
        return config
    }


    @Synchronized
    fun setGameDirectController(context: Context, scope: String, on: Boolean): GameEnvironment.Config {
        val config = GameEnvironment.withGameDirectController(read(context), scope, on)
        save(context, config)
        return config
    }

    @Synchronized
    fun setGameResolution(context: Context, scope: String, choice: com.droiddeck.launcher.core.GameResolution.Choice?): GameEnvironment.Config {
        val config = GameEnvironment.withGameResolution(read(context), scope, choice)
        save(context, config)
        return config
    }

    @Synchronized
    fun setGameLanguage(context: Context, scope: String, language: String?): GameEnvironment.Config {
        val config = GameEnvironment.withGameLanguage(read(context), scope, language)
        save(context, config)
        return config
    }

    @Synchronized
    fun setGameExe(context: Context, scope: String, exe: String?): GameEnvironment.Config {
        val config = GameEnvironment.withGameExe(read(context), scope, exe)
        save(context, config)
        return config
    }

    @Synchronized
    fun setGameSpeed(context: Context, scope: String, speed: String?): GameEnvironment.Config {
        val normalized = speed?.trim()?.takeIf(GameEnvironment::validGameSpeed)
        val config = GameEnvironment.withScopeValue(read(context), scope, GameEnvironment.GAME_SPEED, normalized)
        save(context, config)
        return config
    }

    @Synchronized
    fun setGameSpeedKey(context: Context, scope: String, key: String?): GameEnvironment.Config {
        val normalized = key
            ?.split(',')
            ?.map { it.trim().uppercase() }
            ?.joinToString(",")
            ?.takeIf(GameEnvironment::validGameSpeedKey)
        val config = GameEnvironment.withScopeValue(read(context), scope, GameEnvironment.GAME_SPEED_KEY, normalized)
        save(context, config)
        return config
    }

    @Synchronized
    fun setGameUpscaler(context: Context, scope: String, choice: com.droiddeck.launcher.core.GameUpscaler.Choice?): GameEnvironment.Config {
        val config = com.droiddeck.launcher.core.GameUpscaler.withChoice(read(context), scope, choice)
        save(context, config)
        return config
    }

    @Synchronized
    fun setDefault(context: Context, scope: String, name: String, value: String): Boolean {
        val config = read(context)
        if (GameEnvironment.hasOverride(config, scope, name)) return false
        save(context, GameEnvironment.withScopeValue(config, scope, name, value))
        return true
    }

    @Synchronized
    fun publish(
        context: Context,
        config: GameEnvironment.Config? = null,
        gameDebugLogsOverride: Boolean? = null,
    ) {
        publishGameCores(context)
        val stored = config ?: read(context)
        val resolved = GameEnvironment.withKnownGames(stored).copy(shared = GameEnvironment.defaults(SessionPrefs.fexPreset(context), SessionPrefs.forceSsbs(context)) + stored.shared)
        val json = encode(resolved)
        val dxvk = TextureFiltering.dxvkOptions(
            SessionPrefs.textureAnisotropy(context), SessionPrefs.textureLodBias(context),
            TextureFiltering.autoLodBias(SessionState.upscaleRatio),
        )
        if (dxvk.isNotEmpty()) json.put(DXVK_CONFIG, dxvk)
        val autoBias = TextureFiltering.autoLodBias(SessionState.upscaleRatio)
        val generalAnisotropy = SessionPrefs.textureAnisotropy(context)
        val generalLodBias = SessionPrefs.textureLodBias(context)
        val gameDxvk = JSONObject()
        SessionPrefs.gameTextureFiltering(context).forEach { (scope, choice) ->
            val options = TextureFiltering.dxvkOptions(
                choice.anisotropy ?: generalAnisotropy,
                choice.lodBias ?: generalLodBias,
                autoBias,
            )
            val preset = resolved.games[scope]?.let { LowSpecPreset.of(it[GameEnvironment.LOW_SPEC_PRESET]) }
                ?: LowSpecPreset.Mode.OFF
            gameDxvk.put(scope, LowSpecPreset.mergeDxvk(options, preset))
        }
        resolved.games.forEach { (scope, entries) ->
            if (gameDxvk.has(scope)) return@forEach
            val preset = LowSpecPreset.of(entries[GameEnvironment.LOW_SPEC_PRESET])
            if (preset == LowSpecPreset.Mode.OFF) return@forEach
            gameDxvk.put(scope, LowSpecPreset.mergeDxvk(dxvk, preset))
        }
        resolved.dxvkConfigGames.forEach { (scope, value) ->
            if (scope.isNotEmpty() && GameEnvironment.validScope(scope) && value.isNotBlank()) gameDxvk.put(scope, value)
        }
        if (gameDxvk.length() > 0) json.put(DXVK_CONFIG_GAMES, gameDxvk)
        json.put(
            GAME_DEBUG_LOGS,
            gameDebugLogsOverride ?: SessionPrefs.gameDebugLogsEffective(context),
        )
        write(File(LinuxRuntime.rootDir(context), GUEST_FILE), json.toString())
    }

    @Synchronized
    fun publishGameCores(context: Context) {
        val file = File(LinuxRuntime.rootDir(context), GAME_CORES_FILE)
        val pending = File(file.path + ".new")
        try {
            check(file.parentFile!!.isDirectory || file.parentFile!!.mkdirs())
            val bytes = (com.droiddeck.launcher.core.CpuCores.restrictionOrEmpty(SessionPrefs.gameCpus(context)) + "\n").toByteArray(Charsets.UTF_8)
            val unchanged = runCatching { file.isFile && file.readBytes().contentEquals(bytes) }.getOrDefault(false)
            if (unchanged) return
            java.io.FileOutputStream(pending).use {
                it.write(bytes)
                it.fd.sync()
            }
            java.nio.file.Files.move(
                pending.toPath(), file.toPath(),
                java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (error: Exception) {
            Log.e(TAG, "Could not update game cores", error)
            if (!file.delete() && file.exists()) Log.e(TAG, "Could not remove outdated game cores")
        }
    }

    private fun write(file: File, text: String) {
        check(file.parentFile!!.isDirectory || file.parentFile!!.mkdirs())
        val bytes = text.toByteArray(Charsets.UTF_8)
        val unchanged = runCatching { file.isFile && file.readBytes().contentEquals(bytes) }.getOrDefault(false)
        if (unchanged) return
        val atomic = AtomicFile(file)
        val output = atomic.startWrite()
        try {
            output.write(bytes)
            atomic.finishWrite(output)
        } catch (error: Exception) {
            atomic.failWrite(output)
            throw error
        }
    }
}
