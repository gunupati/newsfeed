package com.example.newsfeed.image

import android.content.ComponentCallbacks2
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.os.Process
import android.util.LruCache
import android.widget.ImageView
import com.example.newsfeed.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.lang.ref.WeakReference
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class ImageLoader internal constructor(
    maxMemoryCacheKb: Int = defaultMemoryCacheSizeKb(),
    private val diskCacheMaxBytes: Long = DEFAULT_DISK_CACHE_BYTES,
    private val decodeDispatcher: CoroutineDispatcher = createBackgroundDispatcher("FeedImageDecode", DECODE_THREAD_COUNT),
    private val networkDispatcher: CoroutineDispatcher = createBackgroundDispatcher("FeedImageNet", NETWORK_THREAD_COUNT),
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate
) {

    private val scope = CoroutineScope(SupervisorJob() + decodeDispatcher)
    private val inFlightDownloads = ConcurrentHashMap<String, Deferred<File?>>()
    private val diskWriteCount = AtomicInteger(0)

    @Volatile
    private var diskCacheDir: File? = null

    /**
     * Keyed strictly by URL so recycled ImageViews (whose measured width may differ from
     * pre-layout width or between outer feed and horizontal carousels) always get synchronous
     * memory cache hits instead of flashing placeholders and re-decoding.
     */
    private val memoryCache = object : LruCache<String, Bitmap>(maxMemoryCacheKb.coerceAtLeast(4 * 1024)) {
        override fun sizeOf(key: String, value: Bitmap): Int {
            return (value.allocationByteCount / 1024).coerceAtLeast(1)
        }
    }

    fun init(context: Context) {
        if (diskCacheDir == null) {
            synchronized(this) {
                if (diskCacheDir == null) {
                    val dir = File(context.applicationContext.cacheDir, DISK_CACHE_DIR_NAME)
                    if (!dir.exists()) {
                        dir.mkdirs()
                    }
                    diskCacheDir = dir
                }
            }
        }
    }

    fun load(imageView: ImageView, url: String) {
        if (url.isBlank()) {
            cancel(imageView)
            imageView.setImageDrawable(null)
            return
        }

        if (diskCacheDir == null) {
            imageView.context?.applicationContext?.let { init(it) }
        }

        // Fast path 1: synchronous memory cache hit — zero flash, zero async hop
        val cachedBitmap = memoryCache.get(url)
        if (cachedBitmap != null && !cachedBitmap.isRecycled) {
            cancelActiveJob(imageView)
            imageView.setTag(R.id.tag_image_url, url)
            val currentBitmap = (imageView.drawable as? BitmapDrawable)?.bitmap
            if (currentBitmap !== cachedBitmap) {
                imageView.setImageBitmap(cachedBitmap)
            }
            return
        }

        // Fast path 2: ImageView already displays this exact URL's bitmap (even if evicted from LRU)
        val existingTag = imageView.getTag(R.id.tag_image_url)
        if (existingTag == url) {
            val currentBitmap = (imageView.drawable as? BitmapDrawable)?.bitmap
            if (currentBitmap != null && !currentBitmap.isRecycled) {
                cancelActiveJob(imageView)
                memoryCache.put(url, currentBitmap)
                return
            }
            val existingJob = imageView.getTag(R.id.tag_image_job) as? Job
            if (existingJob?.isActive == true) {
                return
            }
        }

        cancelActiveJob(imageView)
        imageView.setTag(R.id.tag_image_url, url)
        if (imageView.drawable !is ColorDrawable) {
            imageView.setImageDrawable(ColorDrawable(PLACEHOLDER_COLOR))
        }

        val (reqWidth, reqHeight) = resolveTargetSize(imageView)
        val viewRef = WeakReference(imageView)

        val job = scope.launch(decodeDispatcher) {
            try {
                val bitmap = fetchAndDecode(url, reqWidth, reqHeight)
                if (!isActive || bitmap == null) return@launch

                withContext(mainDispatcher) {
                    val target = viewRef.get() ?: return@withContext
                    if (isActive && target.getTag(R.id.tag_image_url) == url) {
                        target.setImageBitmap(bitmap)
                        target.setTag(R.id.tag_image_job, null)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Keep placeholder on network or decode failure
            }
        }

        imageView.setTag(R.id.tag_image_job, job)
    }

    /**
     * Proactively warms disk and memory caches for upcoming URLs (e.g. off-screen carousel items
     * or items just ahead of the viewport) without starving active on-screen loads.
     */
    fun prefetch(urls: List<String>, reqWidth: Int, reqHeight: Int): Job? {
        if (urls.isEmpty()) return null
        val pending = urls.filter { it.isNotBlank() && !isCachedInMemory(it) }
        if (pending.isEmpty()) return null

        return scope.launch(decodeDispatcher) {
            for (url in pending) {
                if (!isActive) break
                if (isCachedInMemory(url)) continue
                try {
                    fetchAndDecode(url, reqWidth, reqHeight)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Best-effort prefetch
                }
            }
        }
    }

    fun isCachedInMemory(url: String): Boolean {
        val bitmap = memoryCache.get(url)
        return bitmap != null && !bitmap.isRecycled
    }

    fun cancel(imageView: ImageView) {
        cancelActiveJob(imageView)
        imageView.setTag(R.id.tag_image_url, null)
    }

    fun clearMemoryCache() {
        memoryCache.evictAll()
    }

    fun trimMemory(level: Int) {
        when {
            level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> {
                memoryCache.evictAll()
            }
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> {
                memoryCache.trimToSize(memoryCache.maxSize() / 2)
            }
        }
    }

    internal fun putInMemoryCache(url: String, bitmap: Bitmap) {
        memoryCache.put(url, bitmap)
    }

    internal fun getFromMemoryCache(url: String): Bitmap? = memoryCache.get(url)

    private fun cancelActiveJob(imageView: ImageView) {
        val activeJob = imageView.getTag(R.id.tag_image_job) as? Job
        if (activeJob != null) {
            activeJob.cancel()
            imageView.setTag(R.id.tag_image_job, null)
        }
    }

    private suspend fun fetchAndDecode(
        url: String,
        reqWidth: Int,
        reqHeight: Int
    ): Bitmap? {
        memoryCache.get(url)?.let { cached ->
            if (!cached.isRecycled) return cached
        }

        val cacheDir = diskCacheDir
        val decoded: Bitmap? = if (cacheDir != null) {
            // Check local disk cache on decodeDispatcher first so already-downloaded images
            // never queue behind slow HTTP requests on networkDispatcher.
            val hash = sha256Hex(url)
            val localFile = File(cacheDir, hash)
            val file = if (localFile.exists() && localFile.length() > 0L) {
                localFile
            } else {
                getOrDownloadDiskFile(cacheDir, url, hash)
            } ?: return null

            // Avoid duplicate decode if another caller decoded this URL while we awaited download
            memoryCache.get(url)?.let { cached ->
                if (!cached.isRecycled) return cached
            }

            decodeSampledBitmapFromFile(file, reqWidth, reqHeight)
        } else {
            val bytes = withContext(networkDispatcher) { downloadBytes(url) } ?: return null
            decodeSampledBitmapFromBytes(bytes, reqWidth, reqHeight)
        }

        if (decoded != null) {
            try {
                decoded.prepareToDraw()
            } catch (_: Throwable) {
                // Safe fallback in test environments
            }
            memoryCache.put(url, decoded)
        }
        return decoded
    }

    private suspend fun getOrDownloadDiskFile(cacheDir: File, url: String, hash: String): File? {
        val targetFile = File(cacheDir, hash)
        if (targetFile.exists() && targetFile.length() > 0L) {
            return targetFile
        }

        inFlightDownloads[url]?.let { return it.await() }

        // Decouple the actual HTTP download from any single ViewHolder's coroutine so
        // cancelling one recycled view never aborts another waiter or wastes a partial fetch.
        val newDeferred = scope.async(networkDispatcher, start = CoroutineStart.LAZY) {
            try {
                downloadToDisk(url, cacheDir, hash, targetFile)
            } finally {
                inFlightDownloads.remove(url)
            }
        }
        val activeDeferred = inFlightDownloads.putIfAbsent(url, newDeferred) ?: newDeferred
        if (activeDeferred === newDeferred) {
            newDeferred.start()
        } else {
            newDeferred.cancel()
        }
        return activeDeferred.await()
    }

    private fun openConnection(url: String): HttpURLConnection? {
        var currentUrl = url
        repeat(MAX_REDIRECTS) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = false
                doInput = true
                setRequestProperty("Accept", "image/*")
            }
            val code = conn.responseCode
            if (code in 300..308) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) return null
                currentUrl = URL(URL(currentUrl), location).toString()
            } else if (code in 200..299) {
                return conn
            } else {
                conn.disconnect()
                return null
            }
        }
        return null
    }

    private fun downloadToDisk(url: String, cacheDir: File, hash: String, targetFile: File): File? {
        if (targetFile.exists() && targetFile.length() > 0L) {
            return targetFile
        }
        val tempFile = File(cacheDir, "$hash.${System.nanoTime()}.tmp")
        var connection: HttpURLConnection? = null
        return try {
            connection = openConnection(url) ?: return null
            connection.inputStream.use { input ->
                FileOutputStream(tempFile).use { output ->
                    val buffer = ByteArray(8 * 1024)
                    var read: Int
                    while (input.read(buffer).also { read = it } != -1) {
                        output.write(buffer, 0, read)
                    }
                    output.flush()
                }
            }
            if (tempFile.length() <= 0L) {
                tempFile.delete()
                return null
            }
            if (targetFile.exists()) {
                targetFile.delete()
            }
            if (!tempFile.renameTo(targetFile)) {
                tempFile.copyTo(targetFile, overwrite = true)
                tempFile.delete()
            }
            if (diskWriteCount.incrementAndGet() % DISK_PRUNE_INTERVAL == 0) {
                pruneDiskCacheIfNeeded(cacheDir)
            }
            targetFile
        } catch (_: Exception) {
            tempFile.delete()
            null
        } finally {
            connection?.disconnect()
        }
    }

    private fun downloadBytes(url: String): ByteArray? {
        var connection: HttpURLConnection? = null
        return try {
            connection = openConnection(url) ?: return null
            connection.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(8 * 1024)
                var read: Int
                while (input.read(buffer).also { read = it } != -1) {
                    out.write(buffer, 0, read)
                }
                out.toByteArray()
            }
        } catch (_: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }

    private fun pruneDiskCacheIfNeeded(cacheDir: File) {
        val files = cacheDir.listFiles { f -> f.isFile && !f.name.endsWith(".tmp") } ?: return
        var totalSize = 0L
        for (file in files) {
            totalSize += file.length()
        }
        if (totalSize <= diskCacheMaxBytes) return

        val targetSize = (diskCacheMaxBytes * 8L) / 10L
        files.sortBy { it.lastModified() }
        for (file in files) {
            if (totalSize <= targetSize) break
            val size = file.length()
            if (file.delete()) {
                totalSize -= size
            }
        }
    }

    private fun resolveTargetSize(imageView: ImageView): Pair<Int, Int> {
        val dm = imageView.resources.displayMetrics
        val lp = imageView.layoutParams
        val width = when {
            imageView.width > 0 -> imageView.width
            lp != null && lp.width > 0 -> lp.width
            else -> dm.widthPixels.coerceAtLeast(1)
        }
        val height = when {
            imageView.height > 0 -> imageView.height
            lp != null && lp.height > 0 -> lp.height
            else -> (dm.heightPixels / 3).coerceAtLeast(1)
        }
        return width to height
    }

    private fun decodeSampledBitmapFromFile(file: File, reqWidth: Int, reqHeight: Int): Bitmap? {
        val options = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        BitmapFactory.decodeFile(file.absolutePath, options)
        if (options.outWidth <= 0 || options.outHeight <= 0) return null

        options.inSampleSize = calculateInSampleSize(
            options.outWidth,
            options.outHeight,
            reqWidth,
            reqHeight
        )
        options.inJustDecodeBounds = false
        options.inPreferredConfig = Bitmap.Config.RGB_565
        return BitmapFactory.decodeFile(file.absolutePath, options)
    }

    private fun decodeSampledBitmapFromBytes(bytes: ByteArray, reqWidth: Int, reqHeight: Int): Bitmap? {
        val options = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        if (options.outWidth <= 0 || options.outHeight <= 0) return null

        options.inSampleSize = calculateInSampleSize(
            options.outWidth,
            options.outHeight,
            reqWidth,
            reqHeight
        )
        options.inJustDecodeBounds = false
        options.inPreferredConfig = Bitmap.Config.RGB_565
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }

    companion object {
        private const val DISK_CACHE_DIR_NAME = "feed_image_cache"
        private const val DEFAULT_DISK_CACHE_BYTES = 32L * 1024L * 1024L
        private const val DISK_PRUNE_INTERVAL = 16
        private const val CONNECT_TIMEOUT_MS = 5_000
        private const val READ_TIMEOUT_MS = 10_000
        private const val MAX_REDIRECTS = 5
        private const val DECODE_THREAD_COUNT = 2
        private const val NETWORK_THREAD_COUNT = 6
        private const val PLACEHOLDER_COLOR = 0xFFEEEEEE.toInt()

        @Volatile
        private var instance: ImageLoader? = null

        fun getInstance(): ImageLoader {
            return instance ?: synchronized(this) {
                instance ?: ImageLoader().also { instance = it }
            }
        }

        internal fun calculateInSampleSize(
            rawWidth: Int,
            rawHeight: Int,
            reqWidth: Int,
            reqHeight: Int
        ): Int {
            var inSampleSize = 1
            if (reqWidth <= 0 || reqHeight <= 0) return inSampleSize
            if (rawHeight > reqHeight || rawWidth > reqWidth) {
                val halfHeight = rawHeight / 2
                val halfWidth = rawWidth / 2
                while (halfHeight / inSampleSize >= reqHeight && halfWidth / inSampleSize >= reqWidth) {
                    inSampleSize *= 2
                }
            }
            return inSampleSize
        }

        private fun defaultMemoryCacheSizeKb(): Int {
            val maxMemoryKb = (Runtime.getRuntime().maxMemory() / 1024L).toInt()
            return (maxMemoryKb / 4).coerceIn(16 * 1024, 64 * 1024)
        }

        private fun createBackgroundDispatcher(prefix: String, threads: Int): CoroutineDispatcher {
            val threadCounter = AtomicInteger(1)
            val executor = Executors.newFixedThreadPool(threads) { runnable ->
                Thread({
                    try {
                        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                    } catch (_: Throwable) {
                        // Ignore outside Android runtime
                    }
                    runnable.run()
                }, "$prefix-${threadCounter.getAndIncrement()}").apply {
                    isDaemon = true
                }
            }
            return executor.asCoroutineDispatcher()
        }

        private fun sha256Hex(input: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
            val chars = CharArray(digest.size * 2)
            val hex = "0123456789abcdef"
            for (i in digest.indices) {
                val v = digest[i].toInt() and 0xFF
                chars[i * 2] = hex[v ushr 4]
                chars[i * 2 + 1] = hex[v and 0x0F]
            }
            return String(chars)
        }
    }
}
