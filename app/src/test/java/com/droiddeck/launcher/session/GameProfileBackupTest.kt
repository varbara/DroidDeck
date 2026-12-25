package com.droiddeck.launcher.session

import android.content.Context
import com.droiddeck.launcher.core.GameEnvironment
import com.droiddeck.launcher.runtime.LinuxRuntime
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class GameProfileBackupTest {
    private lateinit var context: Context
    private lateinit var dir: File

    @Before fun setUp() {
        context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("session", Context.MODE_PRIVATE).edit().clear().commit()
        File(context.filesDir, "game-environment.json").delete()
        File(LinuxRuntime.rootDir(context), "root/.config/droiddeck/game-environment.json").delete()
        dir = File(context.cacheDir, "profile-backup-test").apply {
            deleteRecursively()
            mkdirs()
        }
    }

    @After fun tearDown() {
        dir.deleteRecursively()
        File(context.filesDir, "game-environment.json").delete()
        File(LinuxRuntime.rootDir(context), "root/.config/droiddeck/game-environment.json").delete()
    }

    @Test fun v2ExportAndImportRoundTrip() {
        GameEnvironmentStore.save(
            context,
            GameEnvironment.Config(
                games = mapOf(
                    "42" to mapOf(
                        "DROIDDECK_GAME_RESOLUTION" to "1280x720",
                        "DROIDDECK_LOW_SPEC_PRESET" to "performance",
                        "WINEDLLOVERRIDES" to "d3d11=n,b",
                    ),
                ),
                dxvkConfigGames = mapOf("42" to "d3d9.samplerAnisotropy = 4; d3d11.samplerAnisotropy = 4"),
            ),
        )

        val (out, _) = GameProfileBackup.export(
            context,
            "Test Game",
            "42",
            dir,
            store = "steam",
            launchOptions = "STEAM_COMPAT_DATA_PATH=/tmp/pfx -dx11 -windowed %command%",
            note = "Use Proton 9",
        )
        val json = JSONObject(out.readText(Charsets.UTF_8))
        assertEquals(2, json.getInt("version"))
        assertEquals("Test Game", json.getString("gameName"))
        assertEquals("steam", json.getString("store"))
        assertEquals("42", json.getString("scope"))
        assertEquals("-dx11 -windowed %command%", json.getString("launchOptions"))
        assertEquals("d3d9.samplerAnisotropy = 4; d3d11.samplerAnisotropy = 4", json.getString("dxvkConfig"))
        assertEquals("Use Proton 9", json.getString("note"))
        assertEquals("1280x720", json.getJSONObject("env").getString("DROIDDECK_GAME_RESOLUTION"))
        assertFalse(json.has("frameGen"))
        assertFalse(json.has("display"))

        var appliedLaunch: String? = null
        val count = GameProfileBackup.import(context, "43", out) { appliedLaunch = it }

        val restored = GameEnvironmentStore.read(context)
        assertEquals("1280x720", restored.games["43"]?.get("DROIDDECK_GAME_RESOLUTION"))
        assertEquals("performance", restored.games["43"]?.get("DROIDDECK_LOW_SPEC_PRESET"))
        assertEquals("d3d11=n,b", restored.games["43"]?.get("WINEDLLOVERRIDES"))
        assertEquals("d3d9.samplerAnisotropy = 4; d3d11.samplerAnisotropy = 4", restored.dxvkConfigGames["43"])
        assertEquals("-dx11 -windowed %command%", appliedLaunch)
        assertEquals(5, count)
    }

    @Test fun version1ConfigStillImports() {
        val file = File(dir, "v1.json")
        file.writeText(
            JSONObject()
                .put("version", 1)
                .put("gameName", "Old Game")
                .put("scope", "42")
                .put("env", JSONObject().put("WINEDLLOVERRIDES", "d3d9=n,b"))
                .toString(),
            Charsets.UTF_8,
        )

        var called = false
        val count = GameProfileBackup.import(context, "42", file) { called = true }

        assertEquals("d3d9=n,b", GameEnvironmentStore.read(context).games["42"]?.get("WINEDLLOVERRIDES"))
        assertFalse(called)
        assertEquals(1, count)
    }

    @Test fun launchOptionsSanitizationKeepsFlagsAndStripsCompatPath() {
        assertEquals(
            "-dx11 -windowed %command%",
            GameProfileBackup.cleanLaunchOptions(
                "STEAM_COMPAT_DATA_PATH=\"/tmp/my pfx\" -dx11 STEAM_COMPAT_DATA_PATH=/other -windowed %command%",
            ),
        )
        assertEquals(
            "%command% -dx11",
            GameProfileBackup.cleanLaunchOptions("STEAM_COMPAT_DATA_PATH=/tmp/pfx %command% -dx11"),
        )
    }

    @Test fun summarizeListsConfigContents() {
        val json = JSONObject()
            .put("version", 2)
            .put("store", "epic")
            .put("hardware", JSONObject().put("device", "Pixel 9").put("gpu", "Adreno 740"))
            .put("launchOptions", "-dx11")
            .put(
                "env",
                JSONObject()
                    .put("DROIDDECK_GAME_RESOLUTION", "1920x1080")
                    .put("DROIDDECK_LOW_SPEC_PRESET", "balanced")
                    .put("WINEDLLOVERRIDES", "d3d11=n,b"),
            )
            .put("dxvkConfig", "d3d11.samplerAnisotropy = 8")
            .put("proton", "Proton 9")
            .put("winComponents", JSONArray().put("vcrun2022"))
            .put("note", "Works with -dx11")

        val summary = GameProfileBackup.summarize(json)
        assertTrue(summary.contains("Store: Epic"))
        assertTrue(summary.contains("Device/GPU: Pixel 9 / Adreno 740"))
        assertTrue(summary.contains("Launch options: -dx11"))
        assertTrue(summary.contains("Resolution: 1920x1080"))
        assertTrue(summary.contains("Low-Spec: balanced"))
        assertTrue(summary.contains("DXVK config: d3d11.samplerAnisotropy = 8"))
        assertTrue(summary.contains("Env vars (3):"))
        assertTrue(summary.contains("WINEDLLOVERRIDES"))
        assertTrue(summary.contains("Proton: Proton 9"))
        assertTrue(summary.contains("Win components: vcrun2022"))
        assertTrue(summary.contains("Note: Works with -dx11"))
    }
}
