package com.example.newsfeed.adapter

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.newsfeed.R
import com.example.newsfeed.image.ImageLoader
import com.example.newsfeed.model.FeedItem
import com.example.newsfeed.model.PreviewState
import com.example.newsfeed.util.FeedFormatters
import com.example.newsfeed.video.VideoPlaybackManager

class FeedAdapter(
    private val imageLoader: ImageLoader = ImageLoader.getInstance(),
    private val carouselRecycledViewPool: RecyclerView.RecycledViewPool = createDefaultCarouselPool(),
    private val videoPlaybackManager: VideoPlaybackManager? = null,
    private val carouselScrollStates: MutableMap<String, CarouselScrollPosition> = HashMap(),
    private val onItemClick: ((FeedItem) -> Unit)? = null
) : ListAdapter<FeedItem, RecyclerView.ViewHolder>(FeedDiffCallback) {

    init {
        setHasStableIds(true)
    }

    companion object {
        const val TYPE_TEXT = 0
        const val TYPE_IMAGE = 1
        const val TYPE_VIDEO = 2
        const val TYPE_LINK = 3
        const val TYPE_CAROUSEL = 4

        internal const val PAYLOAD_LIKES = 1 shl 0
        internal const val PAYLOAD_LINK_PREVIEW = 1 shl 1
        internal const val PAYLOAD_CAROUSEL_ITEMS = 1 shl 2
        internal const val PAYLOAD_VIDEO_PLAYBACK = 1 shl 3

        fun createDefaultCarouselPool(): RecyclerView.RecycledViewPool {
            return RecyclerView.RecycledViewPool().apply {
                setMaxRecycledViews(TYPE_IMAGE, 16)
            }
        }
    }

    fun getPrefetchUrlsAt(position: Int): List<String> {
        if (position !in 0 until itemCount) return emptyList()
        return when (val item = getItem(position)) {
            is FeedItem.TextPost -> emptyList()
            is FeedItem.ImagePost -> listOf(item.imageUrl)
            is FeedItem.VideoPost -> listOf(item.thumbnailUrl)
            is FeedItem.LinkPost -> {
                if (item.previewState == PreviewState.LOADED && !item.previewImageUrl.isNullOrBlank()) {
                    listOf(item.previewImageUrl)
                } else {
                    emptyList()
                }
            }
            is FeedItem.Carousel -> {
                // Warm first two visible/upcoming items of upcoming carousels
                item.items.asSequence()
                    .filterIsInstance<FeedItem.ImagePost>()
                    .take(2)
                    .map { it.imageUrl }
                    .toList()
            }
        }
    }

    fun getPrefetchVideoUrlAt(position: Int): String? {
        if (position !in 0 until itemCount) return null
        return (getItem(position) as? FeedItem.VideoPost)?.videoUrl
    }

    override fun getItemId(position: Int): Long {
        return FeedFormatters.stableIdFor(getItem(position).id)
    }

    override fun getItemViewType(position: Int): Int {
        return when (getItem(position)) {
            is FeedItem.TextPost -> TYPE_TEXT
            is FeedItem.ImagePost -> TYPE_IMAGE
            is FeedItem.VideoPost -> TYPE_VIDEO
            is FeedItem.LinkPost -> TYPE_LINK
            is FeedItem.Carousel -> TYPE_CAROUSEL
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_TEXT -> TextViewHolder(
                itemView = inflater.inflate(R.layout.item_text, parent, false),
                onItemClick = onItemClick
            )
            TYPE_IMAGE -> ImageViewHolder(
                itemView = inflater.inflate(R.layout.item_image, parent, false),
                imageLoader = imageLoader,
                onItemClick = onItemClick
            )
            TYPE_VIDEO -> VideoViewHolder(
                itemView = inflater.inflate(R.layout.item_video, parent, false),
                imageLoader = imageLoader,
                videoPlaybackManager = videoPlaybackManager,
                onItemClick = onItemClick
            )
            TYPE_LINK -> LinkViewHolder(
                itemView = inflater.inflate(R.layout.item_link, parent, false),
                imageLoader = imageLoader,
                onItemClick = onItemClick
            )
            TYPE_CAROUSEL -> CarouselViewHolder(
                itemView = inflater.inflate(R.layout.item_carousel, parent, false),
                imageLoader = imageLoader,
                carouselRecycledViewPool = carouselRecycledViewPool,
                scrollStates = carouselScrollStates,
                onItemClick = onItemClick
            )
            else -> throw IllegalArgumentException("Unknown view type: $viewType")
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val item = getItem(position)
        when (holder) {
            is TextViewHolder -> holder.bind(item as FeedItem.TextPost)
            is ImageViewHolder -> holder.bind(item as FeedItem.ImagePost)
            is VideoViewHolder -> holder.bind(item as FeedItem.VideoPost)
            is LinkViewHolder -> holder.bind(item as FeedItem.LinkPost)
            is CarouselViewHolder -> holder.bind(item as FeedItem.Carousel)
        }
    }

    override fun onBindViewHolder(
        holder: RecyclerView.ViewHolder,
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

        if (mask == 0) {
            onBindViewHolder(holder, position)
            return
        }

        val item = getItem(position)
        when (holder) {
            is TextViewHolder -> {
                if (mask and PAYLOAD_LIKES != 0) {
                    holder.bindLikes(item.likeCount)
                }
            }
            is ImageViewHolder -> {
                if (mask and PAYLOAD_LIKES != 0) {
                    holder.bindLikes(item.likeCount)
                }
            }
            is VideoViewHolder -> {
                if (mask and PAYLOAD_LIKES != 0) {
                    holder.bindLikes(item.likeCount)
                }
                if (mask and PAYLOAD_VIDEO_PLAYBACK != 0) {
                    holder.bindPlaybackState(item as FeedItem.VideoPost)
                }
            }
            is LinkViewHolder -> {
                if (mask and PAYLOAD_LIKES != 0) {
                    holder.bindLikes(item.likeCount)
                }
                if (mask and PAYLOAD_LINK_PREVIEW != 0) {
                    holder.bindPreview(item as FeedItem.LinkPost)
                }
            }
            is CarouselViewHolder -> {
                if (mask and PAYLOAD_CAROUSEL_ITEMS != 0) {
                    holder.bindItems((item as FeedItem.Carousel).items)
                }
            }
        }
    }

    override fun onViewAttachedToWindow(holder: RecyclerView.ViewHolder) {
        super.onViewAttachedToWindow(holder)
        if (holder is CarouselViewHolder) {
            holder.onAttached()
        }
    }

    override fun onViewDetachedFromWindow(holder: RecyclerView.ViewHolder) {
        super.onViewDetachedFromWindow(holder)
        when (holder) {
            is VideoViewHolder -> holder.onDetached()
            is CarouselViewHolder -> holder.onDetached()
        }
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        super.onViewRecycled(holder)
        when (holder) {
            is TextViewHolder -> holder.recycle()
            is ImageViewHolder -> holder.recycle()
            is VideoViewHolder -> holder.recycle()
            is LinkViewHolder -> holder.recycle()
            is CarouselViewHolder -> holder.recycle()
        }
    }

    object FeedDiffCallback : DiffUtil.ItemCallback<FeedItem>() {
        override fun areItemsTheSame(oldItem: FeedItem, newItem: FeedItem): Boolean {
            return oldItem.id == newItem.id
        }

        override fun areContentsTheSame(oldItem: FeedItem, newItem: FeedItem): Boolean {
            return oldItem == newItem
        }

        override fun getChangePayload(oldItem: FeedItem, newItem: FeedItem): Any? {
            if (oldItem::class != newItem::class) return null
            if (oldItem.author != newItem.author || oldItem.timestamp != newItem.timestamp) {
                return null
            }

            var mask = 0
            if (oldItem.likeCount != newItem.likeCount) {
                mask = mask or PAYLOAD_LIKES
            }

            when {
                oldItem is FeedItem.TextPost && newItem is FeedItem.TextPost -> {
                    if (oldItem.text != newItem.text) return null
                }
                oldItem is FeedItem.ImagePost && newItem is FeedItem.ImagePost -> {
                    if (oldItem.imageUrl != newItem.imageUrl || oldItem.caption != newItem.caption) {
                        return null
                    }
                }
                oldItem is FeedItem.VideoPost && newItem is FeedItem.VideoPost -> {
                    if (oldItem.videoUrl != newItem.videoUrl ||
                        oldItem.thumbnailUrl != newItem.thumbnailUrl ||
                        oldItem.durationSeconds != newItem.durationSeconds
                    ) {
                        return null
                    }
                    if (oldItem.isPlaying != newItem.isPlaying) {
                        mask = mask or PAYLOAD_VIDEO_PLAYBACK
                    }
                }
                oldItem is FeedItem.LinkPost && newItem is FeedItem.LinkPost -> {
                    if (oldItem.url != newItem.url) return null
                    if (oldItem.previewState != newItem.previewState ||
                        oldItem.previewTitle != newItem.previewTitle ||
                        oldItem.previewDescription != newItem.previewDescription ||
                        oldItem.previewImageUrl != newItem.previewImageUrl
                    ) {
                        mask = mask or PAYLOAD_LINK_PREVIEW
                    }
                }
                oldItem is FeedItem.Carousel && newItem is FeedItem.Carousel -> {
                    if (oldItem.title != newItem.title) return null
                    if (oldItem.items != newItem.items) {
                        mask = mask or PAYLOAD_CAROUSEL_ITEMS
                    }
                }
                else -> return null
            }

            return if (mask != 0) mask else null
        }
    }
}
