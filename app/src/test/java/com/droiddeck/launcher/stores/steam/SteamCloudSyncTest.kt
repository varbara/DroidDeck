package com.droiddeck.launcher.stores.steam

import com.droiddeck.launcher.runtime.LinuxRuntime
import com.droiddeck.launcher.session.ComponentsManager
import com.droiddeck.launcher.session.GameEnvironmentStore
import com.droiddeck.launcher.session.ProtonDefault
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SteamCloudSyncTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val appId = 413150
    private val compatRoot get() = File(LinuxRuntime.rootDir(context), "root/.local/share/Steam/steamapps/compatdata")

    @Before
    fun clean() {
        File(LinuxRuntime.rootDir(context), "root/.local/share").deleteRecursively()
        File(context.filesDir, "game-environment.json").delete()
    }

    private fun proton(dir: String) =
        ComponentsManager.Proton(dir, dir, File("/x/$dir"), "/x/$dir", "1", false)

    @Test
    fun theSharedPrefixForTheGamesProtonWins() {
        compatRoot.mkdirs()
        val chosen = File(compatRoot, "shared-DroidDeck-Proton-11").apply { mkdirs(); setLastModified(1_000) }
        File(compatRoot, "shared-GE-Proton11-7").apply { mkdirs(); setLastModified(9_000) }
        ProtonDefault.requestGame(context, appId.toString(), proton("DroidDeck-Proton-11"))

        assertEquals(chosen, SteamCloudSync.resolveCompatDir(context, appId, compatRoot))
    }

    @Test
    fun withoutAChoiceTheNewestSharedPrefixWins() {
        compatRoot.mkdirs()
        File(compatRoot, "shared-old").apply { mkdirs(); setLastModified(1_000) }
        val newest = File(compatRoot, "shared-new").apply { mkdirs(); setLastModified(9_000) }

        assertEquals(newest, SteamCloudSync.resolveCompatDir(context, appId, compatRoot))
    }

    @Test
    fun withoutASharedPrefixOrWithTheSettingOffTheGamePrefixIsUsed() {
        compatRoot.mkdirs()
        assertEquals(File(compatRoot, appId.toString()), SteamCloudSync.resolveCompatDir(context, appId, compatRoot))

        File(compatRoot, "shared-DroidDeck-Proton-11").mkdirs()
        GameEnvironmentStore.setGameSharedPrefix(context, appId.toString(), false)
        assertEquals(File(compatRoot, appId.toString()), SteamCloudSync.resolveCompatDir(context, appId, compatRoot))
    }

    @Test
    fun mirrorCopiesNewerSavesBothWaysAndKeepsNewerFiles() {
        val root = File(context.cacheDir, "cloud-mirror-test").apply { deleteRecursively(); mkdirs() }
        val steamRoot = File(root, "steam")
        val compatDir = File(root, "compat")
        val gseRemote = File(compatDir, "pfx/drive_c/users/steamuser/AppData/Roaming/GSE Saves/$appId/remote")
        val userRemote = File(steamRoot, "userdata/123456/$appId/remote")
        gseRemote.mkdirs()
        userRemote.mkdirs()

        val gseNewer = File(gseRemote, "from-gse.sav").apply { writeText("gse-new"); setLastModified(2_000) }
        File(userRemote, "from-gse.sav").apply { writeText("user-old"); setLastModified(1_000) }
        File(gseRemote, "user-wins.sav").apply { writeText("gse-old"); setLastModified(1_000) }
        val userNewer = File(userRemote, "user-wins.sav").apply { writeText("user-new"); setLastModified(2_000) }
        val userSource = File(userRemote, "from-user.sav").apply { writeText("user-new"); setLastModified(2_000) }
        File(gseRemote, "from-user.sav").apply { writeText("gse-old"); setLastModified(1_000) }

        SteamCloudSync.mirrorGseAndUserdata(steamRoot, compatDir, appId)

        assertEquals("gse-new", File(userRemote, "from-gse.sav").readText())
        assertEquals(gseNewer.lastModified(), File(userRemote, "from-gse.sav").lastModified())
        assertEquals("user-new", File(gseRemote, "user-wins.sav").readText())
        assertEquals(userNewer.lastModified(), File(gseRemote, "user-wins.sav").lastModified())
        assertEquals("user-new", File(gseRemote, "from-user.sav").readText())
        assertEquals(userSource.lastModified(), File(gseRemote, "from-user.sav").lastModified())
    }

    @Test
    fun nosteamCompatDirOnlyAppliesToPerGamePrefixWithNosteamSibling() {
        val root = File(context.cacheDir, "cloud-nosteam-test").apply { deleteRecursively(); mkdirs() }
        val compat = File(root, "413150")
        val nosteam = File(root, "413150-nosteam")
        compat.mkdirs()
        assertEquals(null, SteamCloudSync.nosteamCompatDir(compat))

        nosteam.mkdirs()
        assertEquals(nosteam, SteamCloudSync.nosteamCompatDir(compat))
        assertEquals(null, SteamCloudSync.nosteamCompatDir(nosteam))
        assertEquals(null, SteamCloudSync.nosteamCompatDir(File(root, "shared-Proton")))
    }

    @Test
    fun mirrorGseAndUserdataAlsoMirrorsNosteamPrefix() {
        val root = File(context.cacheDir, "cloud-nosteam-mirror").apply { deleteRecursively(); mkdirs() }
        val steamRoot = File(root, "steam")
        val compatDir = File(root, "compat")
        val nosteamDir = File(root, "compat-nosteam")
        val userRemote = File(steamRoot, "userdata/123456/$appId/remote").apply { mkdirs() }
        val compatGse = File(compatDir, "pfx/drive_c/users/steamuser/AppData/Roaming/GSE Saves/$appId/remote").apply { mkdirs() }
        val nosteamGse = File(nosteamDir, "pfx/drive_c/users/steamuser/AppData/Roaming/GSE Saves/$appId/remote").apply { mkdirs() }

        File(userRemote, "cloud.sav").apply { writeText("cloud-new"); setLastModified(2_000) }
        File(nosteamGse, "cloud.sav").apply { writeText("nosteam-old"); setLastModified(1_000) }
        File(nosteamGse, "local.sav").apply { writeText("nosteam-new"); setLastModified(2_000) }

        SteamCloudSync.mirrorGseAndUserdata(steamRoot, compatDir, appId)

        assertEquals("cloud-new", File(nosteamGse, "cloud.sav").readText())
        assertEquals("cloud-new", File(compatGse, "cloud.sav").readText())
        assertEquals("nosteam-new", File(userRemote, "local.sav").readText())
    }

    @Test
    fun mirrorUserProfileSavesCopiesNewerSavesButSkipsGseTempCacheAndSymlinks() {
        val root = File(context.cacheDir, "cloud-profile-mirror").apply { deleteRecursively(); mkdirs() }
        val srcCompat = File(root, "compat-nosteam")
        val dstCompat = File(root, "compat")
        val srcUser = File(srcCompat, "pfx/drive_c/users/steamuser").apply { mkdirs() }
        val dstUser = File(dstCompat, "pfx/drive_c/users/steamuser").apply { mkdirs() }

        val docs = File(srcUser, "Documents/MyGame").apply { mkdirs() }
        val save = File(docs, "slot.sav").apply { writeText("new"); setLastModified(5_000) }
        File(dstUser, "Documents/MyGame/slot.sav").apply { writeText("old"); setLastModified(1_000) }
        val older = File(srcUser, "Documents/MyGame/older.sav").apply { writeText("older"); setLastModified(1_000) }
        File(dstUser, "Documents/MyGame/older.sav").apply { writeText("newer"); setLastModified(9_000) }
        val gse = File(srcUser, "AppData/Roaming/GSE Saves/$appId/remote/gse.sav").apply { parentFile.mkdirs(); writeText("gse") }
        val temp = File(srcUser, "AppData/Local/Temp/t.tmp").apply { parentFile.mkdirs(); writeText("temp") }
        val cache = File(srcUser, "AppData/Local/Cache/c.dat").apply { parentFile.mkdirs(); writeText("cache") }
        val link = File(srcUser, "Documents/MyGame/link.sav").toPath()
        java.nio.file.Files.createSymbolicLink(link, save.toPath())

        SteamCloudSync.mirrorUserProfileSaves(srcCompat, dstCompat)

        assertEquals("new", File(dstUser, "Documents/MyGame/slot.sav").readText())
        assertEquals(save.lastModified(), File(dstUser, "Documents/MyGame/slot.sav").lastModified())
        assertEquals("newer", File(dstUser, "Documents/MyGame/older.sav").readText())
        assertEquals(9_000L, File(dstUser, "Documents/MyGame/older.sav").lastModified())
        assertEquals(1_000L, older.lastModified())
        assertFalse(File(dstUser, "AppData/Roaming/GSE Saves/$appId/remote/gse.sav").exists())
        assertFalse(File(dstUser, "AppData/Local/Temp/t.tmp").exists())
        assertFalse(File(dstUser, "AppData/Local/Cache/c.dat").exists())
        assertFalse(File(dstUser, "Documents/MyGame/link.sav").exists())
        assertEquals("gse", gse.readText())
        assertEquals("temp", temp.readText())
        assertEquals("cache", cache.readText())
    }

    @Test
    fun awaitingWithNoPendingPrelaunchSyncReturnsImmediately() {
        assertFalse(SteamCloudSync.awaitPreLaunchSync(4_000L))
        assertFalse(SteamCloudSync.awaitPreLaunchSync())
    }

    @Test
    fun invalidAppIdDoesNotStartPrelaunchSync() {
        SteamCloudSync.beginPreLaunchSync(context, 0)
        assertFalse(SteamCloudSync.awaitPreLaunchSync(1_000L))
    }
}
