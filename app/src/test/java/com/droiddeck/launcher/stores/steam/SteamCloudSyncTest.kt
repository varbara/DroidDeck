package com.droiddeck.launcher.stores.steam

import com.droiddeck.launcher.runtime.LinuxRuntime
import com.droiddeck.launcher.session.ComponentsManager
import com.droiddeck.launcher.session.GameEnvironmentStore
import com.droiddeck.launcher.session.ProtonDefault
import org.junit.Assert.assertEquals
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
}
