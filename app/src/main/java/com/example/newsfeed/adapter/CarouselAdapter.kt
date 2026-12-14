package com.example.newsfeed.adapter

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.example.newsfeed.R
import com.example.newsfeed.image.ImageLoader
import com.example.newsfeed.model.FeedItem
import com.example.newsfeed.util.FeedFormatters

/**
 * Lightweight adapter dedicated to horizontal carousel items.
 *
 * Compared to nesting a full AsyncListDiffer FeedAdapter inside every carousel:
 * - Switching a recycled CarouselViewHolder to a different carousel swaps items synchronously
 *   so GapWorker prefetches the new carousel's actual items and scroll state restores on frame 1.
 * - Updating items within the same carousel dispatches granular payload notifications without
 *   resetting scroll position or reloading images.
 */
class CarouselAdapter(
    private val imageLoader: ImageLoader = ImageLoader.getInstance(),
    private val onItemClick: ((FeedItem) -> Unit)? = null
) : RecyclerView.Adapter<ImageViewHolder>() {

    private var boundCarouselId: String? = null
    private var items: List<FeedItem.ImagePost> = emptyList()

    init {
        setHasStableIds(true)
    }

    fun bindCarousel(carouselId: String, newItems: List<FeedItem>): Boolean {
        val imageItems = newItems.filterIsInstance<FeedItem.ImagePost>()
        val isSameCarousel = boundCarouselId == carouselId

        if (isSameCarousel) {
            if (items == imageItems) return false
            updateSameCarouselItems(imageItems)
            return false
        }

        boundCarouselId = carouselId
        items = imageItems
        notifyDataSetChanged()
        return true
    }

    fun updateItems(newItems: List<FeedItem>) {
        val imageItems = newItems.filterIsInstance<FeedItem.ImagePost>()
        if (items == imageItems) return
        updateSameCarouselItems(imageItems)
    }

    fun getImageUrlAt(position: Int): String? {
        return items.getOrNull(position)?.imageUrl
    }

    fun currentItems(): List<FeedItem.ImagePost> = items

    override fun getItemCount(): Int = items.size

    override fun getItemViewType(position: Int): Int = FeedAdapter.TYPE_IMAGE

    override fun getItemId(position: Int): Long {
        return FeedFormatters.stableIdFor(items[position].id)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ImageViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_image, parent, false)
        return ImageViewHolder(
            itemView = view,
            imageLoader = imageLoader,
            onItemClick = onItemClick
        )
    }

    override fun onBindViewHolder(holder: ImageViewHolder, position: Int) {
        holder.bind(items[position])
    }

    override fun onBindViewHolder(
        holder: ImageViewHolder,
        position: Int,
        payloads: MutableList<Any>
    ) {
        if (payloads.isEmpty()) {
            onBindViewHolder(holder, position)
            return
        }
        var mask = 0
        for (i in 0 until payloads.size) {
            val payload = payloads[i]
            if (payload is Int) {
                mask = mask or payload
            } else {
                onBindViewHolder(holder, position)
                return
            }
        }
        if (mask == FeedAdapter.PAYLOAD_LIKES) {
            holder.bindLikes(items[position].likeCount)
        } else {
            onBindViewHolder(holder, position)
        }
    }

    override fun onViewRecycled(holder: ImageViewHolder) {
        super.onViewRecycled(holder)
        holder.recycle()
    }

    private fun updateSameCarouselItems(newItems: List<FeedItem.ImagePost>) {
        val oldItems = items
        items = newItems
        if (oldItems.size == newItems.size && sameOrderIds(oldItems, newItems)) {
            for (i in newItems.indices) {
                val oldItem = oldItems[i]
                val newItem = newItems[i]
                if (oldItem != newItem) {
                    val payload = FeedAdapter.FeedDiffCallback.getChangePayload(oldItem, newItem)
                    if (payload != null) {
                        notifyItemChanged(i, payload)
                    } else {
                        notifyItemChanged(i)
                    }
                }
            }
        } else {
            notifyDataSetChanged()
        }
    }

    private fun sameOrderIds(
        oldItems: List<FeedItem.ImagePost>,
        newItems: List<FeedItem.ImagePost>
    ): Boolean {
        for (i in oldItems.indices) {
            if (oldItems[i].id != newItems[i].id) return false
        }
        return true
    }
}
