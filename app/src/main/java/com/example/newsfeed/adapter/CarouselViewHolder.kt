package com.example.newsfeed.adapter

import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.newsfeed.R
import com.example.newsfeed.image.ImageLoader
import com.example.newsfeed.model.FeedItem
import com.example.newsfeed.util.FeedFormatters
import kotlinx.coroutines.Job
import kotlin.math.abs

data class CarouselScrollPosition(
    val position: Int,
    val offset: Int
)

class CarouselViewHolder(
    itemView: View,
    private val imageLoader: ImageLoader = ImageLoader.getInstance(),
    carouselRecycledViewPool: RecyclerView.RecycledViewPool? = null,
    private val scrollStates: MutableMap<String, CarouselScrollPosition>? = null,
    onItemClick: ((FeedItem) -> Unit)? = null
) : RecyclerView.ViewHolder(itemView) {

    val titleView: TextView = itemView.findViewById(R.id.tv_carousel_title)
    val recyclerView: RecyclerView = itemView.findViewById(R.id.rv_carousel)
    val authorView: TextView = itemView.findViewById(R.id.tv_author)
    val timestampView: TextView = itemView.findViewById(R.id.tv_timestamp)
    val avatarView: ImageView = itemView.findViewById(R.id.iv_avatar)

    val layoutManager: LinearLayoutManager = LinearLayoutManager(
        itemView.context,
        LinearLayoutManager.HORIZONTAL,
        false
    ).apply {
        initialPrefetchItemCount = INITIAL_PREFETCH_ITEM_COUNT
        recycleChildrenOnDetach = carouselRecycledViewPool != null
    }

    val innerAdapter: CarouselAdapter = CarouselAdapter(
        imageLoader = imageLoader,
        onItemClick = onItemClick
    )

    private var boundCarouselId: String? = null
    private var lastPosition: Int = 0
    private var lastOffset: Int = 0
    private var lastPrefetchedAnchor: Int = RecyclerView.NO_POSITION
    private var prefetchJob: Job? = null

    init {
        recyclerView.layoutManager = layoutManager
        recyclerView.adapter = innerAdapter
        recyclerView.setHasFixedSize(true)
        recyclerView.setItemViewCacheSize(INNER_VIEW_CACHE_SIZE)
        recyclerView.isNestedScrollingEnabled = false
        recyclerView.itemAnimator = null
        if (carouselRecycledViewPool != null) {
            recyclerView.setRecycledViewPool(carouselRecycledViewPool)
        }

        // Prevent the vertical feed RecyclerView / SwipeRefreshLayout from stealing horizontal swipes
        val touchSlop = ViewConfiguration.get(itemView.context).scaledTouchSlop
        recyclerView.addOnItemTouchListener(object : RecyclerView.OnItemTouchListener {
            private var downX = 0f
            private var downY = 0f
            private var horizontalLock = false

            override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = e.x
                        downY = e.y
                        horizontalLock = false
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (!horizontalLock) {
                            val dx = abs(e.x - downX)
                            val dy = abs(e.y - downY)
                            if (dx > touchSlop || dy > touchSlop) {
                                if (dx > dy) {
                                    horizontalLock = true
                                    rv.parent?.requestDisallowInterceptTouchEvent(true)
                                } else {
                                    rv.parent?.requestDisallowInterceptTouchEvent(false)
                                }
                            }
                        }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        horizontalLock = false
                        rv.parent?.requestDisallowInterceptTouchEvent(false)
                    }
                }
                return false
            }

            override fun onTouchEvent(rv: RecyclerView, e: MotionEvent) = Unit
            override fun onRequestDisallowInterceptTouchEvent(disallowIntercept: Boolean) = Unit
        })

        recyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                if (dx == 0) return
                captureCurrentScrollPosition()
                if (lastPosition != lastPrefetchedAnchor) {
                    prefetchAround(lastPosition, forward = dx > 0)
                }
            }

            override fun onScrollStateChanged(rv: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                    saveScrollState()
                }
            }
        })
    }

    fun bind(item: FeedItem.Carousel) {
        val previousId = boundCarouselId
        if (previousId != null && previousId != item.id) {
            saveScrollState()
        }

        boundCarouselId = item.id
        titleView.text = item.title
        authorView.text = item.author
        timestampView.text = FeedFormatters.formatTimestamp(item.timestamp)

        val switchedCarousel = innerAdapter.bindCarousel(item.id, item.items)
        if (switchedCarousel || previousId == null) {
            restoreScrollState(item.id)
            lastPrefetchedAnchor = RecyclerView.NO_POSITION
            prefetchAround(lastPosition, forward = true)
        }
    }

    fun bindItems(items: List<FeedItem>) {
        innerAdapter.updateItems(items)
    }

    fun saveScrollState() {
        val id = boundCarouselId ?: return
        captureCurrentScrollPosition()
        scrollStates?.put(id, CarouselScrollPosition(lastPosition, lastOffset))
    }

    private fun captureCurrentScrollPosition() {
        if (layoutManager.childCount == 0) return
        val pos = layoutManager.findFirstVisibleItemPosition()
        if (pos != RecyclerView.NO_POSITION) {
            val firstChild = layoutManager.findViewByPosition(pos)
            lastPosition = pos
            lastOffset = (firstChild?.left ?: 0) - recyclerView.paddingStart
        }
    }

    private fun restoreScrollState(carouselId: String) {
        val saved = scrollStates?.get(carouselId)
        if (saved != null) {
            lastPosition = saved.position
            lastOffset = saved.offset
            layoutManager.scrollToPositionWithOffset(saved.position, saved.offset)
        } else {
            lastPosition = 0
            lastOffset = 0
            layoutManager.scrollToPositionWithOffset(0, 0)
        }
    }

    private fun prefetchAround(anchorPosition: Int, forward: Boolean) {
        val count = innerAdapter.itemCount
        if (count == 0) return
        lastPrefetchedAnchor = anchorPosition

        val urls = ArrayList<String>(IMAGE_PREFETCH_AHEAD + 1)
        if (forward) {
            val end = (anchorPosition + IMAGE_PREFETCH_AHEAD).coerceAtMost(count - 1)
            for (pos in (anchorPosition + 1)..end) {
                innerAdapter.getImageUrlAt(pos)?.let { urls.add(it) }
            }
        } else {
            val start = (anchorPosition - IMAGE_PREFETCH_AHEAD).coerceAtLeast(0)
            for (pos in (anchorPosition - 1) downTo start) {
                innerAdapter.getImageUrlAt(pos)?.let { urls.add(it) }
            }
        }
        if (urls.isEmpty()) return

        val uncachedUrls = urls.filter { !imageLoader.isCachedInMemory(it) }
        if (uncachedUrls.isEmpty()) return

        val dm = recyclerView.resources.displayMetrics
        val targetWidth = if (recyclerView.width > 0) recyclerView.width else dm.widthPixels
        val targetHeight = (200 * dm.density).toInt().coerceAtLeast(1)

        prefetchJob?.cancel()
        prefetchJob = imageLoader.prefetch(uncachedUrls, targetWidth, targetHeight)
    }

    fun onAttached() {
        val id = boundCarouselId ?: return
        if (layoutManager.childCount == 0) {
            restoreScrollState(id)
        }
        prefetchAround(lastPosition, forward = true)
    }

    fun onDetached() {
        prefetchJob?.cancel()
        prefetchJob = null
        saveScrollState()
    }

    fun recycle() {
        prefetchJob?.cancel()
        prefetchJob = null
        saveScrollState()
        boundCarouselId = null
        lastPosition = 0
        lastOffset = 0
        lastPrefetchedAnchor = RecyclerView.NO_POSITION
    }

    companion object {
        private const val INITIAL_PREFETCH_ITEM_COUNT = 4
        private const val INNER_VIEW_CACHE_SIZE = 6
        private const val IMAGE_PREFETCH_AHEAD = 3
    }
}
