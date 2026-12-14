package com.example.newsfeed.util

import androidx.recyclerview.widget.RecyclerView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

object FeedFormatters {

    private const val DATE_PATTERN = "MMM dd, yyyy HH:mm"
    private const val TIMESTAMP_CACHE_SIZE = 128

    private class ThreadFormatterState(
        var locale: Locale,
        var timeZoneId: String,
        var dateFormat: SimpleDateFormat,
        val reusableDate: Date = Date(0L),
        val cache: LinkedHashMap<Long, String> = object : LinkedHashMap<Long, String>(
            TIMESTAMP_CACHE_SIZE,
            0.75f,
            true
        ) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<Long, String>?
            ): Boolean = size > TIMESTAMP_CACHE_SIZE
        }
    )

    private val threadState = object : ThreadLocal<ThreadFormatterState>() {
        override fun initialValue(): ThreadFormatterState {
            val locale = Locale.getDefault()
            val tz = TimeZone.getDefault()
            return ThreadFormatterState(
                locale = locale,
                timeZoneId = tz.id,
                dateFormat = SimpleDateFormat(DATE_PATTERN, locale).apply {
                    timeZone = tz
                }
            )
        }
    }

    fun formatTimestamp(timestampMillis: Long): String {
        val state = threadState.get()!!
        val currentLocale = Locale.getDefault()
        val currentTz = TimeZone.getDefault()
        if (state.locale != currentLocale || state.timeZoneId != currentTz.id) {
            state.locale = currentLocale
            state.timeZoneId = currentTz.id
            state.dateFormat = SimpleDateFormat(DATE_PATTERN, currentLocale).apply {
                timeZone = currentTz
            }
            state.cache.clear()
        }

        val minuteBucket = if (timestampMillis >= 0L) {
            timestampMillis / 60_000L
        } else {
            (timestampMillis - 59_999L) / 60_000L
        }

        state.cache[minuteBucket]?.let { return it }

        state.reusableDate.time = timestampMillis
        val formatted = state.dateFormat.format(state.reusableDate)
        state.cache[minuteBucket] = formatted
        return formatted
    }

    fun formatDuration(durationSeconds: Int): String {
        val safeSeconds = durationSeconds.coerceAtLeast(0)
        val minutes = safeSeconds / 60
        val seconds = safeSeconds % 60
        return if (seconds < 10) "$minutes:0$seconds" else "$minutes:$seconds"
    }

    fun formatLikes(likeCount: Int): String = "$likeCount likes"

    /**
     * Deterministic 64-bit FNV-1a hash suitable for RecyclerView stable IDs.
     */
    fun stableIdFor(id: String): Long {
        var hash = -0x340d631b7bdddcdbL // 0xcbf29ce484222325UL
        for (i in 0 until id.length) {
            hash = hash xor id[i].code.toLong()
            hash *= 0x100000001b3L
        }
        return if (hash == RecyclerView.NO_ID) 0L else hash
    }
}
