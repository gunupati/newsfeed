package com.example.newsfeed

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.example.newsfeed.adapter.FeedAdapter
import com.example.newsfeed.data.FeedRepository
import com.example.newsfeed.image.ImageLoader
import com.example.newsfeed.model.FeedItem
import com.example.newsfeed.model.PreviewState
import com.example.newsfeed.video.VideoCache
import com.example.newsfeed.video.VideoPlaybackManager
import kotlinx.coroutines.Job

class MainActivity : AppCompatActivity() {

    private lateinit var recyclerView: RecyclerView
    private lateinit var adapter: FeedAdapter
    private lateinit var videoPlaybackManager: VideoPlaybackManager
    private val repository = FeedRepository()
    private val handler = Handler(Looper.getMainLooper())
    private var feedPrefetchJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val imageLoader = ImageLoader.getInstance().apply {
            init(applicationContext)
        }
        VideoCache.warmUp(applicationContext)

        // Dedicated pool for outer vertical feed items (exact outer feed width)
        val feedPool = RecyclerView.RecycledViewPool().apply {
            setMaxRecycledViews(FeedAdapter.TYPE_TEXT, 10)
            setMaxRecycledViews(FeedAdapter.TYPE_IMAGE, 12)
            setMaxRecycledViews(FeedAdapter.TYPE_VIDEO, 8)
            setMaxRecycledViews(FeedAdapter.TYPE_LINK, 8)
            setMaxRecycledViews(FeedAdapter.TYPE_CAROUSEL, 5)
        }

        // Dedicated shared pool across all horizontal carousels (exact carousel item width)
        val carouselPool = FeedAdapter.createDefaultCarouselPool()

        videoPlaybackManager = VideoPlaybackManager(applicationContext)

        recyclerView = findViewById(R.id.rv_feed)
        adapter = FeedAdapter(
            imageLoader = imageLoader,
            carouselRecycledViewPool = carouselPool,
            videoPlaybackManager = videoPlaybackManager
        )

        val layoutManager = LinearLayoutManager(this)
        recyclerView.layoutManager = layoutManager
        recyclerView.adapter = adapter
        recyclerView.setRecycledViewPool(feedPool)
        recyclerView.setHasFixedSize(true)
        recyclerView.setItemViewCacheSize(FEED_VIEW_CACHE_SIZE)
        (recyclerView.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
        videoPlaybackManager.attachToRecyclerView(recyclerView)

        // Scroll-ahead image prefetcher for upcoming vertical feed items and carousels
        recyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            private var lastAnchor = RecyclerView.NO_POSITION

            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                if (dy == 0) return
                val anchor = if (dy > 0) {
                    layoutManager.findLastVisibleItemPosition()
                } else {
                    layoutManager.findFirstVisibleItemPosition()
                }
                if (anchor == RecyclerView.NO_POSITION || anchor == lastAnchor) return
                lastAnchor = anchor

                val urls = ArrayList<String>(FEED_IMAGE_PREFETCH_COUNT * 2)
                val videoUrls = LinkedHashSet<String>(FEED_VIDEO_PREFETCH_COUNT)
                if (dy > 0) {
                    val end = (anchor + FEED_IMAGE_PREFETCH_COUNT).coerceAtMost(adapter.itemCount - 1)
                    for (pos in (anchor + 1)..end) {
                        urls.addAll(adapter.getPrefetchUrlsAt(pos))
                    }
                    val videoEnd = (anchor + FEED_VIDEO_LOOKAHEAD_ITEMS).coerceAtMost(adapter.itemCount - 1)
                    for (pos in (anchor + 1)..videoEnd) {
                        adapter.getPrefetchVideoUrlAt(pos)?.let { videoUrls.add(it) }
                        if (videoUrls.size >= FEED_VIDEO_PREFETCH_COUNT) break
                    }
                } else {
                    val start = (anchor - FEED_IMAGE_PREFETCH_COUNT).coerceAtLeast(0)
                    for (pos in (anchor - 1) downTo start) {
                        urls.addAll(adapter.getPrefetchUrlsAt(pos))
                    }
                    val videoStart = (anchor - FEED_VIDEO_LOOKAHEAD_ITEMS).coerceAtLeast(0)
                    for (pos in (anchor - 1) downTo videoStart) {
                        adapter.getPrefetchVideoUrlAt(pos)?.let { videoUrls.add(it) }
                        if (videoUrls.size >= FEED_VIDEO_PREFETCH_COUNT) break
                    }
                }
                val uncachedUrls = urls.filter { !imageLoader.isCachedInMemory(it) }
                if (uncachedUrls.isNotEmpty()) {
                    val dm = resources.displayMetrics
                    val targetHeight = (200 * dm.density).toInt().coerceAtLeast(1)
                    feedPrefetchJob?.cancel()
                    feedPrefetchJob = imageLoader.prefetch(uncachedUrls, dm.widthPixels, targetHeight)
                }
                if (videoUrls.isNotEmpty()) {
                    VideoCache.preloadUrls(applicationContext, videoUrls.toList())
                }
            }
        })

        val feed = repository.generateFeed(50)
        adapter.submitList(feed) {
            recyclerView.post {
                videoPlaybackManager.playMostVisibleVideo()
                // Warm the opening segments of the first two upcoming videos in SimpleCache
                val initialVideoUrls = feed.asSequence()
                    .filterIsInstance<FeedItem.VideoPost>()
                    .map { it.videoUrl }
                    .distinct()
                    .take(FEED_VIDEO_PREFETCH_COUNT)
                    .toList()
                VideoCache.preloadUrls(applicationContext, initialVideoUrls)
            }
        }

        // Simulate periodic like updates — DiffUtil + payload updates only the changed like counter
        handler.post(object : Runnable {
            override fun run() {
                if (isDestroyed || isFinishing) return
                val currentItems = repository.getCurrentItems()
                if (currentItems.isNotEmpty()) {
                    val randomItem = currentItems.random()
                    val newList = repository.updateLikeCount(
                        randomItem.id,
                        randomItem.likeCount + 1
                    )
                    adapter.submitList(newList)
                }
                handler.postDelayed(this, LIKE_UPDATE_INTERVAL_MS)
            }
        })

        // Simulate link previews loading after delays — DiffUtil + payload updates preview in place
        handler.postDelayed({
            if (!isDestroyed && !isFinishing) {
                val currentItems = repository.getCurrentItems()
                currentItems.filterIsInstance<FeedItem.LinkPost>()
                    .filter { it.previewState == PreviewState.LOADING }
                    .forEach { link ->
                        val delay = (3000..5000).random().toLong()
                        handler.postDelayed({
                            if (!isDestroyed && !isFinishing) {
                                val shouldFail = (0..4).random() == 0 // 20% chance of failure
                                if (shouldFail) {
                                    val newList = repository.failLinkPreview(link.id)
                                    adapter.submitList(newList)
                                } else {
                                    val newList = repository.updateLinkPreview(
                                        link.id,
                                        "Preview: ${link.url.substringAfterLast("/")}",
                                        "An interesting article about topic ${link.id.substringAfterLast("_")}. Click to read more about the latest developments.",
                                        "https://picsum.photos/300/200?random=${link.id.hashCode()}"
                                    )
                                    adapter.submitList(newList)
                                }
                            }
                        }, delay)
                    }
            }
        }, 1000)

        // Swipe to refresh
        val swipeRefresh = findViewById<SwipeRefreshLayout>(R.id.swipe_refresh)
        swipeRefresh.setOnRefreshListener {
            val newList = repository.refreshFeed()
            adapter.submitList(newList) {
                recyclerView.scrollToPosition(0)
                recyclerView.post { videoPlaybackManager.playMostVisibleVideo() }
            }
            swipeRefresh.isRefreshing = false
        }
    }

    override fun onResume() {
        super.onResume()
        videoPlaybackManager.onResume()
    }

    override fun onPause() {
        videoPlaybackManager.onPause()
        super.onPause()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        ImageLoader.getInstance().trimMemory(level)
    }

    override fun onDestroy() {
        feedPrefetchJob?.cancel()
        feedPrefetchJob = null
        handler.removeCallbacksAndMessages(null)
        videoPlaybackManager.release()
        super.onDestroy()
    }

    companion object {
        private const val FEED_VIEW_CACHE_SIZE = 10
        private const val FEED_IMAGE_PREFETCH_COUNT = 3
        private const val FEED_VIDEO_PREFETCH_COUNT = 2
        private const val FEED_VIDEO_LOOKAHEAD_ITEMS = 6
        private const val LIKE_UPDATE_INTERVAL_MS = 20_000L
    }
}
