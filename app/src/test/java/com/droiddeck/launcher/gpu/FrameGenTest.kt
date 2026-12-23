package com.droiddeck.launcher.gpu

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class FrameGenTest {
    private lateinit var context: Context

    @Before fun setUp() {
        context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("frame_gen", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test fun offUntilPicked() {
        assertEquals(FrameGen.Mode.OFF, FrameGen.mode(context))
    }

    @Test fun adaptiveTargetIsKept() {
        FrameGen.set(context, FrameGen.Mode(FrameGen.ENGINE_LSFG, target = 90))
        assertEquals(FrameGen.Mode(FrameGen.ENGINE_LSFG, target = 90), FrameGen.mode(context))
    }

    @Test fun customAdaptiveTargetIsKeptPerGameAndClamped() {
        FrameGen.set(context, FrameGen.Mode(FrameGen.ENGINE_LSFG, target = 72))
        assertEquals(FrameGen.Mode(FrameGen.ENGINE_LSFG, target = 72), FrameGen.mode(context))

        FrameGen.setForGame(context, "12345", FrameGen.Mode(FrameGen.ENGINE_LSFG, target = 50))
        assertEquals(FrameGen.Mode(FrameGen.ENGINE_LSFG, target = 50), FrameGen.mode(context, "12345"))

        val prefs = context.getSharedPreferences("frame_gen", Context.MODE_PRIVATE)
        prefs.edit().putInt("target", 500).commit()
        assertEquals(FrameGen.Mode(FrameGen.ENGINE_LSFG, target = FrameGen.ADAPTIVE_TARGET_MAX), FrameGen.mode(context))
        prefs.edit().putInt("target", 5).commit()
        assertEquals(FrameGen.Mode(FrameGen.ENGINE_LSFG, target = FrameGen.ADAPTIVE_TARGET_MIN), FrameGen.mode(context))
    }

    @Test fun zeroFgModeRoundTrips() {
        FrameGen.set(context, FrameGen.Mode(FrameGen.ENGINE_ZEROFG, 3))
        assertEquals(FrameGen.Mode(FrameGen.ENGINE_ZEROFG, 3), FrameGen.mode(context))
    }

    @Test fun zeroFgDoesNotKeepAdaptiveTarget() {
        FrameGen.set(context, FrameGen.Mode(FrameGen.ENGINE_ZEROFG, multiplier = 4, target = 60))
        assertEquals(FrameGen.Mode(FrameGen.ENGINE_ZEROFG, 4), FrameGen.mode(context))
    }

    @Test fun fixedMultiplierReplacesATarget() {
        FrameGen.set(context, FrameGen.Mode(FrameGen.ENGINE_LSFG, target = 120))
        FrameGen.set(context, FrameGen.Mode(FrameGen.ENGINE_LSFG, 3))
        assertEquals(FrameGen.Mode(FrameGen.ENGINE_LSFG, 3), FrameGen.mode(context))
    }

    @Test fun onlyLsfgIsAdaptive() {
        context.getSharedPreferences("frame_gen", Context.MODE_PRIVATE).edit()
            .putString("engine", FrameGen.ENGINE_DDFG).putInt("multiplier", 4).putInt("target", 60).commit()
        assertEquals(FrameGen.Mode(FrameGen.ENGINE_DDFG, 4), FrameGen.mode(context))
    }

    @Test fun lsfgModelDefaultsToLsfg31() {
        assertEquals(FrameGen.LSFG_MODEL_31, FrameGen.lsfgModel(context))
    }

    @Test fun lsfgModelStaysGlobalAcrossGameProfiles() {
        FrameGen.setLsfgModel(context, FrameGen.LSFG_MODEL_4)
        FrameGen.setForGame(context, "42", FrameGen.Mode(FrameGen.ENGINE_LSFG, 3))
        FrameGen.clearGlobal(context)
        assertEquals(FrameGen.LSFG_MODEL_4, FrameGen.lsfgModel(context))
    }

    @Test fun anUnknownLsfgModelFallsBackToLsfg31() {
        context.getSharedPreferences("frame_gen", Context.MODE_PRIVATE).edit().putInt("lsfg_model", 7).commit()
        assertEquals(FrameGen.LSFG_MODEL_31, FrameGen.lsfgModel(context))
    }

    @Test fun lsfg4HidesTheNpuTag() {
        val mode = FrameGen.Mode(FrameGen.ENGINE_LSFG, 2, npu = true)
        assertTrue(FrameGen.label(context, mode).endsWith(" · NPU"))
        FrameGen.setLsfgModel(context, FrameGen.LSFG_MODEL_4)
        assertFalse(FrameGen.label(context, mode).contains("NPU"))
    }

    @Test fun aSavedWinFgChoiceBecomesDdFg() {
        context.getSharedPreferences("frame_gen", Context.MODE_PRIVATE).edit()
            .putString("engine", "winfg").putInt("multiplier", 2).commit()
        assertEquals(FrameGen.Mode(FrameGen.ENGINE_DDFG, 2), FrameGen.mode(context))
    }

    @Test fun perGameOverrideIsIsolatedFromGlobalMode() {
        val global = FrameGen.Mode(FrameGen.ENGINE_LSFG, target = 90)
        val game = FrameGen.Mode(FrameGen.ENGINE_DDFG, 3)

        FrameGen.set(context, global)
        FrameGen.setForGame(context, "12345", game)

        assertEquals(global, FrameGen.mode(context))
        assertEquals(game, FrameGen.mode(context, "12345"))
        assertTrue(FrameGen.hasGameOverride(context, "12345"))

        FrameGen.clearGame(context, "12345")

        assertFalse(FrameGen.hasGameOverride(context, "12345"))
        assertEquals(global, FrameGen.mode(context, "12345"))
    }

    @Test fun theNpuIsOffUntilPicked() {
        FrameGen.set(context, FrameGen.Mode(FrameGen.ENGINE_LSFG, 3))
        assertFalse(FrameGen.mode(context).npu)
    }

    @Test fun theNpuChoiceIsKeptWithTheModeAndPerGame() {
        val global = FrameGen.Mode(FrameGen.ENGINE_LSFG, target = 90, npu = true)
        val game = FrameGen.Mode(FrameGen.ENGINE_LSFG, 2)

        FrameGen.set(context, global)
        FrameGen.setForGame(context, "12345", game)

        assertEquals(global, FrameGen.mode(context))
        assertEquals(game, FrameGen.mode(context, "12345"))

        FrameGen.setForGame(context, "12345", game.copy(npu = true))
        FrameGen.set(context, global.copy(npu = false))

        assertTrue(FrameGen.mode(context, "12345").npu)
        assertFalse(FrameGen.mode(context).npu)

        FrameGen.clearGame(context, "12345")
        FrameGen.set(context, global)
        assertEquals(global, FrameGen.mode(context, "12345"))

        FrameGen.clearGlobal(context)
        assertEquals(FrameGen.Mode.OFF, FrameGen.mode(context))
    }

    @Test fun switchingFrameGenerationOffKeepsTheNpuChoice() {
        FrameGen.set(context, FrameGen.Mode.OFF.copy(multiplier = 3, npu = true))
        assertEquals(FrameGen.Mode(FrameGen.ENGINE_OFF, 3, npu = true), FrameGen.mode(context))
    }

}
