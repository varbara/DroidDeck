package com.droiddeck.launcher.session

import android.content.Context
import android.os.Environment
import com.droiddeck.launcher.R
import com.droiddeck.launcher.frontend.Library
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

object GameSaves {
    enum class Layout(val app: String, val rootPrefix: String, val user: String) {
        STEAM("Steam", "drive_c/", "steamuser"),
        GAMEHUB("GameHub", "/drive_c/", "steamuser"),
        WINLATOR("Winlator", "drive_c/", "xuser");

        fun label(context: Context): String = context.getString(R.string.saves_layout_zip, app)
    }

    data class Game(val game: Library.SteamGame, val prefix: File?, val saves: List<SaveDir>, val root: String? = null) {
        val launched get() = prefix?.let { File(it, "drive_c").isDirectory } == true
    }

    data class SaveDir(val relPath: String, val files: Int, val bytes: Long)

    private const val USER = "steamuser"

    fun savesDir(): File = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "DroidDeck/Saves")
    private fun backupsDir(): File = File(savesDir(), "backups")

    fun defaultSteamPrefix(context: Context, game: Library.SteamGame): File? {
        val appId = com.droiddeck.launcher.stores.steam.SteamCloudSync.steamAppIdOf(game) ?: return null
        val steamRoot = SessionPrefs.steamRoot(context, SessionPrefs.activeSteamClientArch(context))
        val compatRoot = File(steamRoot, "steamapps/compatdata")
        val compatDir = com.droiddeck.launcher.stores.steam.SteamCloudSync.resolveCompatDir(context, appId, compatRoot)
        return File(compatDir, "pfx")
    }

    private fun steamUserdataRemote(context: Context, appId: Int): File? {
        if (appId <= 0) return null
        val steamRoot = SessionPrefs.steamRoot(context, SessionPrefs.activeSteamClientArch(context))
        val userdata = File(steamRoot, "userdata")
        if (!userdata.isDirectory) return null
        val accounts = userdata.listFiles()
            ?.filter { it.isDirectory && it.name.all(Char::isDigit) && it.name != "0" }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()
        val existing = accounts.firstOrNull { File(it, "$appId/remote").isDirectory }
        val account = existing ?: accounts.firstOrNull() ?: return null
        return File(account, "$appId/remote")
    }

    fun game(context: Context, game: Library.SteamGame): Game {
        val root = if (ubisoft(game)) ubisoftRoot(context, game) else null
        val defaultPrefix = defaultSteamPrefix(context, game)
        val defaultCompat = defaultPrefix?.parentFile
        val useDefault = defaultCompat != null &&
            (com.droiddeck.launcher.storage.SteamStorage.isSharedPrefixName(defaultCompat.name) ||
                File(defaultCompat, ".dd-shared-prefix").isFile)
        val prefix = if (useDefault) defaultPrefix else (game.protonPrefix ?: defaultPrefix)
        val saves = prefix?.let { p -> if (ubisoft(game)) root?.let { ubisoftSaves(p, it) }.orEmpty() else locate(p, game) }.orEmpty()
        return Game(game, prefix, saves, root)
    }

    fun saves(context: Context, prefix: File, game: Library.SteamGame): List<SaveDir> =
        if (ubisoft(game)) ubisoftRoot(context, game)?.let { ubisoftSaves(prefix, it) }.orEmpty() else locate(prefix, game)

    fun deleteGameSaves(context: Context, game: Game): Int {
        var deleted = 0
        val prefix = game.prefix
        if (prefix != null) {
            val userRoot = profile(prefix).canonicalFile
            for (save in game.saves) {
                val target = File(userRoot, save.relPath).canonicalFile
                if (target.path.startsWith(userRoot.path + File.separator) && target.exists()) {
                    if (com.droiddeck.launcher.files.FileOps.delete(target)) deleted++
                }
            }
        }
        val steamAppId = com.droiddeck.launcher.stores.steam.SteamCloudSync.steamAppIdOf(game.game)
        if (steamAppId != null) {
            steamUserdataRemote(context, steamAppId)?.takeIf { it.exists() }?.let { remote ->
                if (com.droiddeck.launcher.files.FileOps.delete(remote)) deleted++
            }
            if (prefix != null) {
                val gseRemote = File(profile(prefix), "AppData/Roaming/GSE Saves/$steamAppId/remote")
                if (gseRemote.exists() && com.droiddeck.launcher.files.FileOps.delete(gseRemote)) deleted++
                val parent = prefix.parentFile
                if (parent != null && !com.droiddeck.launcher.storage.SteamStorage.isSharedPrefixName(parent.name) &&
                    !File(parent, ".dd-shared-prefix").isFile) {
                    val nosteamGse = File(File(parent.path + "-nosteam", "pfx"), "drive_c/users/$USER/AppData/Roaming/GSE Saves/$steamAppId/remote")
                    if (nosteamGse.exists() && com.droiddeck.launcher.files.FileOps.delete(nosteamGse)) deleted++
                }
            }
        }
        return deleted
    }

    private fun ubisoftRoot(context: Context, game: Library.SteamGame): String? {
        val product = game.gameFiles?.let { com.droiddeck.launcher.stores.StoreGameSidecar.read(it) }?.extra?.get("productId")?.toLongOrNull() ?: return null
        val user = com.droiddeck.launcher.stores.ubisoft.UbisoftAuth.load(context)?.userId
        if (user.isNullOrEmpty() || user.contains('/') || user.contains("..")) return null
        return "Saved Games/Ubisoft/$user/$product"
    }

    private fun ubisoft(game: Library.SteamGame) = game.source == com.droiddeck.launcher.stores.Store.UBISOFT.id

    private fun ubisoftSaves(prefix: File, rel: String): List<SaveDir> {
        val files = File(profile(prefix), rel).walkTopDown().filter { it.isFile }.toList()
        return if (files.isEmpty()) emptyList() else listOf(SaveDir(rel, files.size, files.sumOf { it.length() }))
    }


    private val SAVE_ROOTS = listOf("Documents/My Games", "Saved Games", "AppData/Roaming", "Documents", "AppData/Local", "AppData/LocalLow")
    private const val KEEP_THRESHOLD = 50

    private fun profile(prefix: File) = File(prefix, "drive_c/users/$USER")

    fun locate(prefix: File, game: Library.SteamGame): List<SaveDir> {
        val profile = profile(prefix)
        if (!profile.isDirectory) return emptyList()
        val ids = listOfNotNull(game.name, game.gameFiles?.name).map(::ident).filter { it.norm.isNotEmpty() }
        if (ids.isEmpty()) return emptyList()
        val hits = LinkedHashMap<String, Int>()
        fun consider(dir: File) {
            val d = ident(dir.name)
            if (d.norm.isEmpty()) return
            val s = ids.maxOf { score(it, d) }
            if (s < KEEP_THRESHOLD) return
            val rel = dir.relativeTo(profile).path.replace(File.separatorChar, '/')
            if ((hits[rel] ?: -1) < s) hits[rel] = s
        }
        for (root in SAVE_ROOTS) {
            File(profile, root).listFiles()?.filter { it.isDirectory }?.forEach { d1 ->
                consider(d1)
                d1.listFiles()?.filter { it.isDirectory }?.forEach(::consider)
            }
        }
        val kept = ArrayList<String>()
        for (rel in hits.entries.sortedByDescending { it.value }.map { it.key }) {
            if (kept.none { rel == it || rel.startsWith("$it/") }) kept.add(rel)
        }
        return kept.map { rel ->
            var files = 0
            var bytes = 0L
            File(profile, rel).walkTopDown().filter { it.isFile }.forEach { files++; bytes += it.length() }
            SaveDir(rel, files, bytes)
        }.filter { it.files > 0 }
    }

    private data class Ident(val norm: String, val tokens: Set<String>)

    private fun ident(raw: String): Ident {
        val cleaned = raw.lowercase().replace("®", "").replace("™", "").replace("©", "")
        return Ident(cleaned.filter { it.isLetterOrDigit() }, cleaned.split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }.toSet())
    }

    private fun score(a: Ident, b: Ident): Int {
        if (a.norm.isEmpty() || b.norm.isEmpty()) return 0
        if (a.norm == b.norm) return 100
        if (a.norm.contains(b.norm) || b.norm.contains(a.norm)) return 70
        if (a.tokens.isNotEmpty() && b.tokens.isNotEmpty() &&
            a.tokens.intersect(b.tokens).size.toDouble() / minOf(a.tokens.size, b.tokens.size) >= 0.5) return 50
        return if (1.0 - levenshtein(a.norm, b.norm).toDouble() / maxOf(a.norm.length, b.norm.length) >= 0.85) 40 else 0
    }

    private fun levenshtein(a: String, b: String): Int {
        val prev = IntArray(b.length + 1) { it }
        val cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) cur[j] = minOf(cur[j - 1] + 1, prev[j] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            System.arraycopy(cur, 0, prev, 0, cur.size)
        }
        return prev[b.length]
    }


    private fun stamp() = SimpleDateFormat("yyyy-MM-dd_HHmm", Locale.US).format(Date())
    private fun safe(name: String) = name.replace(Regex("[/\\\\:*?\"<>|]"), "_").trim().ifEmpty { "game" }

    fun export(context: Context, game: Game, layout: Layout, dir: File): Pair<File, Int> {
        val prefix = game.prefix ?: error(context.getString(R.string.saves_not_launched, game.game.name))
        val roots = game.saves.map { it.relPath }
        if (roots.isEmpty() && ubisoft(game.game)) error(context.getString(R.string.saves_none_found, game.game.name))
        dir.mkdirs()
        val out = File(dir, "${safe(game.game.name)}_${stamp()}.zip")
        val steamAppId = if (layout == Layout.STEAM) com.droiddeck.launcher.stores.steam.SteamCloudSync.steamAppIdOf(game.game) else null
        val remoteDir = steamAppId?.let { steamUserdataRemote(context, it)?.takeIf(File::isDirectory) }
            ?: steamAppId?.let { File(profile(prefix), "AppData/Roaming/GSE Saves/$it/remote").takeIf(File::isDirectory) }
        val count = zipProfile(profile(prefix), roots.ifEmpty { null }, layout, out, steamAppId, remoteDir)
        if (count == 0) { out.delete(); error(context.getString(R.string.saves_none_found, game.game.name)) }
        return out to count
    }

    private fun zipProfile(
        profile: File,
        roots: List<String>?,
        layout: Layout,
        out: File,
        steamAppId: Int? = null,
        steamRemoteDir: File? = null,
    ): Int {
        var count = 0
        ZipOutputStream(BufferedOutputStream(FileOutputStream(out))).use { zos ->
            if (profile.isDirectory) {
                val scope = roots?.map { File(profile, it) }?.filter { it.exists() } ?: listOf(profile)
                for (top in scope) top.walkTopDown()
                    .onEnter { d ->
                        d.relativeTo(profile).path.replace(File.separatorChar, '/').let {
                            !it.equals("AppData/Local/Temp", true) &&
                                !it.equals("AppData/Local/CrashDumps", true) &&
                                !(layout == Layout.STEAM && (it.equals("AppData/Roaming/GSE Saves", true) || it.equals("AppData/Roaming/Microsoft", true)))
                        }
                    }
                    .filter { it.isFile }
                    .forEach { f ->
                        val rel = f.relativeTo(profile).path.replace(File.separatorChar, '/')
                        zos.putNextEntry(ZipEntry("${layout.rootPrefix}users/${layout.user}/$rel"))
                        f.inputStream().use { it.copyTo(zos) }
                        zos.closeEntry()
                        count++
                    }
            }
            if (steamAppId != null && steamRemoteDir != null && steamRemoteDir.isDirectory) {
                steamRemoteDir.walkTopDown().filter { it.isFile }.forEach { f ->
                    val rel = f.relativeTo(steamRemoteDir).path.replace(File.separatorChar, '/')
                    zos.putNextEntry(ZipEntry("steam_userdata/$steamAppId/remote/$rel"))
                    f.inputStream().use { it.copyTo(zos) }
                    zos.closeEntry()
                    count++
                }
            }
        }
        return count
    }


    fun import(context: Context, game: Game, zip: File): Pair<Int, File?> {
        val prefix = game.prefix ?: error(context.getString(R.string.saves_not_launched, game.game.name))
        val driveC = File(prefix, "drive_c")
        if (!looksLikeSaveZip(zip)) error(context.getString(R.string.saves_not_save_zip, zip.name))
        if (!driveC.isDirectory) profile(prefix).mkdirs()

        val scoped = if (ubisoft(game.game)) game.root ?: error(context.getString(R.string.saves_none_found, game.game.name)) else null
        if (scoped != null) {
            val base = File(profile(prefix), scoped).canonicalFile
            val eligible = ZipInputStream(BufferedInputStream(zip.inputStream())).use { zis ->
                generateSequence { zis.nextEntry }.any { e -> !e.isDirectory && remap(e.name)?.let { File(driveC, it).canonicalFile.path.startsWith(base.path + File.separator) } == true }
            }
            if (!eligible) error(context.getString(R.string.saves_not_save_zip, zip.name))
        }
        backupsDir().mkdirs()
        val backup = File(backupsDir(), "${safe(game.game.name)}_${stamp()}_${System.currentTimeMillis()}.zip")
        val steamAppId = com.droiddeck.launcher.stores.steam.SteamCloudSync.steamAppIdOf(game.game)
        val existingRemote = steamAppId?.let { steamUserdataRemote(context, it)?.takeIf(File::isDirectory) }
        val backedUp = if (scoped != null && File(profile(prefix), scoped).walkTopDown().none { it.isFile }) 0
            else zipProfile(profile(prefix), scoped?.let(::listOf), Layout.STEAM, backup, steamAppId, existingRemote)
        if (backedUp == 0) backup.delete()

        val base = (if (scoped != null) File(profile(prefix), scoped) else driveC).canonicalFile
        val remoteTarget = steamAppId?.let { steamUserdataRemote(context, it) }
        val gseRemoteTarget = steamAppId?.let { id ->
            val parent = prefix.parentFile ?: return@let null
            val shared = com.droiddeck.launcher.storage.SteamStorage.isSharedPrefixName(parent.name) ||
                File(parent, ".dd-shared-prefix").isFile
            val gsePfx = if (shared) prefix else File(parent.path + "-nosteam", "pfx")
            if (gsePfx.isDirectory) File(profile(gsePfx), "AppData/Roaming/GSE Saves/$id/remote") else null
        }
        var written = 0
        ZipInputStream(BufferedInputStream(zip.inputStream())).use { zis ->
            var e = zis.nextEntry
            while (e != null) {
                val steamRel = steamUserdataRel(e.name)
                if (steamRel != null && remoteTarget != null) {
                    val out = File(remoteTarget, steamRel).canonicalFile
                    if (out.path.startsWith(remoteTarget.canonicalFile.path + File.separator)) {
                        if (e.isDirectory) out.mkdirs()
                        else {
                            out.parentFile?.mkdirs()
                            Files.copy(zis, out.toPath(), StandardCopyOption.REPLACE_EXISTING)
                            written++
                            if (gseRemoteTarget != null) {
                                val mirror = File(gseRemoteTarget, steamRel)
                                mirror.parentFile?.mkdirs()
                                runCatching { Files.copy(out.toPath(), mirror.toPath(), StandardCopyOption.REPLACE_EXISTING) }
                            }
                        }
                    }
                } else {
                    remap(e.name)?.let { rel ->
                        val out = File(driveC, rel).canonicalFile
                        if (out.path.startsWith(base.path + File.separator)) {
                            if (e.isDirectory) out.mkdirs()
                            else {
                                out.parentFile?.mkdirs()
                                Files.copy(zis, out.toPath(), StandardCopyOption.REPLACE_EXISTING)
                                written++
                            }
                        }
                    }
                }
                zis.closeEntry()
                e = zis.nextEntry
            }
        }
        return written to backup.takeIf { it.exists() }
    }

    fun layoutOf(zip: File): Layout? = runCatching {
        ZipInputStream(BufferedInputStream(zip.inputStream())).use { zis ->
            var e = zis.nextEntry
            var detected: Layout? = null
            while (e != null) {
                if (steamUserdataRel(e.name) != null) return@use Layout.STEAM
                val segs = driveCSegments(e.name)
                if (segs != null && segs.size >= 2 && segs[0].equals("users", true) && !segs[1].equals("Public", true))
                    detected = if (segs[1].equals("xuser", true)) Layout.WINLATOR else Layout.GAMEHUB
                e = zis.nextEntry
            }
            detected
        }
    }.getOrNull()

    private fun looksLikeSaveZip(zip: File): Boolean = runCatching {
        ZipInputStream(BufferedInputStream(zip.inputStream())).use { zis ->
            var e = zis.nextEntry
            while (e != null) {
                if (driveCSegments(e.name) != null || steamUserdataRel(e.name) != null) return@use true
                e = zis.nextEntry
            }
            false
        }
    }.getOrDefault(false)

    private fun steamUserdataRel(raw: String): String? {
        val segs = raw.replace('\\', '/').trimStart('/').split("/").filter { it.isNotEmpty() && it != "." }
        if (segs.size < 4 || !segs[0].equals("steam_userdata", true) || !segs[2].equals("remote", true)) return null
        val rest = segs.drop(3)
        if (rest.isEmpty() || rest.any { it == ".." }) return null
        return rest.joinToString("/")
    }

    private fun remap(raw: String): String? {
        val segs = driveCSegments(raw)?.takeIf { it.isNotEmpty() } ?: return null
        if (segs.any { it == ".." }) return null
        if (segs[0].equals("proton_shortcuts", true)) return null
        val last = segs.last().lowercase()
        if ((last.endsWith(".lnk") || last.endsWith(".desktop") || last.endsWith(".url")) && segs.any { it.equals("Desktop", true) }) return null
        if (segs.size >= 2 && segs[0].equals("users", true) && !segs[1].equals("Public", true)) segs[1] = USER
        return segs.joinToString("/")
    }

    private fun driveCSegments(raw: String): MutableList<String>? {
        val segs = raw.replace('\\', '/').trimStart('/').split("/").filter { it.isNotEmpty() && it != "." }
        if (segs.isEmpty() || !segs[0].equals("drive_c", true)) return null
        return segs.drop(1).toMutableList()
    }
}
