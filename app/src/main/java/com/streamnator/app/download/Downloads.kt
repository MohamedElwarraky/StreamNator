package com.streamnator.app.download

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.text.format.DateUtils
import android.text.format.Formatter
import android.util.Log
import androidx.lifecycle.MutableLiveData
import com.streamnator.app.ui.main.Catalog
import com.streamnator.app.ui.main.Episode
import com.streamnator.app.ui.main.Kind
import com.streamnator.app.ui.main.Title
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList

enum class DownloadState { QUEUED, RUNNING, FAILED }

class Download(
    val key: String, val title: String, val folder: String, val fileName: String,
    val url: String, val agent: String
) {
    @Volatile var state = DownloadState.QUEUED
    @Volatile var done = 0L
    @Volatile var total = -1L
    @Volatile var error = ""
    @Volatile var cancelled = false
    val partName get() = "$fileName.part"

    /** Bytes per second, or negative until it has been measured. */
    @Volatile var speed = -1L
        private set
    @Volatile var startedAt = 0L
    private var sampleTime = 0L
    private var sampleBytes = 0L

    /** Call when [done] jumps, so that resumed bytes do not count as speed. */
    @Synchronized fun resetSpeed() {
        speed = -1
        sampleTime = SystemClock.elapsedRealtime()
        sampleBytes = done
    }

    /** Smoothed, because the speed of a single second varies a lot. */
    @Synchronized fun measureSpeed() {
        val now = SystemClock.elapsedRealtime()
        if (now <= sampleTime) return
        val current = (done - sampleBytes).coerceAtLeast(0) * 1000 / (now - sampleTime)
        speed = if (speed < 0) current else (speed * 2 + current) / 3
        sampleTime = now
        sampleBytes = done
    }
}

/** The download queue, and an index of the videos found in the download folder. */
object Downloads {
    private class Library(
        val files: List<Storage.Entry> = emptyList(),
        val byKey: Map<String, Storage.Entry> = emptyMap(),
        val byName: Map<String, Storage.Entry> = emptyMap(),
        val folders: Set<String> = emptySet()
    )

    /** Queue or progress changed. */
    val changed = MutableLiveData<Unit>()
    /** The folder's contents changed. */
    val libraryChanged = MutableLiveData<Unit>()
    val queue = CopyOnWriteArrayList<Download>()
    val files get() = library.files

    private lateinit var app: Context
    private val prefs by lazy { app.getSharedPreferences("downloads", Context.MODE_PRIVATE) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val scanLock = Mutex()
    @Volatile private var library = Library()

    var folder: Uri?
        get() = prefs.getString("folder", null)?.let { Uri.parse(it) }
        set(value) {
            prefs.edit().putString("folder", value.toString()).apply()
            library = Library()
            scan()
        }

    fun init(context: Context) {
        app = context.applicationContext
        val saved = JSONArray(prefs.getString("queue", "[]"))
        for (i in 0 until saved.length()) {
            val o = saved.getJSONObject(i)
            queue.add(
                Download(
                    o.getString("key"), o.getString("title"), o.getString("folder"),
                    o.getString("file"), o.getString("url"), o.getString("agent")
                ).apply { if (o.getBoolean("failed")) state = DownloadState.FAILED }
            )
        }
        scan()
    }

    fun storage(): Storage? = folder?.let { Storage(app, it) }

    fun scan() {
        scope.launch {
            scanLock.withLock {
                library = try {
                    index(storage()?.files().orEmpty())
                } catch (e: Exception) { // Card removed or permission withdrawn
                    Log.w("Downloads", "Scan failed: ${e.javaClass.simpleName}")
                    Library()
                }
            }
            libraryChanged.postValue(Unit)
        }
    }

    private fun index(all: List<Storage.Entry>): Library {
        val videos = all.filter { it.name.substringAfterLast('.', "").lowercase() in VIDEO_TYPES }
            .sortedWith(compareBy({ it.folder }, { sortName(it.name) }))
        val keyed = videos.mapNotNull { file -> TAG.find(file.name)?.let { it.groupValues[1] to file } }.toMap()
        val named = videos.filter { TAG.find(it.name) == null }
            .associateBy { Title.normalize(it.name.substringBeforeLast('.')) }
        return Library(videos, keyed, named, videos.map { it.folder }.toSet())
    }

    /** The downloaded copy. [movieTitle] also matches files that were not saved by this app. */
    fun find(url: String, movieTitle: String? = null): Uri? {
        if (!url.startsWith("http")) return null
        val current = library
        val file = current.byKey[keyOf(url)] ?: movieTitle?.let { current.byName[Title.normalize(clean(it))] }
        return file?.uri
    }

    fun fileAt(uri: Uri) = library.files.find { it.uri == uri }

    /** The same for a stream and its downloaded copy, so both share one watch position. */
    fun historyKey(url: String): String =
        if (url.startsWith("http")) keyOf(url)
        else fileAt(Uri.parse(url))?.let { TAG.find(it.name) }?.groupValues?.get(1) ?: url

    fun isDownloaded(title: Title, catalog: Catalog?): Boolean = when {
        title.kind == Kind.LIVE || catalog == null -> false
        title.kind == Kind.SERIES && title.url == null -> seriesFolder(title.name) in library.folders
        else -> find(catalog.streamUrl(title), title.name.takeIf { title.kind == Kind.MOVIE }) != null
    }

    fun queued(url: String): Download? = keyOf(url).let { key -> queue.find { it.key == key } }

    fun statusOf(item: Download): String = when (item.state) {
        DownloadState.QUEUED -> "\u2026"
        DownloadState.FAILED -> "!"
        DownloadState.RUNNING -> if (item.total > 0) "${item.done * 100 / item.total}%"
        else "${item.done / 1_048_576} MB"
    }

    /** Transferred and total size. */
    fun sizeText(item: Download): String {
        val done = Formatter.formatShortFileSize(app, item.done)
        return if (item.total > 0) "$done of ${Formatter.formatShortFileSize(app, item.total)} (${statusOf(item)})"
        else "$done of unknown size"
    }

    fun speedText(item: Download): String {
        val speed = item.speed
        if (speed < 0) return "Calculating speed..."
        val rate = "${Formatter.formatShortFileSize(app, speed)}/s"
        if (item.total <= 0 || speed == 0L) return "$rate  -  time left unknown"
        val left = (item.total - item.done).coerceAtLeast(0) / speed
        return "$rate  -  ${DateUtils.formatElapsedTime(left)} left"
    }

    fun detailOf(item: Download): String = when (item.state) {
        DownloadState.QUEUED -> "Waiting"
        DownloadState.FAILED -> item.error.ifEmpty { "The download failed" }
        DownloadState.RUNNING -> {
            val elapsed = (SystemClock.elapsedRealtime() - item.startedAt) / 1000
            "${sizeText(item)}\n${speedText(item)}  -  ${DateUtils.formatElapsedTime(elapsed)} elapsed"
        }
    }

    fun status(url: String): String =
        queued(url)?.let { statusOf(it) } ?: if (find(url) != null) "\u2713" else "\u2193"

    /** Pads numbers so that episode 2 comes before episode 10. */
    fun sortName(name: String): String =
        Title.normalize(name).replace(Regex("[0-9]+")) { it.value.padStart(8, '0') }

    fun displayName(file: Storage.Entry) = file.name.substringBeforeLast('.').replace(TAG, "").trim()

    /** Null when the title is a live playlist, which has no single file to save. */
    fun of(title: Title, catalog: Catalog): Download? = create(
        catalog.streamUrl(title), title.name, if (title.kind == Kind.MOVIE) "Movies" else "Series", catalog.agent
    )

    fun of(episode: Episode, series: String, catalog: Catalog): Download? = create(
        episode.url, "${episode.subtitle.substringBefore("  ")} - ${episode.title}", seriesFolder(series), catalog.agent
    )

    private fun create(url: String, title: String, folder: String, agent: String): Download? {
        val extension = url.substringBefore('?').substringAfterLast('/').substringAfterLast('.', "mp4").lowercase()
        if (extension == "m3u8" || !url.startsWith("http")) return null
        val key = keyOf(url)
        val type = if (extension in VIDEO_TYPES) extension else "mp4"
        return Download(key, title, folder, "${clean(title)} [$key].$type", url, agent)
    }

    /** @return how many were added; downloaded and queued ones are skipped. */
    fun add(items: List<Download>): Int {
        val known = queue.map { it.key }.toMutableSet()
        val added = items.filter { it.key !in library.byKey && known.add(it.key) }
        queue.addAll(added)
        queueChanged()
        resume()
        return added.size
    }

    fun retry(item: Download) {
        item.error = ""
        item.state = DownloadState.QUEUED
        queueChanged()
        resume()
    }

    fun cancel(item: Download) {
        item.cancelled = true
        queue.remove(item)
        queueChanged()
        if (item.state == DownloadState.RUNNING) DownloadService.stopTransfer(item) // It removes the partial file
        else scope.launch { deletePart(item) }
    }

    fun deletePart(item: Download) {
        try {
            val storage = storage() ?: return
            storage.find(item.folder, item.partName)?.let { storage.delete(it.uri) }
        } catch (e: Exception) {
            Log.w("Downloads", "Cleanup failed: ${e.javaClass.simpleName}")
        }
    }

    fun delete(uri: Uri) {
        scope.launch {
            try {
                storage()?.delete(uri)
            } catch (e: Exception) {
                Log.w("Downloads", "Delete failed: ${e.javaClass.simpleName}")
            }
            scan()
        }
    }

    /** Must be called while the app is visible. */
    fun resume() {
        if (next() != null) app.startForegroundService(Intent(app, DownloadService::class.java))
    }

    fun next(): Download? = queue.find { it.state == DownloadState.QUEUED }

    fun finished(item: Download) {
        queue.remove(item)
        queueChanged()
        scan()
    }

    fun queueChanged() {
        val array = JSONArray()
        queue.forEach {
            array.put(
                JSONObject().put("key", it.key).put("title", it.title).put("folder", it.folder)
                    .put("file", it.fileName).put("url", it.url).put("agent", it.agent)
                    .put("failed", it.state == DownloadState.FAILED)
            )
        }
        prefs.edit().putString("queue", array.toString()).apply()
        changed.postValue(Unit)
    }

    private fun seriesFolder(name: String) = "Series/${clean(name)}"

    /** Stable per server, and stored in the file name so a rescan recognises the file. */
    private fun keyOf(url: String): String {
        val plain = url.substringBefore('?')
        val match = XTREAM.find(plain) ?: return "url-" + Integer.toHexString(plain.hashCode())
        val (server, kind, id) = match.destructured
        return "$kind-$id-" + Integer.toHexString(server.lowercase().hashCode())
    }

    private fun clean(name: String): String =
        name.map { if (it in "\\/:*?\"<>|[]" || it.isISOControl()) ' ' else it }.joinToString("")
            .replace(Regex("\\s+"), " ").take(80).trim(' ', '.').ifEmpty { "Untitled" }

    private val XTREAM = Regex("^https?://([^/]+)/(?:.*/)?(movie|series)/[^/]+/[^/]+/(\\d+)(?:\\.\\w+)?$")
    private val TAG = Regex("\\[((?:movie|series|url)-[0-9a-f-]+)]")
    private val VIDEO_TYPES = setOf("mkv", "mp4", "avi", "ts", "m4v", "mov", "webm", "mpg", "mpeg", "flv", "wmv", "3gp")
}

