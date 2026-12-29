package com.github.libretube.helpers

/**
 * Decides how long to wait before checking again whether playback has reached a SponsorBlock
 * segment. Checking every 100ms all the time keeps the device busy for nothing: a segment can only
 * be reached when the playback position gets there, so it's enough to look more closely only when
 * the next segment is about to start.
 */
object SegmentPolling {
    private const val CLOSE_DELAY_MS = 100L
    private const val INSIDE_SEGMENT_DELAY_MS = 100L
    private const val IDLE_DELAY_MS = 300L
    private const val NO_SEGMENTS_DELAY_MS = 500L

    /** Wake up this long before the next segment starts, so it can be skipped right at its start. */
    private const val LEAD_TIME_MS = 50L

    /**
     * @param segmentBoundsMs the (start, end) of all segments in milliseconds
     * @param positionMs the current playback position
     * @param speed the playback speed, because at 2x a segment is reached in half the time
     * @return the time to wait in milliseconds before the next check
     */
    fun nextDelayMs(segmentBoundsMs: List<Pair<Long, Long>>, positionMs: Long, speed: Float): Long {
        if (segmentBoundsMs.isEmpty()) return NO_SEGMENTS_DELAY_MS

        var untilNextStartMs = Long.MAX_VALUE
        for ((start, end) in segmentBoundsMs) {
            if (positionMs in start until end) return INSIDE_SEGMENT_DELAY_MS
            if (start > positionMs) untilNextStartMs = minOf(untilNextStartMs, start - positionMs)
        }
        if (untilNextStartMs == Long.MAX_VALUE) return IDLE_DELAY_MS

        val untilNextStartRealTimeMs = (untilNextStartMs / speed.coerceAtLeast(0.25f)).toLong()
        return (untilNextStartRealTimeMs - LEAD_TIME_MS).coerceIn(CLOSE_DELAY_MS, IDLE_DELAY_MS)
    }
}
