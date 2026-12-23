package com.droiddeck.launcher.core

object LowSpecPreset {
    enum class Mode(val id: String) {
        OFF("off"),
        BALANCED("balanced"),
        LOW("low"),
        ULTRA("ultra"),
    }

    fun of(raw: String?): Mode = when (raw?.trim()?.lowercase()) {
        Mode.BALANCED.id -> Mode.BALANCED
        Mode.LOW.id -> Mode.LOW
        Mode.ULTRA.id -> Mode.ULTRA
        else -> Mode.OFF
    }

    fun dxvkOptions(mode: Mode): String = when (mode) {
        Mode.OFF -> ""
        Mode.BALANCED ->
            "d3d9.samplerLodBias = 0.50; d3d11.samplerLodBias = 0.50; dxvk.numCompilerThreads = 2; " +
                "d3d9.maxFrameLatency = 1; dxgi.maxFrameLatency = 1"
        Mode.LOW ->
            "d3d9.samplerLodBias = 1.00; d3d11.samplerLodBias = 1.00; dxvk.numCompilerThreads = 1; " +
                "dxvk.enableAsync = true; dxgi.maxDeviceMemory = 2048; dxgi.maxSharedMemory = 1024; " +
                "d3d9.maxAvailableMemory = 2048; dxvk.maxChunkSize = 64; " +
                "d3d9.maxFrameLatency = 1; dxgi.maxFrameLatency = 1; dxvk.gplAsyncCache = true"
        Mode.ULTRA ->
            "d3d9.samplerLodBias = 1.50; d3d11.samplerLodBias = 1.50; dxvk.numCompilerThreads = 1; " +
                "dxvk.enableAsync = true; dxgi.maxDeviceMemory = 1536; dxgi.maxSharedMemory = 768; " +
                "d3d9.maxAvailableMemory = 1536; dxvk.maxChunkSize = 32; " +
                "d3d9.samplerAnisotropy = 0; d3d11.samplerAnisotropy = 0; " +
                "d3d9.maxFrameLatency = 1; dxgi.maxFrameLatency = 1; dxvk.gplAsyncCache = true"
    }

    fun recommendedResolution(mode: Mode): GameResolution.Fixed? = when (mode) {
        Mode.OFF -> null
        Mode.BALANCED -> GameResolution.Fixed(1280, 720)
        Mode.LOW -> GameResolution.Fixed(960, 540)
        Mode.ULTRA -> GameResolution.Fixed(800, 450)
    }

    fun mergeDxvk(base: String, preset: Mode): String {
        if (preset == Mode.OFF) return base
        val options = dxvkOptions(preset)
        return listOf(base, options).filter { it.isNotEmpty() }.joinToString("; ")
    }
}
