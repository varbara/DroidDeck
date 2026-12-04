package com.droiddeck.launcher.stores.steam

import android.content.Context
import android.util.Log
import com.droiddeck.launcher.session.SessionPrefs
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Moves a Steam game's cloud saves down before it launches and up after the session ends. */
object SteamCloudSync {
    private const val TAG = "SteamCloudSync"
    private val INSTALL_DIR = Regex("\"installdir\"\\s+\"((?:\\\\.|[^\"\\\\])*)\"", RegexOption.IGNORE_CASE)
    private val launchSyncExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "steam-cloud-sync").apply { isDaemon = true }
    }

    private data class Paths(val steamRoot: String, val installDir: String, val compatDir: String)

    private fun unescape(value: String): String {
        if ('\\' !in value) return value
        val out = StringBuilder(value.length)
        var i = 0
        while (i < value.length) {
            if (value[i] == '\\' && i + 1 < value.length) { out.append(value[i + 1]); i += 2 } else { out.append(value[i]); i++ }
        }
        return out.toString()
    }

    private fun libraries(context: Context, steamRoot: File): List<File> {
        val out = ArrayList<File>()
        out += steamRoot
        val listed = runCatching { SteamClient.libraries(context) }.getOrDefault(emptyList())
        for (library in listed) if (library.host !in out) out += library.host
        return out
    }

    private fun resolve(context: Context, appId: Int): Paths? {
        val steamRoot = SessionPrefs.steamRoot(context, SessionPrefs.activeSteamClientArch(context))
        for (library in libraries(context, steamRoot)) {
            val acf = File(library, "steamapps/appmanifest_$appId.acf")
            if (!acf.isFile) continue
            val text = runCatching { acf.readText() }.getOrNull() ?: continue
            val installDir = INSTALL_DIR.find(text)?.groupValues?.get(1)?.let(::unescape)?.trim()
                ?.takeIf { it.isNotEmpty() && it != "." && it != ".." && '/' !in it && '\\' !in it } ?: continue
            return Paths(
                steamRoot.absolutePath,
                File(library, "steamapps/common/$installDir").absolutePath,
                File(library, "steamapps/compatdata/$appId").absolutePath,
            )
        }
        return null
    }

    private fun sync(context: Context, appId: Int, direction: String) {
        val paths = resolve(context, appId) ?: run {
            Log.w(TAG, "cloud $direction $appId: no installed manifest")
            return
        }
        runCatching {
            SteamEngine.cloudSync(context, appId, direction, paths.steamRoot, paths.installDir, paths.compatDir)
        }.onSuccess { answer: JSONObject ->
            if (answer.optBoolean("ok")) Log.i(TAG, "cloud $direction $appId: ok")
            else Log.w(TAG, "cloud $direction $appId: ${answer.optString("error")}")
        }.onFailure {
            Log.w(TAG, "cloud $direction $appId: ${it.javaClass.simpleName}")
        }
    }

    fun syncBeforeLaunch(context: Context, appId: Long) {
        if (appId <= 0 || appId >= 0x80000000L) return
        val future = launchSyncExecutor.submit { sync(context, appId.toInt(), "down") }
        try {
            future.get(10, TimeUnit.SECONDS)
        } catch (e: TimeoutException) {
            future.cancel(true)
            Log.w(TAG, "cloud down $appId: timed out after 10s")
        } catch (e: InterruptedException) {
            future.cancel(true)
            Thread.currentThread().interrupt()
            Log.w(TAG, "cloud down $appId: interrupted")
        } catch (e: ExecutionException) {
            Log.w(TAG, "cloud down $appId: ${e.cause?.javaClass?.simpleName ?: e.javaClass.simpleName}")
        }
    }

    fun syncAfterExit(context: Context, appId: Int) {
        if (appId <= 0) return
        sync(context, appId, "up")
    }
}
