package com.example.newsfeed.data

import com.example.newsfeed.model.FeedItem
import com.example.newsfeed.model.PreviewState

class FeedRepository {

    private val items = mutableListOf<FeedItem>()

    fun generateFeed(count: Int = 50): List<FeedItem> {
        items.clear()
        val now = System.currentTimeMillis()
        for (i in 0 until count) {
            val itemTimestamp = now - (i * 60000L)
            val item = when (i % 9) {
                0 -> FeedItem.TextPost(
                    id = "text_$i",
                    author = "User ${i % 10}",
                    text = generatePostText(i),
                    timestamp = itemTimestamp,
                    likeCount = (0..500).random()
                )
                1 -> FeedItem.TextPost(
                    id = "text_$i",
                    author = "User ${i % 10}",
                    text = "Quick thought #$i: sometimes the simplest solution is the best one.",
                    timestamp = itemTimestamp,
                    likeCount = (0..500).random()
                )
                2 -> FeedItem.ImagePost(
                    id = "image_$i",
                    author = "Photographer ${i % 5}",
                    imageUrl = "https://picsum.photos/400/300?random=$i",
                    caption = "Beautiful scene captured today #photography #nature",
                    timestamp = itemTimestamp,
                    likeCount = (0..500).random()
                )
                3 -> FeedItem.ImagePost(
                    id = "image_$i",
                    author = "Artist ${i % 5}",
                    imageUrl = "https://picsum.photos/400/400?random=${i + 200}",
                    caption = "New artwork just dropped! What do you think?",
                    timestamp = itemTimestamp,
                    likeCount = (0..500).random()
                )
                4 -> FeedItem.VideoPost(
                    id = "video_$i",
                    author = "Creator ${i % 8}",
                    videoUrl = "https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/BigBuckBunny.mp4",
                    thumbnailUrl = "https://picsum.photos/400/300?random=${i + 100}",
                    durationSeconds = (30..600).random(),
                    timestamp = itemTimestamp,
                    likeCount = (0..500).random()
                )
                5 -> FeedItem.LinkPost(
                    id = "link_$i",
                    author = "Blogger ${i % 6}",
                    url = "https://example.com/article/$i",
                    previewState = PreviewState.LOADING,
                    timestamp = itemTimestamp,
                    likeCount = (0..500).random()
                )
                6 -> FeedItem.Carousel(
                    id = "carousel_$i",
                    author = "Curator ${i % 4}",
                    title = "Trending Today #$i",
                    timestamp = itemTimestamp,
                    likeCount = 0,
                    items = (0..7).map { j ->
                        FeedItem.ImagePost(
                            id = "carousel_${i}_item_$j",
                            author = "User $j",
                            imageUrl = "https://picsum.photos/200/200?random=${i * 10 + j}",
                            caption = "Trending item $j",
                            timestamp = now,
                            likeCount = (0..100).random()
                        )
                    }
                )
                7 -> FeedItem.VideoPost(
                    id = "video_$i",
                    author = "Creator ${7}",
                    videoUrl = "https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/ElephantsDream.mp4",
                    thumbnailUrl = "https://picsum.photos/400/300?random=${i + 100}",
                    durationSeconds = (30..600).random(),
                    timestamp = itemTimestamp,
                    likeCount = (0..500).random()
                )
                8 -> FeedItem.VideoPost(
                    id = "video_$i",
                    author = "Creator ${9}",
                    videoUrl = "https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/ForBiggerBlazes.mp4",
                    thumbnailUrl = "https://picsum.photos/400/300?random=${i + 100}",
                    durationSeconds = (30..600).random(),
                    timestamp = itemTimestamp,
                    likeCount = (0..500).random()
                )
                else -> throw IllegalStateException()
            }
            items.add(item)
        }
        return items.toList()
    }

    fun updateLikeCount(itemId: String, newCount: Int): List<FeedItem> {
        val index = items.indexOfFirst { it.id == itemId }
        if (index != -1) {
            items[index] = when (val item = items[index]) {
                is FeedItem.TextPost -> item.copy(likeCount = newCount)
                is FeedItem.ImagePost -> item.copy(likeCount = newCount)
                is FeedItem.VideoPost -> item.copy(likeCount = newCount)
                is FeedItem.LinkPost -> item.copy(likeCount = newCount)
                is FeedItem.Carousel -> item.copy(likeCount = newCount)
            }
        }
        return items.toList()
    }

    fun updateLinkPreview(
        itemId: String,
        title: String,
        description: String,
        imageUrl: String
    ): List<FeedItem> {
        val index = items.indexOfFirst { it.id == itemId }
        if (index != -1) {
            val item = items[index]
            if (item is FeedItem.LinkPost) {
                items[index] = item.copy(
                    previewState = PreviewState.LOADED,
                    previewTitle = title,
                    previewDescription = description,
                    previewImageUrl = imageUrl
                )
            }
        }
        return items.toList()
    }

    fun failLinkPreview(itemId: String): List<FeedItem> {
        val index = items.indexOfFirst { it.id == itemId }
        if (index != -1) {
            val item = items[index]
            if (item is FeedItem.LinkPost) {
                items[index] = item.copy(previewState = PreviewState.FAILED)
            }
        }
        return items.toList()
    }

    fun refreshFeed(): List<FeedItem> {
        items.shuffle()
        return items.toList()
    }

    fun getCurrentItems(): List<FeedItem> = items.toList()

    private fun generatePostText(index: Int): String {
        return SAMPLE_TEXTS[index % SAMPLE_TEXTS.size]
    }

    companion object {
        private val SAMPLE_TEXTS = listOf(
            "Just finished reading an amazing article about software architecture. The key takeaway? Keep it simple. Over-engineering is the enemy of maintainability.",
            "Hot take: most performance issues come from doing too much work on the main thread. Profile first, optimize second.",
            "TIL that RecyclerView has a built-in prefetch mechanism. The more you know!",
            "Working on a new side project. Can't wait to share it with everyone once it's ready.",
            "Does anyone else find it satisfying when you finally track down a memory leak? Just found one that's been bugging us for weeks."
        )
    }
}
