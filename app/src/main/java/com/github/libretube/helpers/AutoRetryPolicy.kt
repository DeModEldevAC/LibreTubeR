package com.github.libretube.helpers

import androidx.media3.common.PlaybackException

/**
 * Decides whether, and after how long, a failed video should be reloaded automatically.
 *
 * Playback errors like "Source error" are often temporary (e.g. a stream URL that has stopped
 * working or a request that timed out), and loading the video info again fixes them. This lets
 * the player do that on its own a few times, instead of waiting for the user to tap "Retry".
 * To make sure that a video which is really broken doesn't reload forever, there is a limited
 * number of attempts, which only start over for another video or after a longer time.
 */
class AutoRetryPolicy(
    private val delaysMs: List<Long> = DEFAULT_DELAYS_MS,
    private val resetAfterMs: Long = RESET_AFTER_MS
) {
    private var videoId: String? = null
    private var attempts = 0
    private var lastRetryAtMs = 0L

    /**
     * Returns how long to wait before the next automatic attempt, or null if it's time to give up
     * and show the error to the user.
     *
     * @param nowMs a monotonic timestamp, e.g. [android.os.SystemClock.elapsedRealtime]
     */
    fun nextDelayMs(videoId: String, nowMs: Long): Long? {
        if (videoId != this.videoId || nowMs - lastRetryAtMs > resetAfterMs) {
            this.videoId = videoId
            attempts = 0
        }

        val delayMs = delaysMs.getOrNull(attempts) ?: return null
        attempts++
        lastRetryAtMs = nowMs
        return delayMs
    }

    companion object {
        /** Waiting times before the 1st, 2nd and 3rd automatic attempt. */
        val DEFAULT_DELAYS_MS = listOf(300L, 1_500L, 4_000L)

        /** After this long without a retry, a video gets its attempts back. */
        const val RESET_AFTER_MS = 60_000L

        /**
         * Whether a playback error is one that reloading the video can plausibly fix: network and
         * loading problems, but not decoder, DRM or other errors which would just happen again.
         */
        fun isRetryable(errorCode: Int): Boolean = when (errorCode) {
            PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED -> false

            PlaybackException.ERROR_CODE_TIMEOUT,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED -> true

            else -> errorCode in PlaybackException.ERROR_CODE_IO_UNSPECIFIED..
                    PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE
        }
    }
}
