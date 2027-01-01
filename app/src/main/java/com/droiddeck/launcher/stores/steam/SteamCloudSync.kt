package com.droiddeck.launcher.stores.steam

import android.content.Context
import android.util.Log
import com.droiddeck.launcher.frontend.AutoComponents
import com.droiddeck.launcher.frontend.Library
import com.droiddeck.launcher.session.GameEnvironmentStore
import com.droiddeck.launcher.session.ProtonDefault
import com.droiddeck.launcher.session.SessionPrefs
import com.droiddeck.launcher.storage.SteamStorage
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicReference

/** Moves a Steam game's cloud saves down before it launches and up after the session ends. */
object SteamCloudSync {
    private const val TAG = "SteamCloudSync"
    private const val PRELAUNCH_TIMEOUT_MS = 4_000L
    private const val PRELAUNCH_MAX_WAIT_MS = 5_000L
    private const val PRELAUNCH_AWAIT_LOG_MS = 25L
    private const val GSE_SAVES_REL = "AppData/Roaming/GSE Saves"
    private val INSTALL_DIR = Regex("\"installdir\"\\s+\"((?:\\\\.|[^\"\\\\])*)\"", RegexOption.IGNORE_CASE)
    private val launchSyncExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "steam-cloud-sync").apply { isDaemon = true }
    }
    private val preLaunchPending = AtomicReference<PendingPreLaunchSync?>(null)

    private class PendingPreLaunchSync(val appId: Int, val done: CountDownLatch = CountDownLatch(1))

    data class SyncResult(
        val ok: Boolean,
        val downloaded: Int = 0,
        val uploaded: Int = 0,
        val deleted: Int = 0,
        val skipped: Int = 0,
        val error: String? = null,
    )

    private data class Paths(val steamRoot: String, val installDir: String, val compatDir: String)

    fun steamAppIdOf(game: Library.SteamGame): Int? = when {
        game.appId > 0 && game.gameId in 1L until 0x80000000L &&
            (game.source == Library.SOURCE_STEAM || game.source == Library.ADDED) -> game.appId
        else -> null
    }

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

    private val SHARED_SLUG = Regex("[^A-Za-z0-9._-]+")

    private fun sharedSlug(tool: String): String =
        "shared-" + tool.replace(SHARED_SLUG, "_").trim('_').ifEmpty { "default" }

    private fun matchesSelectedTool(dir: File, selected: ProtonDefault.GameChoice?): Boolean {
        val tool = selected?.dir?.takeIf { it.isNotBlank() } ?: return false
        if (dir.name == sharedSlug(tool) || dir.name.removePrefix("shared-") == tool) return true
        val marker = File(dir, ".dd-shared-prefix").takeIf { it.isFile } ?: return false
        val marked = runCatching { JSONObject(marker.readText()).optString("tool") }.getOrNull().orEmpty()
        return marked.isNotEmpty() && (marked == tool || sharedSlug(marked) == sharedSlug(tool))
    }

    internal fun resolveCompatDir(context: Context, appId: Int, compatRoot: File, override: File? = null): File {
        if (override != null && override.path.isNotBlank()) return override
        val perGame = File(compatRoot, appId.toString())
        if (!GameEnvironmentStore.gameSharedPrefix(context, appId.toString())) return perGame
        val shared = compatRoot.listFiles().orEmpty().filter {
            it.isDirectory && (SteamStorage.isSharedPrefixName(it.name) || File(it, ".dd-shared-prefix").isFile)
        }
        if (shared.isEmpty()) return perGame
        val selected = runCatching { ProtonDefault.gameChoice(context, appId.toString()) }.getOrNull()
        return shared.firstOrNull { matchesSelectedTool(it, selected) }
            ?: shared.maxByOrNull { it.lastModified() }
            ?: perGame
    }

    private fun resolve(
        context: Context,
        appId: Int,
        installDirOverride: File? = null,
        compatDirOverride: File? = null,
    ): Paths? {
        val steamRoot = SessionPrefs.steamRoot(context, SessionPrefs.activeSteamClientArch(context))
        val override = compatDirOverride?.takeIf { it.path.isNotBlank() }
        for (library in libraries(context, steamRoot)) {
            val acf = File(library, "steamapps/appmanifest_$appId.acf")
            if (!acf.isFile) continue
            val text = runCatching { acf.readText() }.getOrNull() ?: continue
            val installDir = INSTALL_DIR.find(text)?.groupValues?.get(1)?.let(::unescape)?.trim()
                ?.takeIf { it.isNotEmpty() && it != "." && it != ".." && '/' !in it && '\\' !in it } ?: continue
            val compatRoot = File(library, "steamapps/compatdata")
            return Paths(
                steamRoot.absolutePath,
                File(library, "steamapps/common/$installDir").absolutePath,
                resolveCompatDir(context, appId, compatRoot, override).absolutePath,
            )
        }
        if (installDirOverride != null) {
            val compat = resolveCompatDir(context, appId, File(steamRoot, "steamapps/compatdata"), override)
            return Paths(steamRoot.absolutePath, installDirOverride.absolutePath, compat.absolutePath)
        }
        return null
    }

    fun syncManual(
        context: Context,
        appId: Int,
        direction: String,
        installDirOverride: File? = null,
        compatDirOverride: File? = null,
    ): SyncResult {
        if (appId <= 0) return SyncResult(ok = false, error = "invalid app id")
        val paths = resolve(context, appId, installDirOverride, compatDirOverride)
            ?: return SyncResult(ok = false, error = "no installed manifest")
        val steamRoot = File(paths.steamRoot)
        val compatDir = File(paths.compatDir)
        return runCatching {
            if (direction == "up" || direction == "both") {
                nosteamCompatDir(compatDir)?.let { mirrorUserProfileSaves(it, compatDir) }
                mirrorGseAndUserdata(steamRoot, compatDir, appId)
            }
            val answer: JSONObject = SteamEngine.cloudSync(
                context, appId, direction, paths.steamRoot, paths.installDir, paths.compatDir,
            )
            if (answer.optBoolean("ok")) {
                if (direction == "down" || direction == "both") {
                    mirrorGseAndUserdata(steamRoot, compatDir, appId)
                    nosteamCompatDir(compatDir)?.let { mirrorUserProfileSaves(compatDir, it) }
                }
                val res = SyncResult(
                    ok = true,
                    downloaded = answer.optInt("downloaded", 0),
                    uploaded = answer.optInt("uploaded", 0),
                    deleted = answer.optInt("deleted", 0),
                    skipped = answer.optInt("skipped", 0),
                )
                Log.i(TAG, "cloud $direction $appId: ok down=${res.downloaded} up=${res.uploaded}")
                res
            } else {
                val err = answer.optString("error").ifBlank { "sync failed" }
                Log.w(TAG, "cloud $direction $appId: $err")
                SyncResult(ok = false, error = err)
            }
        }.getOrElse {
            val msg = it.message ?: it.javaClass.simpleName
            Log.w(TAG, "cloud $direction $appId: $msg")
            SyncResult(ok = false, error = msg)
        }
    }

    internal fun nosteamCompatDir(compatDir: File): File? {
        if (compatDir.name.endsWith("-nosteam") || SteamStorage.isSharedPrefixName(compatDir.name)) return null
        val nosteam = File("${compatDir.path}-nosteam")
        return if (nosteam.isDirectory) nosteam else null
    }

    internal fun mirrorUserProfileSaves(srcCompat: File, dstCompat: File) {
        runCatching {
            val srcUser = File(srcCompat, "pfx/drive_c/users/steamuser")
            val dstUser = File(dstCompat, "pfx/drive_c/users/steamuser")
            copyNewerFiles(srcUser, dstUser) { _, rel ->
                val path = rel.replace('\\', '/')
                if (path == GSE_SAVES_REL || path.startsWith("$GSE_SAVES_REL/")) return@copyNewerFiles true
                path.split('/').any { it == "Temp" || it == "Cache" }
            }
        }.onFailure { Log.w(TAG, "mirror profile ${srcCompat.path}: ${it.message ?: it.javaClass.simpleName}") }
    }

    internal fun mirrorGseAndUserdata(steamRoot: File, compatDir: File, appId: Int) {
        runCatching {
            if (appId <= 0) return
            val userdata = File(steamRoot, "userdata")
            val accounts = userdata.listFiles().orEmpty().filter {
                it.isDirectory && it.name != "0" && it.name != "anonymous" && it.name.all { c -> c.isDigit() }
            }
            if (accounts.isEmpty()) return
            val account = accounts.maxByOrNull { it.lastModified() } ?: return
            val remote = File(account, "$appId/remote")
            val compatDirs = listOfNotNull(compatDir, nosteamCompatDir(compatDir))
            for (dir in compatDirs) {
                val gseRemote = File(dir, "pfx/drive_c/users/steamuser/$GSE_SAVES_REL/$appId/remote")
                copyNewerFiles(gseRemote, remote)
                copyNewerFiles(remote, gseRemote)
            }
        }.onFailure { Log.w(TAG, "mirror $appId: ${it.message ?: it.javaClass.simpleName}") }
    }

    private fun copyNewerFiles(srcDir: File, dstDir: File, skip: (File, String) -> Boolean = { _, _ -> false }) {
        if (!srcDir.isDirectory) return
        if (Files.isSymbolicLink(srcDir.toPath())) return
        runCatching {
            srcDir.walkTopDown().onEnter { dir ->
                !Files.isSymbolicLink(dir.toPath()) && !skip(dir, dir.relativeTo(srcDir).path)
            }.forEach { src ->
                runCatching {
                    if (!src.isFile || Files.isSymbolicLink(src.toPath())) return@runCatching
                    val rel = src.relativeTo(srcDir).path
                    if (skip(src, rel)) return@runCatching
                    val dst = File(dstDir, rel)
                    if (!dst.exists() || src.lastModified() > dst.lastModified()) {
                        dst.parentFile?.mkdirs()
                        src.copyTo(dst, overwrite = true)
                        dst.setLastModified(src.lastModified())
                    }
                }.onFailure { Log.w(TAG, "mirror copy ${src.path}: ${it.message ?: it.javaClass.simpleName}") }
            }
        }.onFailure { Log.w(TAG, "mirror scan ${srcDir.path}: ${it.message ?: it.javaClass.simpleName}") }
    }

    private fun sync(context: Context, appId: Int, direction: String) {
        syncManual(context, appId, direction)
    }

    private fun cloudUnavailable(context: Context): Boolean = runCatching {
        !AutoComponents.isOnline(context)
    }.getOrDefault(false)

    /** Starts the pre-launch cloud download while Android prepares the session; await it before the guest runs. */
    fun beginPreLaunchSync(context: Context, appId: Int, installDirOverride: File? = null) {
        if (appId <= 0) return
        val appContext = context.applicationContext ?: context
        val task = PendingPreLaunchSync(appId)
        val previous = preLaunchPending.getAndSet(task)
        if (previous != null && previous.done.count > 0L) {
            Log.i(TAG, "cloud prelaunch ${previous.appId}: replaced by $appId")
        }
        Thread({
            try {
                syncBeforeLaunch(appContext, appId.toLong(), installDirOverride)
            } catch (t: Throwable) {
                Log.w(TAG, "cloud prelaunch $appId: ${t.javaClass.simpleName}")
            } finally {
                task.done.countDown()
            }
        }, "steam-cloud-prelaunch-$appId").apply { isDaemon = true }.start()
    }

    /** Waits for the in-flight pre-launch download if it has not already finished; returns at once when nothing is pending. */
    fun awaitPreLaunchSync(timeoutMs: Long = PRELAUNCH_TIMEOUT_MS): Boolean {
        val task = preLaunchPending.getAndSet(null) ?: return false
        if (task.done.count == 0L) return true
        val started = System.nanoTime()
        val budgetMs = timeoutMs.coerceAtLeast(0L).coerceAtMost(PRELAUNCH_MAX_WAIT_MS)
        val finished = try {
            task.done.await(budgetMs, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            Log.w(TAG, "cloud prelaunch ${task.appId}: await interrupted")
            return false
        }
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
        if (finished) {
            if (elapsedMs >= PRELAUNCH_AWAIT_LOG_MS) {
                Log.i(TAG, "cloud prelaunch ${task.appId}: finished after ${elapsedMs}ms wait")
            }
        } else {
            Log.w(TAG, "cloud prelaunch ${task.appId}: timed out after ${elapsedMs}ms")
        }
        return finished
    }

    fun syncBeforeLaunch(context: Context, appId: Long, installDirOverride: File? = null) {
        if (appId <= 0 || appId >= 0x80000000L) return
        runCatching {
            resolve(context, appId.toInt(), installDirOverride)?.let { paths ->
                mirrorGseAndUserdata(File(paths.steamRoot), File(paths.compatDir), appId.toInt())
            }
        }.onFailure { Log.w(TAG, "mirror before launch $appId: ${it.message ?: it.javaClass.simpleName}") }
        if (cloudUnavailable(context)) {
            Log.i(TAG, "cloud down $appId: skipped (offline or no network)")
            return
        }
        val future = launchSyncExecutor.submit { syncManual(context, appId.toInt(), "down", installDirOverride) }
        try {
            future.get(5, TimeUnit.SECONDS)
        } catch (e: TimeoutException) {
            future.cancel(true)
            Log.w(TAG, "cloud down $appId: timed out after 5s")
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
        runCatching {
            resolve(context, appId)?.let { paths ->
                mirrorGseAndUserdata(File(paths.steamRoot), File(paths.compatDir), appId)
            }
        }.onFailure { Log.w(TAG, "mirror after exit $appId: ${it.message ?: it.javaClass.simpleName}") }
        val first = syncManual(context, appId, "up")
        if (!first.ok) {
            Log.w(TAG, "cloud up $appId failed (${first.error ?: "unknown"}); retrying in 1500ms")
            runCatching { Thread.sleep(1500L) }
            val retry = syncManual(context, appId, "up")
            if (!retry.ok) Log.w(TAG, "cloud up $appId retry failed: ${retry.error ?: "unknown"}")
        }
    }
}
