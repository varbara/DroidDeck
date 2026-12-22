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
