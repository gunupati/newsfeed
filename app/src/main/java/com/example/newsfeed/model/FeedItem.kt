package com.example.newsfeed.model

enum class PreviewState { LOADING, LOADED, FAILED }

sealed class FeedItem {
    abstract val id: String
    abstract val author: String
    abstract val timestamp: Long
    abstract val likeCount: Int

    data class TextPost(
        override val id: String,
        override val author: String,
        override val timestamp: Long,
        override val likeCount: Int,
        val text: String
    ) : FeedItem()

    data class ImagePost(
        override val id: String,
        override val author: String,
        override val timestamp: Long,
        override val likeCount: Int,
        val imageUrl: String,
        val caption: String
    ) : FeedItem()

    data class VideoPost(
        override val id: String,
        override val author: String,
        override val timestamp: Long,
        override val likeCount: Int,
        val videoUrl: String,
        val thumbnailUrl: String,
        val durationSeconds: Int,
        val isPlaying: Boolean = false
    ) : FeedItem()

    data class LinkPost(
        override val id: String,
        override val author: String,
        override val timestamp: Long,
        override val likeCount: Int,
        val url: String,
        val previewState: PreviewState = PreviewState.LOADING,
        val previewTitle: String? = null,
        val previewDescription: String? = null,
        val previewImageUrl: String? = null
    ) : FeedItem()

    data class Carousel(
        override val id: String,
        override val author: String,
        override val timestamp: Long,
        override val likeCount: Int,
        val title: String,
        val items: List<FeedItem>
    ) : FeedItem()
}
