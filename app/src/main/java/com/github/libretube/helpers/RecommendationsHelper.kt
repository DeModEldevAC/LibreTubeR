package com.github.libretube.helpers

import com.github.libretube.LibreTubeApp
import com.github.libretube.api.JsonHelper
import com.github.libretube.api.MediaServiceRepository
import com.github.libretube.api.obj.StreamItem
import com.github.libretube.db.DatabaseHelper
import com.github.libretube.enums.WatchHistoryStatus
import com.github.libretube.extensions.toID
import com.github.libretube.repo.UserDataRepositoryHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import kotlin.random.Random

/**
 * Builds a personalised "Recommended" list without any Google account or tracking.
 *
 * Idea: the videos YouTube shows next to a video ("related videos") are a good signal for
 * "more like this". We take a handful of the user's recently watched videos as seeds, fetch the
 * related videos of each one, and rank every candidate by how often and how strongly it shows up.
 *
 * Ranking signals:
 *  - a candidate that is related to several seeds scores higher,
 *  - related videos of more recently watched seeds count more,
 *  - channels the user has watched before get a small bonus,
 *  - a little random jitter, so that pulling to refresh surfaces different videos.
 *
 * Everything stays on the device (apart from the normal requests to the selected instance).
 */
object RecommendationsHelper {
    /** How many history entries to read; also the set of videos that is never recommended. */
    private const val HISTORY_SIZE = 50

    /** Seeds are picked from this many of the most recently watched videos. */
    private const val SEED_POOL_SIZE = 15

    /** The newest N videos are always used as seeds, the others are picked at random. */
    private const val ALWAYS_USED_SEEDS = 2
    private const val SEED_COUNT = 6

    /** Used when there is no watch history yet and the subscription feed is used instead. */
    private const val FALLBACK_SEED_COUNT = 4

    private const val MAX_PARALLEL_REQUESTS = 3
    private const val MAX_PER_CHANNEL = 2
    private const val MAX_CANDIDATES_TO_CHECK = 60
    private const val MAX_RESULTS = 20

    private const val SEED_RECENCY_DECAY = 0.1
    private const val CHANNEL_AFFINITY_BONUS = 0.3
    private const val CHANNEL_AFFINITY_CAP = 3
    private const val JITTER = 0.2

    /**
     * The cache lives in the app's cache folder: unlike the settings it is not included in
     * backups, and it is removed when the user clears the app cache.
     */
    private const val CACHE_FILE_NAME = "recommendations.json"

    /** Earlier versions kept the cache in the settings, where it ended up in backups. */
    private const val LEGACY_CACHE_KEY = "recommendations_cache"

    /** The cached recommendations are only refreshed (without the user asking) after this time. */
    const val CACHE_TTL_MILLIS = 3L * 60 * 60 * 1000

    private class Candidate(val item: StreamItem, var score: Double)

    private val cacheFile get() = File(LibreTubeApp.instance.cacheDir, CACHE_FILE_NAME)

    /**
     * The last successfully built recommendations, stored so that they can be shown instantly
     * (and without any network requests) on the next start, or if the instance is unreachable.
     */
    @Serializable
    class CachedRecommendations(val timestampMillis: Long, val items: List<StreamItem>) {
        val isFresh: Boolean
            get() = System.currentTimeMillis() - timestampMillis in 0 until CACHE_TTL_MILLIS
    }

    /**
     * Returns the cached recommendations without the videos that have been watched in the
     * meantime, or null if there's no (valid) cache. Never throws.
     */
    suspend fun getCached(): CachedRecommendations? = withContext(Dispatchers.IO) {
        try {
            val file = cacheFile
            if (!file.exists()) return@withContext null

            val raw = file.readText()
            if (raw.isBlank()) return@withContext null

            val cached = JsonHelper.json.decodeFromString<CachedRecommendations>(raw)
            val unwatched = DatabaseHelper.filterByStreamTypeAndWatchPosition(
                cached.items,
                hideWatched = true,
                showUpcoming = false
            )
            if (unwatched.isEmpty()) return@withContext null
            CachedRecommendations(cached.timestampMillis, unwatched)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // a broken cache must never break the home screen
            null
        }
    }

    private fun saveCache(items: List<StreamItem>) {
        try {
            val cache = CachedRecommendations(System.currentTimeMillis(), items)
            cacheFile.writeText(JsonHelper.json.encodeToString(cache))

            // remove the copy that older versions left in the settings
            if (PreferenceHelper.settings.contains(LEGACY_CACHE_KEY)) {
                PreferenceHelper.settings.edit().remove(LEGACY_CACHE_KEY).apply()
            }
        } catch (e: Exception) {
            // not being able to cache is not a problem
        }
    }

    /**
     * @param feedFallback latest videos of the user's subscriptions, only used as seeds if the
     * watch history is empty (e.g. on a fresh install or if the history is disabled).
     */
    suspend fun getRecommendations(
        feedFallback: suspend () -> List<StreamItem> = { emptyList() }
    ): List<StreamItem> = withContext(Dispatchers.IO) {
        val history = loadHistory()
        val watchedIds = history.mapNotNull { it.url?.toID() }.toSet()

        val seeds = if (history.isNotEmpty()) {
            pickSeeds(history)
        } else {
            val feed = runCatching { feedFallback() }.getOrDefault(emptyList())
            feed.filter { !it.isShort && !it.isLive }
                .take(FALLBACK_SEED_COUNT)
                .map { it to 1.0 }
        }
        if (seeds.isEmpty()) return@withContext emptyList()

        val candidates = collectCandidates(seeds, excludeIds = watchedIds)
        if (candidates.isEmpty()) return@withContext emptyList()

        val channelCounts = history.mapNotNull { it.uploaderUrl }.groupingBy { it }.eachCount()
        val ranked = candidates.values
            .onEach { candidate ->
                val timesWatched = candidate.item.uploaderUrl?.let { channelCounts[it] } ?: 0
                val affinity = minOf(timesWatched, CHANNEL_AFFINITY_CAP) * CHANNEL_AFFINITY_BONUS
                candidate.score += affinity + Random.nextDouble() * JITTER
            }
            .sortedByDescending { it.score }
            .take(MAX_CANDIDATES_TO_CHECK)
            .map { it.item }

        // respects the user's content filters (shorts, livestreams, ...) and hides videos which
        // the user has already finished
        val filtered = DatabaseHelper.filterByStreamTypeAndWatchPosition(
            ranked,
            hideWatched = true,
            showUpcoming = false
        )

        limitPerChannel(filtered).take(MAX_RESULTS).also { result ->
            if (result.isNotEmpty()) saveCache(result)
        }
    }

    private suspend fun loadHistory(): List<StreamItem> {
        val (entries, _) = runCatching {
            UserDataRepositoryHelper.userDataRepository.getWatchHistory(
                HISTORY_SIZE,
                null,
                WatchHistoryStatus.ALL
            )
        }.getOrElse { Pair(emptyList(), null) }

        // newest first
        return entries.map { it.video }
    }

    /**
     * Returns pairs of (seed video, weight), where the weight is lower for older seeds.
     */
    private fun pickSeeds(history: List<StreamItem>): List<Pair<StreamItem, Double>> {
        // related videos of a short are just more shorts, so those make poor seeds
        val pool = history.withIndex()
            .filter { (_, video) -> !video.isShort && !video.url.isNullOrBlank() }
            .take(SEED_POOL_SIZE)

        val chosen = pool.take(ALWAYS_USED_SEEDS) +
                pool.drop(ALWAYS_USED_SEEDS).shuffled().take(SEED_COUNT - ALWAYS_USED_SEEDS)

        return chosen.map { (index, video) ->
            video to 1.0 / (1.0 + index * SEED_RECENCY_DECAY)
        }
    }

    private suspend fun collectCandidates(
        seeds: List<Pair<StreamItem, Double>>,
        excludeIds: Set<String>
    ): Map<String, Candidate> {
        val seedIds = seeds.mapNotNull { it.first.url?.toID() }.toSet()
        val limiter = Semaphore(MAX_PARALLEL_REQUESTS)

        val relatedPerSeed = coroutineScope {
            seeds.map { (seed, weight) ->
                async {
                    val related = limiter.withPermit { fetchRelated(seed) }
                    related to weight
                }
            }.awaitAll()
        }

        val candidates = linkedMapOf<String, Candidate>()
        for ((related, weight) in relatedPerSeed) {
            for (item in related) {
                val id = item.url?.toID()?.takeIf { it.isNotBlank() } ?: continue
                if (id in excludeIds || id in seedIds) continue
                if (item.type != null && item.type != StreamItem.TYPE_STREAM) continue
                if (item.title.isNullOrBlank()) continue

                val candidate = candidates.getOrPut(id) { Candidate(item, 0.0) }
                candidate.score += weight
            }
        }
        return candidates
    }

    private suspend fun fetchRelated(seed: StreamItem): List<StreamItem> {
        val videoId = seed.url?.toID() ?: return emptyList()
        return try {
            MediaServiceRepository.instance.getStreams(videoId).relatedStreams
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // a single seed failing shouldn't take down all the recommendations
            emptyList()
        }
    }

    /**
     * Avoids a single channel taking over the whole list.
     */
    private fun limitPerChannel(videos: List<StreamItem>): List<StreamItem> {
        val perChannel = mutableMapOf<String, Int>()
        return videos.filter { video ->
            val channel = video.uploaderUrl ?: return@filter true
            val count = perChannel.getOrDefault(channel, 0)
            perChannel[channel] = count + 1
            count < MAX_PER_CHANNEL
        }
    }
}
