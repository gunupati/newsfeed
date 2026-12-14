package com.example.newsfeed.adapter

import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.example.newsfeed.R
import com.example.newsfeed.model.FeedItem
import com.example.newsfeed.util.FeedFormatters

class TextViewHolder(
    itemView: View,
    private val onItemClick: ((FeedItem.TextPost) -> Unit)? = null
) : RecyclerView.ViewHolder(itemView) {

    val authorView: TextView = itemView.findViewById(R.id.tv_author)
    val textView: TextView = itemView.findViewById(R.id.tv_text)
    val timestampView: TextView = itemView.findViewById(R.id.tv_timestamp)
    val likeView: TextView = itemView.findViewById(R.id.tv_likes)
    val avatarView: ImageView = itemView.findViewById(R.id.iv_avatar)

    private var currentItem: FeedItem.TextPost? = null

    init {
        itemView.setOnClickListener {
            currentItem?.let { item -> onItemClick?.invoke(item) }
        }
    }

    fun bind(item: FeedItem.TextPost) {
        currentItem = item
        authorView.text = item.author
        textView.text = item.text
        timestampView.text = FeedFormatters.formatTimestamp(item.timestamp)
        likeView.text = FeedFormatters.formatLikes(item.likeCount)
    }

    fun bindLikes(likeCount: Int) {
        currentItem = currentItem?.copy(likeCount = likeCount)
        likeView.text = FeedFormatters.formatLikes(likeCount)
    }

    fun recycle() {
        currentItem = null
    }
}
