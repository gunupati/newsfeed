package com.example.newsfeed.adapter

import android.text.SpannableString
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.text.style.URLSpan
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.example.newsfeed.R
import com.example.newsfeed.image.ImageLoader
import com.example.newsfeed.model.FeedItem
import com.example.newsfeed.model.PreviewState
import com.example.newsfeed.util.FeedFormatters

class LinkViewHolder(
    itemView: View,
    private val imageLoader: ImageLoader = ImageLoader.getInstance(),
    private val onItemClick: ((FeedItem.LinkPost) -> Unit)? = null
) : RecyclerView.ViewHolder(itemView) {

    val authorView: TextView = itemView.findViewById(R.id.tv_author)
    val urlView: TextView = itemView.findViewById(R.id.tv_url)
    val previewContainer: ViewGroup = itemView.findViewById(R.id.preview_container)
    val previewTitle: TextView = itemView.findViewById(R.id.tv_preview_title)
    val previewDesc: TextView = itemView.findViewById(R.id.tv_preview_desc)
    val previewImage: ImageView = itemView.findViewById(R.id.iv_preview_image)
    val loadingSpinner: ProgressBar = itemView.findViewById(R.id.loading_spinner)
    val errorView: TextView = itemView.findViewById(R.id.tv_error)
    val likeView: TextView = itemView.findViewById(R.id.tv_likes)
    val timestampView: TextView = itemView.findViewById(R.id.tv_timestamp)
    val avatarView: ImageView = itemView.findViewById(R.id.iv_avatar)

    private var currentItem: FeedItem.LinkPost? = null
    private var boundUrl: String? = null

    init {
        urlView.movementMethod = LinkMovementMethod.getInstance()
        itemView.setOnClickListener {
            currentItem?.let { item -> onItemClick?.invoke(item) }
        }
    }

    fun bind(item: FeedItem.LinkPost) {
        currentItem = item
        authorView.text = item.author
        bindUrl(item.url)
        timestampView.text = FeedFormatters.formatTimestamp(item.timestamp)
        likeView.text = FeedFormatters.formatLikes(item.likeCount)
        bindPreview(item)
    }

    fun bindLikes(likeCount: Int) {
        currentItem = currentItem?.copy(likeCount = likeCount)
        likeView.text = FeedFormatters.formatLikes(likeCount)
    }

    fun bindPreview(item: FeedItem.LinkPost) {
        currentItem = item
        when (item.previewState) {
            PreviewState.LOADING -> {
                loadingSpinner.visibility = View.VISIBLE
                previewContainer.visibility = View.GONE
                errorView.visibility = View.GONE
                imageLoader.cancel(previewImage)
            }
            PreviewState.LOADED -> {
                loadingSpinner.visibility = View.GONE
                previewContainer.visibility = View.VISIBLE
                errorView.visibility = View.GONE
                previewTitle.text = item.previewTitle
                previewDesc.text = item.previewDescription
                val imgUrl = item.previewImageUrl
                if (imgUrl != null) {
                    imageLoader.load(previewImage, imgUrl)
                } else {
                    imageLoader.cancel(previewImage)
                    previewImage.setImageDrawable(null)
                }
            }
            PreviewState.FAILED -> {
                loadingSpinner.visibility = View.GONE
                previewContainer.visibility = View.GONE
                errorView.visibility = View.VISIBLE
                errorView.text = FAILED_PREVIEW_TEXT
                imageLoader.cancel(previewImage)
            }
        }
    }

    private fun bindUrl(url: String) {
        if (boundUrl == url) return
        boundUrl = url
        if (url.startsWith("http://") || url.startsWith("https://")) {
            val spannable = SpannableString(url)
            spannable.setSpan(URLSpan(url), 0, url.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            urlView.text = spannable
        } else {
            urlView.text = url
        }
    }

    fun recycle() {
        imageLoader.cancel(previewImage)
        previewImage.setImageDrawable(null)
        boundUrl = null
        currentItem = null
    }

    companion object {
        private const val FAILED_PREVIEW_TEXT = "Failed to load preview"
    }
}
