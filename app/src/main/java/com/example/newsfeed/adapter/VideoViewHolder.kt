package com.example.newsfeed.adapter

import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.example.newsfeed.R
import com.example.newsfeed.image.ImageLoader
import com.example.newsfeed.model.FeedItem
import com.example.newsfeed.util.FeedFormatters
import com.example.newsfeed.video.VideoPlaybackManager

class VideoViewHolder(
    itemView: View,
    private val imageLoader: ImageLoader = ImageLoader.getInstance(),
    private val videoPlaybackManager: VideoPlaybackManager? = null,
    private val onItemClick: ((FeedItem.VideoPost) -> Unit)? = null
) : RecyclerView.ViewHolder(itemView) {

    val authorView: TextView = itemView.findViewById(R.id.tv_author)
    val videoContainer: FrameLayout = itemView.findViewById(R.id.videoContent)
    val thumbnailView: ImageView = itemView.findViewById(R.id.iv_thumbnail)
    val durationView: TextView = itemView.findViewById(R.id.tv_duration)
    val playIcon: ImageView = itemView.findViewById(R.id.iv_play_icon)
    val likeView: TextView = itemView.findViewById(R.id.tv_likes)
    val timestampView: TextView = itemView.findViewById(R.id.tv_timestamp)
    val avatarView: ImageView = itemView.findViewById(R.id.iv_avatar)

    private var currentItem: FeedItem.VideoPost? = null

    init {
        videoContainer.setOnClickListener {
            currentItem?.let { item ->
                videoPlaybackManager?.onVideoClicked(this, item)
            }
        }
        playIcon.setOnClickListener {
            videoContainer.performClick()
        }
        itemView.setOnClickListener {
            currentItem?.let { item -> onItemClick?.invoke(item) }
        }
    }

    fun bind(item: FeedItem.VideoPost) {
        val previousItem = currentItem
        if (previousItem != null && previousItem.id != item.id) {
            videoPlaybackManager?.onHolderDetached(this)
        }
        currentItem = item
        authorView.text = item.author
        timestampView.text = FeedFormatters.formatTimestamp(item.timestamp)
        likeView.text = FeedFormatters.formatLikes(item.likeCount)
        durationView.text = FeedFormatters.formatDuration(item.durationSeconds)
        imageLoader.load(thumbnailView, item.thumbnailUrl)

        val isActive = videoPlaybackManager?.isActive(this, item.id) == true
        if (!isActive) {
            thumbnailView.visibility = View.VISIBLE
            playIcon.visibility = if (item.isPlaying) View.GONE else View.VISIBLE
        } else {
            playIcon.visibility = View.GONE
        }
    }

    fun bindLikes(likeCount: Int) {
        currentItem = currentItem?.copy(likeCount = likeCount)
        likeView.text = FeedFormatters.formatLikes(likeCount)
    }

    fun bindPlaybackState(item: FeedItem.VideoPost) {
        currentItem = item
        val isActive = videoPlaybackManager?.isActive(this, item.id) == true
        setPlayingUi(isActive || item.isPlaying)
    }

    fun setPlayingUi(isPlaying: Boolean) {
        if (isPlaying) {
            playIcon.visibility = View.GONE
        } else {
            thumbnailView.visibility = View.VISIBLE
            playIcon.visibility = View.VISIBLE
        }
    }

    fun setVideoRendered(rendered: Boolean) {
        thumbnailView.visibility = if (rendered) View.INVISIBLE else View.VISIBLE
    }

    fun getBoundItem(): FeedItem.VideoPost? = currentItem

    fun onDetached() {
        videoPlaybackManager?.onHolderDetached(this)
    }

    fun recycle() {
        videoPlaybackManager?.onHolderRecycled(this)
        imageLoader.cancel(thumbnailView)
        thumbnailView.setImageDrawable(null)
        thumbnailView.visibility = View.VISIBLE
        playIcon.visibility = View.VISIBLE
        currentItem = null
    }
}
