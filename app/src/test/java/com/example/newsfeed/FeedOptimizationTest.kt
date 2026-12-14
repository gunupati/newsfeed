package com.example.newsfeed

import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.newsfeed.adapter.CarouselAdapter
import com.example.newsfeed.adapter.FeedAdapter
import com.example.newsfeed.data.FeedRepository
import com.example.newsfeed.image.ImageLoader
import com.example.newsfeed.model.FeedItem
import com.example.newsfeed.model.PreviewState
import com.example.newsfeed.util.FeedFormatters
import com.example.newsfeed.video.VideoCache
import com.example.newsfeed.video.VideoPlaybackManager
import com.example.newsfeed.view.FixedSizeImageView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.xml.parsers.DocumentBuilderFactory

class FeedOptimizationTest {

    @Test
    fun formattersMatchOriginalFormattingAndCacheByMinute() {
        val baseTime = 1_700_000_040_000L // aligned to minute boundary
        val expected = SimpleDateFormat("MMM dd, yyyy HH:mm", Locale.getDefault()).format(Date(baseTime))
        assertEquals(expected, FeedFormatters.formatTimestamp(baseTime))
        assertEquals(expected, FeedFormatters.formatTimestamp(baseTime + 25_000L))

        val nextMinute = baseTime + 60_000L
        val expectedNext = SimpleDateFormat("MMM dd, yyyy HH:mm", Locale.getDefault()).format(Date(nextMinute))
        assertEquals(expectedNext, FeedFormatters.formatTimestamp(nextMinute))

        // Locale/TimeZone change safety
        val originalTz = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
            val expectedUtc = SimpleDateFormat("MMM dd, yyyy HH:mm", Locale.getDefault()).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }.format(Date(baseTime))
            assertEquals(expectedUtc, FeedFormatters.formatTimestamp(baseTime))
        } finally {
            TimeZone.setDefault(originalTz)
        }

        assertEquals("0:00", FeedFormatters.formatDuration(0))
        assertEquals("0:00", FeedFormatters.formatDuration(-5))
        assertEquals("0:05", FeedFormatters.formatDuration(5))
        assertEquals("2:05", FeedFormatters.formatDuration(125))
        assertEquals("10:00", FeedFormatters.formatDuration(600))
        assertEquals("42 likes", FeedFormatters.formatLikes(42))
    }

    @Test
    fun stableIdsAreDeterministicUniqueAndNeverNoId() {
        val repo = FeedRepository()
        val feed = repo.generateFeed(50)
        val allIds = mutableListOf<String>()
        feed.forEach { item ->
            allIds.add(item.id)
            if (item is FeedItem.Carousel) {
                item.items.forEach { allIds.add(it.id) }
            }
        }
        val hashes = allIds.map { FeedFormatters.stableIdFor(it) }
        assertEquals(allIds.size, hashes.toSet().size)
        assertTrue(hashes.none { it == RecyclerView.NO_ID })
        allIds.forEach { id ->
            assertEquals(FeedFormatters.stableIdFor(id), FeedFormatters.stableIdFor(id))
        }
    }

    @Test
    fun diffCallbackProducesExactPayloadsForAllFeedItemTypes() {
        val textOld = FeedItem.TextPost("t1", "A", 1000L, 10, "Hello")
        assertTrue(FeedAdapter.FeedDiffCallback.areItemsTheSame(textOld, textOld.copy(likeCount = 11)))
        assertFalse(FeedAdapter.FeedDiffCallback.areContentsTheSame(textOld, textOld.copy(likeCount = 11)))
        assertEquals(
            FeedAdapter.PAYLOAD_LIKES,
            FeedAdapter.FeedDiffCallback.getChangePayload(textOld, textOld.copy(likeCount = 11))
        )
        assertNull(FeedAdapter.FeedDiffCallback.getChangePayload(textOld, textOld.copy(text = "Changed")))
        assertNull(FeedAdapter.FeedDiffCallback.getChangePayload(textOld, textOld.copy(author = "Other")))

        val imgOld = FeedItem.ImagePost("i1", "A", 1000L, 5, "https://a/1.jpg", "Cap")
        assertEquals(
            FeedAdapter.PAYLOAD_LIKES,
            FeedAdapter.FeedDiffCallback.getChangePayload(imgOld, imgOld.copy(likeCount = 6))
        )
        assertNull(FeedAdapter.FeedDiffCallback.getChangePayload(imgOld, imgOld.copy(imageUrl = "https://a/2.jpg")))
        assertNull(FeedAdapter.FeedDiffCallback.getChangePayload(imgOld, imgOld.copy(caption = "New")))

        val vidOld = FeedItem.VideoPost("v1", "A", 1000L, 5, "https://a/v.mp4", "https://a/t.jpg", 60, false)
        assertEquals(
            FeedAdapter.PAYLOAD_LIKES,
            FeedAdapter.FeedDiffCallback.getChangePayload(vidOld, vidOld.copy(likeCount = 7))
        )
        assertEquals(
            FeedAdapter.PAYLOAD_VIDEO_PLAYBACK,
            FeedAdapter.FeedDiffCallback.getChangePayload(vidOld, vidOld.copy(isPlaying = true))
        )
        assertEquals(
            FeedAdapter.PAYLOAD_LIKES or FeedAdapter.PAYLOAD_VIDEO_PLAYBACK,
            FeedAdapter.FeedDiffCallback.getChangePayload(vidOld, vidOld.copy(likeCount = 7, isPlaying = true))
        )
        assertNull(FeedAdapter.FeedDiffCallback.getChangePayload(vidOld, vidOld.copy(durationSeconds = 90)))

        val linkOld = FeedItem.LinkPost("l1", "A", 1000L, 3, "https://example.com/1", PreviewState.LOADING)
        val linkLoaded = linkOld.copy(
            previewState = PreviewState.LOADED,
            previewTitle = "Title",
            previewDescription = "Desc",
            previewImageUrl = "https://example.com/img.jpg"
        )
        assertEquals(
            FeedAdapter.PAYLOAD_LINK_PREVIEW,
            FeedAdapter.FeedDiffCallback.getChangePayload(linkOld, linkLoaded)
        )
        assertEquals(
            FeedAdapter.PAYLOAD_LINK_PREVIEW,
            FeedAdapter.FeedDiffCallback.getChangePayload(linkOld, linkOld.copy(previewState = PreviewState.FAILED))
        )
        assertEquals(
            FeedAdapter.PAYLOAD_LIKES or FeedAdapter.PAYLOAD_LINK_PREVIEW,
            FeedAdapter.FeedDiffCallback.getChangePayload(linkOld, linkLoaded.copy(likeCount = 4))
        )
        assertNull(FeedAdapter.FeedDiffCallback.getChangePayload(linkOld, linkOld.copy(url = "https://example.com/2")))

        val carouselOld = FeedItem.Carousel("c1", "A", 1000L, 0, "Title", listOf(imgOld))
        assertEquals(
            FeedAdapter.PAYLOAD_LIKES,
            FeedAdapter.FeedDiffCallback.getChangePayload(carouselOld, carouselOld.copy(likeCount = 1))
        )
        assertEquals(
            FeedAdapter.PAYLOAD_CAROUSEL_ITEMS,
            FeedAdapter.FeedDiffCallback.getChangePayload(
                carouselOld,
                carouselOld.copy(items = listOf(imgOld.copy(likeCount = 99)))
            )
        )
        assertNull(FeedAdapter.FeedDiffCallback.getChangePayload(carouselOld, carouselOld.copy(title = "Other")))

        // Different types with same id -> full rebind (null payload)
        assertNull(FeedAdapter.FeedDiffCallback.getChangePayload(textOld, imgOld.copy(id = "t1")))
    }

    @Test
    fun imageLoaderDownsamplingFormulaIsCorrect() {
        assertEquals(1, ImageLoader.calculateInSampleSize(400, 300, 400, 300))
        assertEquals(1, ImageLoader.calculateInSampleSize(200, 150, 400, 300))
        assertEquals(1, ImageLoader.calculateInSampleSize(600, 450, 400, 300))
        assertEquals(2, ImageLoader.calculateInSampleSize(800, 600, 400, 300))
        assertEquals(4, ImageLoader.calculateInSampleSize(1600, 1200, 400, 300))
        assertEquals(8, ImageLoader.calculateInSampleSize(3200, 2400, 400, 300))
        assertEquals(1, ImageLoader.calculateInSampleSize(1000, 1000, 0, 0))
    }

    @Test
    fun repositoryReturnsFreshSnapshotsForDiffUtil() {
        val repo = FeedRepository()
        val initial = repo.generateFeed(50)
        assertEquals(50, initial.size)

        val updatedLikes = repo.updateLikeCount(initial.first().id, initial.first().likeCount + 1)
        assertNotSame(initial, updatedLikes)
        assertEquals(initial.first().likeCount + 1, updatedLikes.first().likeCount)

        val firstLink = initial.filterIsInstance<FeedItem.LinkPost>().first()
        val loaded = repo.updateLinkPreview(firstLink.id, "T", "D", "https://img")
        val updatedLink = loaded.filterIsInstance<FeedItem.LinkPost>().first { it.id == firstLink.id }
        assertEquals(PreviewState.LOADED, updatedLink.previewState)
        assertEquals("T", updatedLink.previewTitle)

        val failed = repo.failLinkPreview(firstLink.id)
        val failedLink = failed.filterIsInstance<FeedItem.LinkPost>().first { it.id == firstLink.id }
        assertEquals(PreviewState.FAILED, failedLink.previewState)
    }

    @Test
    fun adapterClassExtendsListAdapterWithConsolidatedViewTypes() {
        assertTrue(ListAdapter::class.java.isAssignableFrom(FeedAdapter::class.java))
        assertEquals(0, FeedAdapter.TYPE_TEXT)
        assertEquals(1, FeedAdapter.TYPE_IMAGE)
        assertEquals(2, FeedAdapter.TYPE_VIDEO)
        assertEquals(3, FeedAdapter.TYPE_LINK)
        assertEquals(4, FeedAdapter.TYPE_CAROUSEL)
    }

    @Test
    fun flattenedXmlLayoutsAvoidHeavyContainersAutoLinkAndOverdraw() {
        val layoutDir = listOf(
            File("src/main/res/layout"),
            File("app/src/main/res/layout")
        ).first { it.exists() }

        val expectedSpecs = mapOf(
            "item_text.xml" to Pair(2, setOf("iv_avatar", "tv_author", "tv_timestamp", "tv_text", "tv_likes")),
            "item_image.xml" to Pair(2, setOf("iv_avatar", "tv_author", "tv_timestamp", "iv_image", "tv_caption", "tv_likes")),
            "item_video.xml" to Pair(3, setOf("iv_avatar", "tv_author", "tv_timestamp", "videoContent", "iv_thumbnail", "iv_play_icon", "tv_duration", "tv_likes")),
            "item_link.xml" to Pair(4, setOf("iv_avatar", "tv_author", "tv_timestamp", "tv_url", "loading_spinner", "preview_container", "iv_preview_image", "tv_preview_title", "tv_preview_desc", "tv_error", "tv_likes")),
            "item_carousel.xml" to Pair(2, setOf("iv_avatar", "tv_author", "tv_timestamp", "tv_carousel_title", "rv_carousel"))
        )

        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        val androidNs = "http://schemas.android.com/apk/res/android"

        for ((fileName, spec) in expectedSpecs) {
            val (maxAllowedDepth, requiredIds) = spec
            val doc = factory.newDocumentBuilder().parse(File(layoutDir, fileName))
            val root = doc.documentElement

            // Root should not paint redundant white background over white windowBackground
            assertEquals(
                "$fileName root should not have redundant background",
                "",
                root.getAttributeNS(androidNs, "background")
            )

            val depth = xmlDepth(root)
            assertTrue("$fileName depth $depth > $maxAllowedDepth", depth <= maxAllowedDepth)

            val tags = mutableListOf<String>()
            val foundIds = mutableSetOf<String>()
            var hasWeight = false
            var hasAutoLink = false
            walkXml(root) { el ->
                tags.add(el.tagName)
                val idAttr = el.getAttributeNS(androidNs, "id")
                if (idAttr.startsWith("@+id/")) {
                    foundIds.add(idAttr.removePrefix("@+id/"))
                }
                if (el.getAttributeNS(androidNs, "layout_weight").isNotEmpty()) {
                    hasWeight = true
                }
                if (el.getAttributeNS(androidNs, "autoLink").isNotEmpty()) {
                    hasAutoLink = true
                }
            }

            assertFalse("$fileName must not use RelativeLayout", tags.contains("RelativeLayout"))
            assertFalse("$fileName must not use VideoView", tags.contains("VideoView"))
            assertFalse("$fileName must not use layout_weight", hasWeight)
            assertFalse("$fileName must not use autoLink", hasAutoLink)
            assertFalse("$fileName should not use author_barrier", foundIds.contains("author_barrier"))
            assertTrue(
                "$fileName missing required ids: ${requiredIds - foundIds}",
                foundIds.containsAll(requiredIds)
            )
            if (fileName in setOf("item_image.xml", "item_video.xml", "item_link.xml")) {
                assertTrue(
                    "$fileName should use FixedSizeImageView to prevent mid-scroll relayout cascades",
                    tags.contains(FixedSizeImageView::class.java.name)
                )
            }
        }
    }

    @Test
    fun carouselAdapterAndFixedSizeImageViewContractsAreValid() {
        assertTrue(RecyclerView.Adapter::class.java.isAssignableFrom(CarouselAdapter::class.java))
        assertTrue(android.widget.ImageView::class.java.isAssignableFrom(FixedSizeImageView::class.java))

        // Verify ImageLoader keys memory cache strictly by URL (no dimension-suffixed key builder)
        val buildCacheKeyExists = ImageLoader::class.java.declaredMethods.any {
            it.name.startsWith("buildCacheKey")
        }
        assertFalse("ImageLoader should key memory cache by URL rather than fluctuating view dimensions", buildCacheKeyExists)
    }

    @Test
    fun videoPlaybackManagerAutoplayThresholdsAndCenterCropMathAreValid() {
        assertTrue(VideoPlaybackManager.AUTOPLAY_VISIBILITY_THRESHOLD > VideoPlaybackManager.DETACH_VISIBILITY_THRESHOLD)
        assertEquals(0.5f, VideoPlaybackManager.AUTOPLAY_VISIBILITY_THRESHOLD, 0.001f)
        assertEquals(0.25f, VideoPlaybackManager.DETACH_VISIBILITY_THRESHOLD, 0.001f)

        // Feed-tuned ExoPlayer LoadControl invariants
        assertTrue(VideoPlaybackManager.BUFFER_FOR_PLAYBACK_MS <= VideoPlaybackManager.BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS)
        assertTrue(VideoPlaybackManager.BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS <= VideoPlaybackManager.MIN_BUFFER_MS)
        assertTrue(VideoPlaybackManager.MIN_BUFFER_MS <= VideoPlaybackManager.MAX_BUFFER_MS)
        assertTrue(VideoCache.DEFAULT_PRELOAD_BYTES >= 512_000L)

        // 16:9 video in wider-than-tall 1000x660 view -> scales X to crop sides, Y stays 1.0
        val (wideScaleX, wideScaleY) = VideoPlaybackManager.calculateCenterCropScale(1000, 660, 1280, 720)
        assertTrue(wideScaleX > 1f)
        assertEquals(1f, wideScaleY, 0.001f)

        // 1:1 square video in 1000x660 view -> scales Y to crop top/bottom, X stays 1.0
        val (sqScaleX, sqScaleY) = VideoPlaybackManager.calculateCenterCropScale(1000, 660, 400, 400)
        assertEquals(1f, sqScaleX, 0.001f)
        assertTrue(sqScaleY > 1f)

        // Exact aspect ratio match -> (1.0, 1.0)
        val (exactX, exactY) = VideoPlaybackManager.calculateCenterCropScale(1280, 720, 640, 360)
        assertEquals(1f, exactX, 0.001f)
        assertEquals(1f, exactY, 0.001f)
    }

    private fun xmlDepth(element: Element): Int {
        var maxChild = 0
        val children = element.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i)
            if (node.nodeType == Node.ELEMENT_NODE) {
                val childDepth = xmlDepth(node as Element)
                if (childDepth > maxChild) maxChild = childDepth
            }
        }
        return maxChild + 1
    }

    private fun walkXml(element: Element, visitor: (Element) -> Unit) {
        visitor(element)
        val children = element.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i)
            if (node.nodeType == Node.ELEMENT_NODE) {
                walkXml(node as Element, visitor)
            }
        }
    }
}
