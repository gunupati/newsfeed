package com.example.newsfeed.adapter

import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.example.newsfeed.R
import com.example.newsfeed.image.ImageLoader
import com.example.newsfeed.model.FeedItem
import com.example.newsfeed.util.FeedFormatters

class ImageViewHolder(
    itemView: View,
    private val imageLoader: ImageLoader = ImageLoader.getInstance(),
    private val onItemClick: ((FeedItem.ImagePost) -> Unit)? = null
) : RecyclerView.ViewHolder(itemView) {

    val authorView: TextView = itemView.findViewById(R.id.tv_author)
    val imageView: ImageView = itemView.findViewById(R.id.iv_image)
    val captionView: TextView = itemView.findViewById(R.id.tv_caption)
    val likeView: TextView = itemView.findViewById(R.id.tv_likes)
    val timestampView: TextView = itemView.findViewById(R.id.tv_timestamp)
    val avatarView: ImageView = itemView.findViewById(R.id.iv_avatar)

    private var currentItem: FeedItem.ImagePost? = null

    init {
        itemView.setOnClickListener {
            currentItem?.let { item -> onItemClick?.invoke(item) }
        }
    }

    fun bind(item: FeedItem.ImagePost) {
        currentItem = item
        authorView.text = item.author
        captionView.text = item.caption
        timestampView.text = FeedFormatters.formatTimestamp(item.timestamp)
        likeView.text = FeedFormatters.formatLikes(item.likeCount)
        imageLoader.load(imageView, item.imageUrl)
    }

    fun bindLikes(likeCount: Int) {
        currentItem = currentItem?.copy(likeCount = likeCount)
        likeView.text = FeedFormatters.formatLikes(likeCount)
    }

    fun recycle() {
        imageLoader.cancel(imageView)
        imageView.setImageDrawable(null)
        currentItem = null
    }
}
