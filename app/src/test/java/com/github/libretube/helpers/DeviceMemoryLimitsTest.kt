package com.github.libretube.helpers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceMemoryLimitsTest {
    private val mb = 1024L * 1024L

    @Test
    fun lowRamDevicesGetSmallBuffers() {
        val buffers = DeviceMemoryLimits.playerBuffers(
            isLowRamDevice = true,
            memoryClassMb = 96,
            bufferingGoalMs = 50_000
        )
        assertEquals(20_000, buffers.backBufferMs)
        assertEquals(30_000, buffers.maxBufferMs)
        assertEquals((48 * mb).toInt(), buffers.targetBufferBytes)
        assertEquals(10_000, buffers.minBufferMs)
    }

    @Test
    fun midRangeDevicesGetModerateBuffers() {
        val buffers = DeviceMemoryLimits.playerBuffers(
            isLowRamDevice = false,
            memoryClassMb = 128,
            bufferingGoalMs = 50_000
        )
        assertEquals(60_000, buffers.backBufferMs)
        assertEquals(50_000, buffers.maxBufferMs)
        assertEquals((80 * mb).toInt(), buffers.targetBufferBytes)
    }

    @Test
    fun highMemoryDevicesStillCutBackBufferAndCap() {
        val buffers = DeviceMemoryLimits.playerBuffers(
            isLowRamDevice = false,
            memoryClassMb = 256,
            bufferingGoalMs = 50_000
        )
        assertEquals(120_000, buffers.backBufferMs)
        assertEquals(50_000, buffers.maxBufferMs)
        assertEquals((128 * mb).toInt(), buffers.targetBufferBytes)
    }

    @Test
    fun bufferingGoalIsRespectedAndClamped() {
        assertEquals(
            15_000,
            DeviceMemoryLimits.playerBuffers(true, 96, 15_000).maxBufferMs
        )
        assertEquals(
            10_000,
            DeviceMemoryLimits.playerBuffers(true, 96, 5_000).maxBufferMs
        )
        assertEquals(
            50_000,
            DeviceMemoryLimits.playerBuffers(false, 256, 120_000).maxBufferMs
        )
    }

    @Test
    fun imageCacheUsesNormalMemoryClassAndIsCapped() {
        // 15% of 512 MB would be 76.8 MB, so the 64 MB cap wins (largeHeap must not inflate it)
        assertEquals(64 * mb, DeviceMemoryLimits.imageCacheMaxBytes(false, 512))
        // 15% of 128 MB is 19.2 MB
        assertEquals((19.2 * mb).toLong(), DeviceMemoryLimits.imageCacheMaxBytes(false, 128))
        // Low-RAM: 10% of 96 MB = 9.6 MB, below the 32 MB cap
        assertEquals((9.6 * mb).toLong(), DeviceMemoryLimits.imageCacheMaxBytes(true, 96))
        assertEquals(32 * mb, DeviceMemoryLimits.imageCacheMaxBytes(true, 512))
    }

    @Test
    fun imageCacheHasAReasonableFloor() {
        assertTrue(DeviceMemoryLimits.imageCacheMaxBytes(true, 16) >= 8 * mb)
    }
}
