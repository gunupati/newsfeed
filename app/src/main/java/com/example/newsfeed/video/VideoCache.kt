package com.example.newsfeed.video

import android.content.Context
import android.net.Uri
import android.os.Process
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheKeyFactory
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Process-wide Media3 SimpleCache and background lookahead preloader.
 *
 * Media3 requires at most one SimpleCache instance per cache directory per process.
 * Preloading the opening segment (~1.5 MB) of upcoming video posts into SimpleCache
 * eliminates network startup latency when scrolling into new or previously visited videos.
 */
@OptIn(UnstableApi::class)
object VideoCache {

    private const val CACHE_DIR_NAME = "feed_video_cache"
    private const val MAX_CACHE_BYTES = 100L * 1024L * 1024L // 100 MB LRU disk cache
    private const val CONNECT_TIMEOUT_MS = 8_000
    private const val READ_TIMEOUT_MS = 10_000
    private const val PRELOAD_THREADS = 2
    internal const val DEFAULT_PRELOAD_BYTES = 1_500_000L // ~1.5 MB opening segment

    @Volatile
    private var simpleCache: SimpleCache? = null

    @Volatile
    private var cacheDataSourceFactory: CacheDataSource.Factory? = null

    private val preloadDispatcher: CoroutineDispatcher by lazy {
        val counter = AtomicInteger(1)
        val executor = Executors.newFixedThreadPool(PRELOAD_THREADS) { runnable ->
            Thread({
                try {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                } catch (_: Throwable) {
                    // Ignore outside Android runtime
                }
                runnable.run()
            }, "FeedVideoPreload-${counter.getAndIncrement()}").apply {
                isDaemon = true
            }
        }
        executor.asCoroutineDispatcher()
    }

    private val preloadScope: CoroutineScope by lazy {
        CoroutineScope(SupervisorJob() + preloadDispatcher)
    }

    private val inFlightPreloads = ConcurrentHashMap<String, Job>()

    fun getCache(context: Context): SimpleCache {
        return simpleCache ?: synchronized(this) {
            simpleCache ?: run {
                val appContext = context.applicationContext
                val cacheDir = File(appContext.cacheDir, CACHE_DIR_NAME)
                if (!cacheDir.exists()) {
                    cacheDir.mkdirs()
                }
                val evictor = LeastRecentlyUsedCacheEvictor(MAX_CACHE_BYTES)
                val dbProvider = StandaloneDatabaseProvider(appContext)
                SimpleCache(cacheDir, evictor, dbProvider).also {
                    simpleCache = it
                }
            }
        }
    }

    fun getCacheDataSourceFactory(context: Context): CacheDataSource.Factory {
        return cacheDataSourceFactory ?: synchronized(this) {
            cacheDataSourceFactory ?: run {
                val cache = getCache(context)
                val httpFactory = DefaultHttpDataSource.Factory()
                    .setConnectTimeoutMs(CONNECT_TIMEOUT_MS)
                    .setReadTimeoutMs(READ_TIMEOUT_MS)
                    .setAllowCrossProtocolRedirects(true)

                CacheDataSource.Factory()
                    .setCache(cache)
                    .setUpstreamDataSourceFactory(httpFactory)
                    .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
                    .also { cacheDataSourceFactory = it }
            }
        }
    }

    /**
     * Proactively caches the opening [maxBytes] of [url] in SimpleCache on a low-priority thread.
     * Returns immediately if the opening range is already cached or currently preloading.
     */
    fun preload(context: Context, url: String, maxBytes: Long = DEFAULT_PRELOAD_BYTES): Job? {
        if (url.isBlank() || maxBytes <= 0L) return null
        val appContext = context.applicationContext
        val existing = inFlightPreloads[url]
        if (existing?.isActive == true) return existing

        val newJob = preloadScope.launch(start = CoroutineStart.LAZY) {
            try {
                val cache = getCache(appContext)
                val dataSpec = DataSpec.Builder()
                    .setUri(Uri.parse(url))
                    .setPosition(0L)
                    .setLength(maxBytes)
                    .build()

                val cacheKey = CacheKeyFactory.DEFAULT.buildCacheKey(dataSpec)
                if (cache.getCachedBytes(cacheKey, 0L, maxBytes) >= maxBytes) {
                    return@launch
                }
                if (!isActive) return@launch

                val dataSource = getCacheDataSourceFactory(appContext).createDataSourceForDownloading()
                val writer = CacheWriter(dataSource, dataSpec, null, null)
                val completionHandle = coroutineContext.job.invokeOnCompletion { cause ->
                    if (cause is CancellationException) {
                        writer.cancel()
                    }
                }
                try {
                    writer.cache()
                } finally {
                    completionHandle.dispose()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Best-effort preload; playback falls back to live streaming if preload fails
            } finally {
                inFlightPreloads.remove(url)
            }
        }

        val activeJob = inFlightPreloads.putIfAbsent(url, newJob) ?: newJob
        if (activeJob === newJob) {
            newJob.start()
        } else {
            newJob.cancel()
        }
        return activeJob
    }

    fun preloadUrls(context: Context, urls: List<String>, maxBytes: Long = DEFAULT_PRELOAD_BYTES) {
        if (urls.isEmpty()) return
        val appContext = context.applicationContext
        for (url in urls) {
            preload(appContext, url, maxBytes)
        }
    }

    fun warmUp(context: Context) {
        if (simpleCache != null && cacheDataSourceFactory != null) return
        val appContext = context.applicationContext
        preloadScope.launch {
            try {
                getCacheDataSourceFactory(appContext)
            } catch (_: Exception) {
                // Will retry lazily if needed
            }
        }
    }

    fun cancelPreload(url: String) {
        inFlightPreloads.remove(url)?.cancel()
    }

    fun cancelAllPreloads() {
        for ((_, job) in inFlightPreloads) {
            job.cancel()
        }
        inFlightPreloads.clear()
    }
}
