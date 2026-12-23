package com.droiddeck.launcher.core

import org.junit.Assert.assertEquals
import org.junit.Test

class LowSpecPresetTest {
    @Test fun ofParsesAllModesCaseInsensitivelyAndDefaultsOff() {
        assertEquals(LowSpecPreset.Mode.OFF, LowSpecPreset.of(null))
        assertEquals(LowSpecPreset.Mode.OFF, LowSpecPreset.of(""))
        assertEquals(LowSpecPreset.Mode.OFF, LowSpecPreset.of("unknown"))
        assertEquals(LowSpecPreset.Mode.OFF, LowSpecPreset.of("off"))
        assertEquals(LowSpecPreset.Mode.BALANCED, LowSpecPreset.of("balanced"))
        assertEquals(LowSpecPreset.Mode.BALANCED, LowSpecPreset.of("BALANCED"))
        assertEquals(LowSpecPreset.Mode.LOW, LowSpecPreset.of("low"))
        assertEquals(LowSpecPreset.Mode.LOW, LowSpecPreset.of(" Low "))
        assertEquals(LowSpecPreset.Mode.ULTRA, LowSpecPreset.of("ultra"))
        assertEquals(LowSpecPreset.Mode.ULTRA, LowSpecPreset.of("Ultra"))
    }

    @Test fun dxvkOptionsMatchEveryMode() {
        assertEquals("", LowSpecPreset.dxvkOptions(LowSpecPreset.Mode.OFF))
        assertEquals(
            "d3d9.samplerLodBias = 0.50; d3d11.samplerLodBias = 0.50; dxvk.numCompilerThreads = 2; " +
                "d3d9.maxFrameLatency = 1; dxgi.maxFrameLatency = 1",
            LowSpecPreset.dxvkOptions(LowSpecPreset.Mode.BALANCED),
        )
        assertEquals(
            "d3d9.samplerLodBias = 1.00; d3d11.samplerLodBias = 1.00; dxvk.numCompilerThreads = 1; " +
                "dxvk.enableAsync = true; dxgi.maxDeviceMemory = 2048; dxgi.maxSharedMemory = 1024; " +
                "d3d9.maxAvailableMemory = 2048; dxvk.maxChunkSize = 64; " +
                "d3d9.maxFrameLatency = 1; dxgi.maxFrameLatency = 1; dxvk.gplAsyncCache = true",
            LowSpecPreset.dxvkOptions(LowSpecPreset.Mode.LOW),
        )
        assertEquals(
            "d3d9.samplerLodBias = 1.50; d3d11.samplerLodBias = 1.50; dxvk.numCompilerThreads = 1; " +
                "dxvk.enableAsync = true; dxgi.maxDeviceMemory = 1536; dxgi.maxSharedMemory = 768; " +
                "d3d9.maxAvailableMemory = 1536; dxvk.maxChunkSize = 32; " +
                "d3d9.samplerAnisotropy = 0; d3d11.samplerAnisotropy = 0; " +
                "d3d9.maxFrameLatency = 1; dxgi.maxFrameLatency = 1; dxvk.gplAsyncCache = true",
            LowSpecPreset.dxvkOptions(LowSpecPreset.Mode.ULTRA),
        )
    }

    @Test fun mergeDxvkLeavesBaseUnchangedForOffAndAppendsOverridesLast() {
        val base = "d3d9.samplerLodBias = -0.50; d3d11.samplerLodBias = -0.50"
        assertEquals(base, LowSpecPreset.mergeDxvk(base, LowSpecPreset.Mode.OFF))
        assertEquals("", LowSpecPreset.mergeDxvk("", LowSpecPreset.Mode.OFF))
        assertEquals(
            base + "; " + LowSpecPreset.dxvkOptions(LowSpecPreset.Mode.BALANCED),
            LowSpecPreset.mergeDxvk(base, LowSpecPreset.Mode.BALANCED),
        )
        assertEquals(
            LowSpecPreset.dxvkOptions(LowSpecPreset.Mode.LOW),
            LowSpecPreset.mergeDxvk("", LowSpecPreset.Mode.LOW),
        )
        assertEquals(
            base + "; " + LowSpecPreset.dxvkOptions(LowSpecPreset.Mode.ULTRA),
            LowSpecPreset.mergeDxvk(base, LowSpecPreset.Mode.ULTRA),
        )
    }

    @Test fun recommendedResolutionMatchesEveryModeAndIsValid() {
        assertEquals(null, LowSpecPreset.recommendedResolution(LowSpecPreset.Mode.OFF))
        assertEquals(GameResolution.Fixed(1280, 720), LowSpecPreset.recommendedResolution(LowSpecPreset.Mode.BALANCED))
        assertEquals(GameResolution.Fixed(960, 540), LowSpecPreset.recommendedResolution(LowSpecPreset.Mode.LOW))
        assertEquals(GameResolution.Fixed(800, 450), LowSpecPreset.recommendedResolution(LowSpecPreset.Mode.ULTRA))
        for (mode in LowSpecPreset.Mode.values()) {
            val res = LowSpecPreset.recommendedResolution(mode) ?: continue
            assertEquals(true, GameResolution.valid(res.width, res.height))
            assertEquals(0, res.width % 2)
            assertEquals(0, res.height % 2)
        }
    }
}
