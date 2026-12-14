package com.example.newsfeed.video

import android.content.Context
import android.graphics.Matrix
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.TextureView
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.recyclerview.widget.RecyclerView
import com.example.newsfeed.adapter.VideoViewHolder
import com.example.newsfeed.model.FeedItem
import kotlin.math.abs

/**
 * Coordinates smooth, single-player Jetpack Media3 (ExoPlayer) video autoplay across the feed.
 *
 * Key playback & scroll-performance guarantees:
 * - Zero player/surface work during onCreateViewHolder or onBindViewHolder.
 * - Single lazily created ExoPlayer backed by process-wide SimpleCache + feed-tuned LoadControl
 *   (500ms playback startup buffer, 15s cap) and viewport-aware DefaultTrackSelector.
 * - Persists playback position per video ID so scrolling away and back resumes seamlessly.
 * - Lazily attaches a TextureView at alpha=1f behind iv_thumbnail (keeping SwipeRefreshLayout,
 *   RecyclerView scrolling, and overlays completely artifact-free) and reveals video on ExoPlayer's
 *   exact onRenderedFirstFrame() callback.
 * - Autoplays the most visible video (>= 50% visible, center-preferred) when scrolling settles,
 *   on initial/programmatic scroll, or after a brief pause on slow drags, with zero playback churn
 *   during fast flings.
 */
@OptIn(UnstableApi::class)
class VideoPlaybackManager(context: Context) {

    private val appContext: Context = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val visibilityRect = Rect()
    private val recyclerViewRect = Rect()
    private val videoPositions = HashMap<String, Long>()

    // Main-thread state
    private var exoPlayer: ExoPlayer? = null
    private var attachedRecyclerView: RecyclerView? = null
    private var activeHolder: VideoViewHolder? = null
    private var activeVideoId: String? = null
    private var activeTextureView: TextureView? = null
    private var lastVideoWidth: Int = 0
    private var lastVideoHeight: Int = 0
    private var userPausedVideoId: String? = null
    private var isLifecycleActive: Boolean = true
    private var isReleased: Boolean = false

    private val debouncedAutoPlayRunnable = Runnable {
        playMostVisibleVideo()
    }

    private val playerListener = object : Player.Listener {
        override fun onRenderedFirstFrame() {
            if (!isReleased) {
                activeHolder?.setVideoRendered(true)
            }
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (isReleased) return
            if (videoSize.width > 0 && videoSize.height > 0) {
                lastVideoWidth = videoSize.width
                lastVideoHeight = videoSize.height
                applyCenterCropTransform(videoSize.width, videoSize.height)
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            if (!isReleased) {
                stopActivePlayback(savePosition = false)
            }
        }
    }

    private val scrollListener = object : RecyclerView.OnScrollListener() {
        override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
            if (isReleased || !isLifecycleActive) return
            when (newState) {
                RecyclerView.SCROLL_STATE_IDLE -> {
                    mainHandler.removeCallbacks(debouncedAutoPlayRunnable)
                    playMostVisibleVideo()
                }
                RecyclerView.SCROLL_STATE_SETTLING -> {
                    // Never start new video preparation mid-fling
                    mainHandler.removeCallbacks(debouncedAutoPlayRunnable)
                }
            }
        }

        override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
            if (isReleased || !isLifecycleActive) return

            // Immediately stop active playback once it scrolls mostly out of view
            val holder = activeHolder
            if (holder != null && visibleHeightRatio(holder) < DETACH_VISIBILITY_THRESHOLD) {
                stopActivePlayback(savePosition = true)
            }

            // Clear per-video user pause once that video scrolls away
            val pausedId = userPausedVideoId
            if (pausedId != null && !isVideoIdSufficientlyVisible(recyclerView, pausedId, DETACH_VISIBILITY_THRESHOLD)) {
                userPausedVideoId = null
            }

            when (recyclerView.scrollState) {
                RecyclerView.SCROLL_STATE_IDLE -> {
                    // Covers programmatic scrollToPosition() where onScrollStateChanged is not fired
                    mainHandler.removeCallbacks(debouncedAutoPlayRunnable)
                    playMostVisibleVideo()
                }
                RecyclerView.SCROLL_STATE_DRAGGING -> {
                    mainHandler.removeCallbacks(debouncedAutoPlayRunnable)
                    if (abs(dy) <= SLOW_DRAG_DY_THRESHOLD_PX) {
                        mainHandler.postDelayed(debouncedAutoPlayRunnable, DRAG_AUTOPLAY_DEBOUNCE_MS)
                    }
                }
                RecyclerView.SCROLL_STATE_SETTLING -> {
                    mainHandler.removeCallbacks(debouncedAutoPlayRunnable)
                }
            }
        }
    }

    fun attachToRecyclerView(recyclerView: RecyclerView) {
        if (attachedRecyclerView === recyclerView) return
        detachFromRecyclerView()
        attachedRecyclerView = recyclerView
        recyclerView.addOnScrollListener(scrollListener)
    }

    fun detachFromRecyclerView() {
        mainHandler.removeCallbacks(debouncedAutoPlayRunnable)
        attachedRecyclerView?.removeOnScrollListener(scrollListener)
        attachedRecyclerView = null
        userPausedVideoId = null
        stopActivePlayback(savePosition = true)
    }

    fun isActive(holder: VideoViewHolder, videoId: String): Boolean {
        return activeHolder === holder && activeVideoId == videoId
    }

    fun isPlaying(videoId: String): Boolean {
        return activeVideoId == videoId && activeHolder != null
    }

    fun onVideoClicked(holder: VideoViewHolder, item: FeedItem.VideoPost) {
        if (isReleased || !isLifecycleActive) return
        mainHandler.removeCallbacks(debouncedAutoPlayRunnable)
        if (activeHolder === holder && activeVideoId == item.id) {
            userPausedVideoId = item.id
            stopActivePlayback(savePosition = true)
        } else {
            userPausedVideoId = null
            playHolder(holder, item)
        }
    }

    fun playMostVisibleVideo() {
        if (isReleased || !isLifecycleActive) return
        val recyclerView = attachedRecyclerView ?: return
        if (recyclerView.childCount == 0) return

        val bestHolder = selectBestVisibleVideoHolder(recyclerView)
        if (bestHolder == null) {
            if (activeHolder != null) {
                stopActivePlayback(savePosition = true)
            }
            return
        }

        val item = bestHolder.getBoundItem() ?: return
        if (userPausedVideoId == item.id) {
            return
        }
        if (activeHolder === bestHolder && activeVideoId == item.id) {
            return
        }
        playHolder(bestHolder, item)
    }

    fun onHolderDetached(holder: VideoViewHolder) {
        if (holder.getBoundItem()?.id == userPausedVideoId) {
            userPausedVideoId = null
        }
        if (activeHolder === holder) {
            stopActivePlayback(savePosition = true)
        }
    }

    fun onHolderRecycled(holder: VideoViewHolder) {
        if (holder.getBoundItem()?.id == userPausedVideoId) {
            userPausedVideoId = null
        }
        if (activeHolder === holder) {
            stopActivePlayback(savePosition = true)
        }
    }

    fun onResume() {
        if (isReleased) return
        isLifecycleActive = true
        attachedRecyclerView?.post { playMostVisibleVideo() }
    }

    fun onPause() {
        isLifecycleActive = false
        mainHandler.removeCallbacks(debouncedAutoPlayRunnable)
        stopActivePlayback(savePosition = true)
    }

    fun release() {
        if (isReleased) return
        isReleased = true
        isLifecycleActive = false
        mainHandler.removeCallbacksAndMessages(null)
        attachedRecyclerView?.removeOnScrollListener(scrollListener)
        attachedRecyclerView = null
        userPausedVideoId = null

        activeHolder?.setPlayingUi(false)
        detachActiveTextureView()
        activeHolder = null
        activeVideoId = null

        exoPlayer?.let { player ->
            player.removeListener(playerListener)
            player.release()
        }
        exoPlayer = null
        VideoCache.cancelAllPreloads()
    }

    private fun getOrCreatePlayer(): ExoPlayer {
        return exoPlayer ?: run {
            val dm = appContext.resources.displayMetrics
            val maxVideoWidth = dm.widthPixels.coerceAtLeast(1280)
            val maxVideoHeight = ((220 * dm.density).toInt() * 2).coerceAtLeast(720)

            val trackSelector = DefaultTrackSelector(appContext).apply {
                parameters = buildUponParameters()
                    .setMaxVideoSize(maxVideoWidth, maxVideoHeight)
                    .setForceLowestBitrate(false)
                    .build()
            }

            val loadControl = DefaultLoadControl.Builder()
                .setBufferDurationsMs(
                    MIN_BUFFER_MS,
                    MAX_BUFFER_MS,
                    BUFFER_FOR_PLAYBACK_MS,
                    BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS
                )
                .setPrioritizeTimeOverSizeThresholds(true)
                .build()

            val mediaSourceFactory = DefaultMediaSourceFactory(
                VideoCache.getCacheDataSourceFactory(appContext)
            )

            val audioAttributes = AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build()

            ExoPlayer.Builder(appContext)
                .setTrackSelector(trackSelector)
                .setLoadControl(loadControl)
                .setMediaSourceFactory(mediaSourceFactory)
                .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ true)
                .build()
                .apply {
                    repeatMode = Player.REPEAT_MODE_ONE
                    videoScalingMode = C.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING
                    addListener(playerListener)
                    exoPlayer = this
                }
        }
    }

    private fun playHolder(holder: VideoViewHolder, item: FeedItem.VideoPost) {
        if (isReleased) return
        if (activeHolder !== holder || activeVideoId != item.id) {
            saveActivePlaybackPosition()
            activeHolder?.setPlayingUi(false)
            detachActiveTextureView()
        }

        val player = getOrCreatePlayer()
        activeHolder = holder
        activeVideoId = item.id
        lastVideoWidth = 0
        lastVideoHeight = 0
        holder.setPlayingUi(true)

        val textureView = TextureView(holder.videoContainer.context).apply {
            // Keep alpha=1f behind iv_thumbnail (index 0) so SurfaceTexture initializes
            // immediately while iv_thumbnail prevents any black flash until onRenderedFirstFrame.
            alpha = 1f
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.CENTER
            )
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                if (lastVideoWidth > 0 && lastVideoHeight > 0) {
                    applyCenterCropTransform(lastVideoWidth, lastVideoHeight)
                }
            }
        }

        activeTextureView = textureView
        holder.videoContainer.addView(textureView, 0)
        player.setVideoTextureView(textureView)

        // Cancel any active background preload for this URL so ExoPlayer can immediately read
        // already-cached bytes without contending on SimpleCache's fragment write lock.
        VideoCache.cancelPreload(item.videoUrl)

        val savedPositionMs = videoPositions[item.id] ?: 0L
        player.setMediaItem(MediaItem.fromUri(item.videoUrl), savedPositionMs)
        player.prepare()
        player.playWhenReady = true
    }

    fun stopActivePlayback(savePosition: Boolean = true) {
        if (savePosition) {
            saveActivePlaybackPosition()
        }

        // Restore thumbnail & play icon before clearing surface to avoid any black flash
        activeHolder?.setPlayingUi(false)
        val tv = activeTextureView
        exoPlayer?.let { player ->
            player.playWhenReady = false
            player.stop()
            if (tv != null) {
                player.clearVideoTextureView(tv)
            }
            player.clearMediaItems()
        }
        detachActiveTextureView()
        activeHolder = null
        activeVideoId = null
        lastVideoWidth = 0
        lastVideoHeight = 0
    }

    private fun saveActivePlaybackPosition() {
        val videoId = activeVideoId ?: return
        val player = exoPlayer ?: return
        val pos = player.currentPosition
        if (pos > 0L) {
            videoPositions[videoId] = pos
        }
    }

    private fun detachActiveTextureView() {
        val tv = activeTextureView ?: return
        activeTextureView = null
        exoPlayer?.clearVideoTextureView(tv)
        (tv.parent as? ViewGroup)?.removeView(tv)
    }

    private fun selectBestVisibleVideoHolder(recyclerView: RecyclerView): VideoViewHolder? {
        val rvCenterY = if (recyclerView.getGlobalVisibleRect(recyclerViewRect)) {
            recyclerViewRect.centerY()
        } else {
            recyclerView.height / 2
        }

        var bestHolder: VideoViewHolder? = null
        var bestRatio = 0f
        var bestDistanceToCenter = Int.MAX_VALUE

        for (i in 0 until recyclerView.childCount) {
            val child = recyclerView.getChildAt(i)
            val holder = recyclerView.getChildViewHolder(child) as? VideoViewHolder ?: continue
            val ratio = visibleHeightRatio(holder)
            if (ratio < AUTOPLAY_VISIBILITY_THRESHOLD) continue

            val distance = abs(visibilityRect.centerY() - rvCenterY)
            val isBetter = when {
                bestHolder == null -> true
                ratio > bestRatio + VISIBILITY_TIE_EPSILON -> true
                abs(ratio - bestRatio) <= VISIBILITY_TIE_EPSILON && distance < bestDistanceToCenter -> true
                else -> false
            }
            if (isBetter) {
                bestHolder = holder
                bestRatio = ratio
                bestDistanceToCenter = distance
            }
        }
        return bestHolder
    }

    private fun isVideoIdSufficientlyVisible(
        recyclerView: RecyclerView,
        videoId: String,
        threshold: Float
    ): Boolean {
        for (i in 0 until recyclerView.childCount) {
            val child = recyclerView.getChildAt(i)
            val holder = recyclerView.getChildViewHolder(child) as? VideoViewHolder ?: continue
            if (holder.getBoundItem()?.id == videoId) {
                return visibleHeightRatio(holder) >= threshold
            }
        }
        return false
    }

    private fun applyCenterCropTransform(videoWidth: Int, videoHeight: Int) {
        val tv = activeTextureView ?: return
        val viewWidth = tv.width
        val viewHeight = tv.height
        if (viewWidth <= 0 || viewHeight <= 0 || videoWidth <= 0 || videoHeight <= 0) return

        val matrix = calculateCenterCropMatrix(viewWidth, viewHeight, videoWidth, videoHeight)
        tv.setTransform(matrix)
    }

    private fun visibleHeightRatio(holder: VideoViewHolder): Float {
        val container = holder.videoContainer
        val totalHeight = container.height
        if (totalHeight <= 0 || !container.isShown) return 0f
        if (!container.getGlobalVisibleRect(visibilityRect)) return 0f
        return (visibilityRect.height().toFloat() / totalHeight.toFloat()).coerceIn(0f, 1f)
    }

    companion object {
        internal const val AUTOPLAY_VISIBILITY_THRESHOLD = 0.5f
        internal const val DETACH_VISIBILITY_THRESHOLD = 0.25f
        internal const val MIN_BUFFER_MS = 5_000
        internal const val MAX_BUFFER_MS = 15_000
        internal const val BUFFER_FOR_PLAYBACK_MS = 500
        internal const val BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS = 1_000

        private const val VISIBILITY_TIE_EPSILON = 0.05f
        private const val SLOW_DRAG_DY_THRESHOLD_PX = 20
        private const val DRAG_AUTOPLAY_DEBOUNCE_MS = 180L

        internal fun calculateCenterCropScale(
            viewWidth: Int,
            viewHeight: Int,
            videoWidth: Int,
            videoHeight: Int
        ): Pair<Float, Float> {
            val viewRatio = viewWidth.toFloat() / viewHeight.toFloat()
            val videoRatio = videoWidth.toFloat() / videoHeight.toFloat()
            return if (videoRatio > viewRatio) {
                (videoRatio / viewRatio) to 1f
            } else {
                1f to (viewRatio / videoRatio)
            }
        }

        internal fun calculateCenterCropMatrix(
            viewWidth: Int,
            viewHeight: Int,
            videoWidth: Int,
            videoHeight: Int
        ): Matrix {
            val (scaleX, scaleY) = calculateCenterCropScale(viewWidth, viewHeight, videoWidth, videoHeight)
            return Matrix().apply {
                setScale(scaleX, scaleY, viewWidth / 2f, viewHeight / 2f)
            }
        }
    }
}
