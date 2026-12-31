package com.github.libretube.helpers

import android.app.ActivityManager
import android.content.Context
import androidx.core.content.getSystemService
import kotlin.math.min

/**
 * Device-aware memory limits for video buffering and decoded-image caching.
 *
 * Media3's DefaultLoadControl otherwise targets up to ~210 MB of plain Java-heap byte arrays
 * (125 MB for video alone), and Coil sizes its memory cache from the large heap class when
 * android:largeHeap is set. Both can be much lower without hurting normal playback: the player
 * only needs enough buffer for the current and next few seconds, and rewinding past a shorter
 * back buffer just re-downloads a bit of video.
 */
object DeviceMemoryLimits {
    private const val MB = 1024L * 1024L
    private const val DEFAULT_MEMORY_CLASS_MB = 128
    private const val HIGH_MEMORY_CLASS_MB = 192

    private const val MIN_BUFFER_MS = 10_000
    private const val STREAMING_MAX_BUFFER_MS = 50_000
    private const val LOW_RAM_MAX_BUFFER_MS = 30_000

    private const val LOW_RAM_BACK_BUFFER_MS = 20_000
    private const val MID_BACK_BUFFER_MS = 60_000
    private const val HIGH_BACK_BUFFER_MS = 120_000

    private const val LOW_RAM_TARGET_BUFFER_BYTES = 48 * MB
    private const val MID_TARGET_BUFFER_BYTES = 80 * MB
    private const val HIGH_TARGET_BUFFER_BYTES = 128 * MB

    data class PlayerBuffers(
        val backBufferMs: Int,
        val minBufferMs: Int,
        val maxBufferMs: Int,
        val targetBufferBytes: Int
    )

    fun playerBuffers(context: Context, bufferingGoalMs: Int): PlayerBuffers {
        val activityManager = context.getSystemService<ActivityManager>()
        return playerBuffers(
            isLowRamDevice = activityManager?.isLowRamDevice == true,
            memoryClassMb = activityManager?.memoryClass?.takeIf { it > 0 }
                ?: DEFAULT_MEMORY_CLASS_MB,
            bufferingGoalMs = bufferingGoalMs
        )
    }

    /** Pure decision logic, kept separate from Android services so it can be unit tested. */
    fun playerBuffers(
        isLowRamDevice: Boolean,
        memoryClassMb: Int,
        bufferingGoalMs: Int
    ): PlayerBuffers = when {
        isLowRamDevice -> PlayerBuffers(
            backBufferMs = LOW_RAM_BACK_BUFFER_MS,
            minBufferMs = MIN_BUFFER_MS,
            maxBufferMs = minOf(bufferingGoalMs, LOW_RAM_MAX_BUFFER_MS)
                .coerceAtLeast(MIN_BUFFER_MS),
            targetBufferBytes = LOW_RAM_TARGET_BUFFER_BYTES.toInt()
        )

        memoryClassMb < HIGH_MEMORY_CLASS_MB -> PlayerBuffers(
            backBufferMs = MID_BACK_BUFFER_MS,
            minBufferMs = MIN_BUFFER_MS,
            maxBufferMs = minOf(bufferingGoalMs, STREAMING_MAX_BUFFER_MS)
                .coerceAtLeast(MIN_BUFFER_MS),
            targetBufferBytes = MID_TARGET_BUFFER_BYTES.toInt()
        )

        else -> PlayerBuffers(
            backBufferMs = HIGH_BACK_BUFFER_MS,
            minBufferMs = MIN_BUFFER_MS,
            maxBufferMs = minOf(bufferingGoalMs, STREAMING_MAX_BUFFER_MS)
                .coerceAtLeast(MIN_BUFFER_MS),
            targetBufferBytes = HIGH_TARGET_BUFFER_BYTES.toInt()
        )
    }

    /** Maximum size in bytes for Coil's in-memory bitmap cache. */
    fun imageCacheMaxBytes(context: Context): Long {
        val activityManager = context.getSystemService<ActivityManager>()
        return imageCacheMaxBytes(
            isLowRamDevice = activityManager?.isLowRamDevice == true,
            memoryClassMb = activityManager?.memoryClass?.takeIf { it > 0 }
                ?: DEFAULT_MEMORY_CLASS_MB
        )
    }

    /**
     * Uses the regular memory class (not largeMemoryClass) so android:largeHeap doesn't inflate
     * the cache, and caps it so high-end phones don't keep hundreds of MB of thumbnails around.
     */
    fun imageCacheMaxBytes(isLowRamDevice: Boolean, memoryClassMb: Int): Long {
        val percent = if (isLowRamDevice) 0.10 else 0.15
        val hardCapBytes = (if (isLowRamDevice) 32L else 64L) * MB
        return min((memoryClassMb * MB * percent).toLong(), hardCapBytes)
            .coerceAtLeast(8L * MB)
    }
}
