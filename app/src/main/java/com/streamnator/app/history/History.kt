package com.streamnator.app.history

import android.content.Context
import android.text.format.DateUtils
import androidx.lifecycle.MutableLiveData
import com.streamnator.app.download.Downloads
import com.streamnator.app.ui.main.Kind
import com.streamnator.app.ui.player.PlayerActivity
import com.streamnator.app.ui.player.PlayerQueue
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors

class HistoryEntry(
    val key: String, val kind: Kind, val item: PlayerQueue.Item, val playlistId: Long,
    val position: Long, val duration: Long, val watchedAt: Long
) {
    val finished get() = duration > 0 && position >= duration * 95 / 100
    val percent get() = if (duration > 0) (position * 100 / duration).toInt().coerceIn(0, 100) else 0
    val name get() = item.series.ifEmpty { item.title }
}

/** What was watched, when, and where it stopped. Use it from the main thread. */
object History {
    val changed = MutableLiveData<Unit>()

    private const val MAX_ENTRIES = 500
    private const val MIN_RESUME_MS = 10_000L
    private lateinit var app: Context
    private val prefs by lazy { app.getSharedPreferences("watch_history", Context.MODE_PRIVATE) }
    private val writer = Executors.newSingleThreadExecutor()
    private val entries = HashMap<String, HistoryEntry>()

    fun init(context: Context) {
        app = context.applicationContext
        val saved = JSONArray(prefs.getString("entries", "[]"))
        for (i in 0 until saved.length()) {
            val o = saved.getJSONObject(i)
            val item = PlayerQueue.Item(
                o.getString("title"), o.getString("subtitle"), o.getString("image"),
                o.getString("url"), 0, o.getString("series"), o.optString("seriesId")
            )
            val key = o.getString("key")
            entries[key] = HistoryEntry(
                key, Kind.valueOf(o.getString("kind")), item, o.getLong("playlist"),
                o.getLong("position"), o.getLong("duration"), o.getLong("watched")
            )
        }
    }

    /** Newest first. */
    fun all(): List<HistoryEntry> = entries.values.sortedByDescending { it.watchedAt }

    fun get(key: String): HistoryEntry? = entries[key]

    private fun find(url: String): HistoryEntry? = entries[Downloads.historyKey(url)]

    fun unfinished(playlistId: Long): List<HistoryEntry> = all().filter {
        it.playlistId == playlistId && it.kind != Kind.LIVE && !it.finished && it.position >= MIN_RESUME_MS
    }

    fun record(item: PlayerQueue.Item, kind: Kind, playlistId: Long, position: Long, duration: Long) {
        val key = Downloads.historyKey(item.url)
        val old = entries[key]
        // Playing the downloaded file must not replace the online details
        val keep = old != null && !item.url.startsWith("http")
        entries[key] = HistoryEntry(
            key, if (keep) old!!.kind else kind, if (keep) old!!.item else item,
            if (keep) old!!.playlistId else playlistId, position, duration, System.currentTimeMillis()
        )
        if (entries.size > MAX_ENTRIES) entries.values.minByOrNull { it.watchedAt }?.let { entries.remove(it.key) }
        save()
    }

    fun resumePosition(url: String): Long =
        find(url)?.takeIf { !it.finished && it.position >= MIN_RESUME_MS }?.position ?: 0

    fun percent(url: String): Int = find(url)?.percent ?: 0

    /** Where playback stopped, or an empty string when it was never watched. */
    fun progressText(url: String): String = find(url)?.let { progressText(it) }.orEmpty()

    fun progressText(entry: HistoryEntry): String = when {
        entry.kind == Kind.LIVE -> "Live TV"
        entry.finished -> "Watched"
        entry.duration > 0 -> "Stopped at ${clock(entry.position)} of ${clock(entry.duration)} (${entry.percent}%)"
        else -> "Stopped at ${clock(entry.position)}"
    }

    fun dateText(entry: HistoryEntry): String = DateUtils.formatDateTime(
        app, entry.watchedAt, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_ALL
    )

    fun play(context: Context, entry: HistoryEntry) {
        PlayerQueue.set(listOf(entry.item), 0, entry.kind == Kind.LIVE, entry.kind == Kind.SERIES)
        PlayerActivity.start(context, entry.playlistId)
    }

    fun remove(key: String) {
        entries.remove(key)
        save()
    }

    fun clear() {
        entries.clear()
        save()
    }

    private fun save() {
        val snapshot = entries.values.toList()
        writer.execute {
            val array = JSONArray()
            snapshot.forEach {
                array.put(
                    JSONObject().put("key", it.key).put("kind", it.kind.name).put("title", it.item.title)
                        .put("subtitle", it.item.subtitle).put("image", it.item.image.orEmpty())
                        .put("url", it.item.url).put("series", it.item.series).put("seriesId", it.item.seriesId)
                        .put("playlist", it.playlistId)
                        .put("position", it.position).put("duration", it.duration).put("watched", it.watchedAt)
                )
            }
            prefs.edit().putString("entries", array.toString()).apply()
        }
        changed.value = Unit
    }

    private fun clock(ms: Long): String = DateUtils.formatElapsedTime(ms / 1000)
}

