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
import org.json.JSONException
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

enum class DownloadState { QUEUED, RUNNING, FAILED }

class Download(
    val key: String, val title: String, val folder: String, fileName: String,
    val url: String, val agent: String
) {
    /** Numbered when the transfer starts if another item already has this name. */
    @Volatile var fileName = fileName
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
        val folders: Set<String> = emptySet(),
        val keys: Map<Uri, String?> = emptyMap()
    )

    /** Queue or progress changed. */
    val changed = MutableLiveData<Unit>()
    /** The folder's contents changed. */
    val libraryChanged = MutableLiveData<Unit>()
    val queue = CopyOnWriteArrayList<Download>()
    val files get() = library.files

    private lateinit var app: Context
    private val prefs by lazy { app.getSharedPreferences("downloads", Context.MODE_PRIVATE) }
    /** Used by earlier versions; the list now lives in the download folder. */
    private val privateList by lazy { app.getSharedPreferences("download_names", Context.MODE_PRIVATE) }
    private val namesLock = Any()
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
                    val storage = storage()
                    var all = storage?.files().orEmpty()
                    if (storage == null) Library()
                    else {
                        if (removeTags(storage, all)) all = storage.files()
                        tryUpdateList { importPrivateList(storage, all) }
                        index(all, owners(storage))
                    }
                } catch (e: Exception) { // Card removed or permission withdrawn
                    Log.w("Downloads", "Scan failed: ${e.javaClass.simpleName}")
                    Library()
                }
            }
            libraryChanged.postValue(Unit)
        }
    }

    /** Renames files saved by older versions, which had the ID in their name. */
    private fun removeTags(storage: Storage, all: List<Storage.Entry>): Boolean {
        val taken = all.map { pathOf(it.folder, it.name).lowercase() }.toMutableSet()
        val queued = queue.map { pathOf(it.folder, it.fileName).lowercase() }.toSet()
        var renamed = false
        for (file in all) {
            val part = if (file.name.endsWith(".part")) ".part" else ""
            val name = file.name.removeSuffix(".part")
            val tag = TAG.find(name) ?: continue
            if (name.substringAfterLast('.', "").lowercase() !in VIDEO_TYPES) continue
            if (pathOf(file.folder, name).lowercase() in queued) continue
            val plain = numbered(name.replace(" ${tag.value}", "")).first {
                val path = pathOf(file.folder, it).lowercase()
                path !in taken && "$path.part" !in taken
            }
            try {
                storage.rename(file.uri, plain + part)
            } catch (e: Exception) { // It keeps its old name and still works
                Log.w("Downloads", "Rename failed: ${e.javaClass.simpleName}")
                continue
            }
            taken.add(pathOf(file.folder, plain + part).lowercase())
            tryUpdateList { register(storage, mapOf(tag.groupValues[1] to pathOf(file.folder, plain))) }
            renamed = true
        }
        return renamed
    }

    /** Copies entries from the list an earlier version kept inside the app. */
    private fun importPrivateList(storage: Storage, all: List<Storage.Entry>) {
        if (privateList.all.isEmpty()) return
        val present = all.map { pathOf(it.folder, it.name).lowercase() }.toSet()
        synchronized(namesLock) {
            val own = ownList(storage)
            val moved = privateList.all.filter { (key, path) ->
                key !in own && (path as String).lowercase() in present
            }.mapValues { it.value as String }
            if (moved.isNotEmpty()) register(storage, moved)
        }
    }

    /** A folder that can't take the list still shows its videos. */
    private fun tryUpdateList(update: () -> Unit) {
        try {
            update()
        } catch (e: Exception) {
            Log.w("Downloads", "List update failed: ${e.javaClass.simpleName}")
        }
    }

    private fun pathOf(folder: String, name: String) = "$folder/$name".trim('/')

    private fun numbered(name: String): Sequence<String> = sequence {
        yield(name)
        var number = 2
        while (true) yield("${name.substringBeforeLast('.')} (${number++}).${name.substringAfterLast('.')}")
    }

    private fun listName(): String {
        val device = prefs.getString("device", null)
            ?: UUID.randomUUID().toString().take(8).also { prefs.edit().putString("device", it).apply() }
        return "streamnator-$device.json"
    }

    /** One list file: key to "folder/name". */
    private fun parseList(storage: Storage, file: Storage.Entry): Map<String, String> {
        val items = JSONObject(storage.readText(file.uri)).getJSONObject("items")
        return items.keys().asSequence().associateWith { items.getString(it) }
    }

    private fun ownList(storage: Storage): Map<String, String> {
        val name = listName()
        val file = storage.rootFiles().find { it.name == name } ?: return emptyMap()
        return try {
            parseList(storage, file)
        } catch (e: JSONException) {
            emptyMap()
        }
    }

    /**
     * Every device writes its own list in the download folder and reads all of them.
     * Returns lower-case path to key; this device's entries win.
     */
    private fun owners(storage: Storage): Map<String, String> {
        val name = listName()
        val owners = HashMap<String, String>()
        storage.rootFiles().filter { it.name != name && LIST_NAME.matches(it.name) }
            .sortedBy { it.name }
            .forEach { file ->
                try {
                    parseList(storage, file).forEach { (key, path) -> owners[path.lowercase()] = key }
                } catch (e: Exception) { // Another device's list may be half copied
                    Log.w("Downloads", "List skipped: ${e.javaClass.simpleName}")
                }
            }
        ownList(storage).forEach { (key, path) -> owners[path.lowercase()] = key }
        return owners
    }

    private fun register(storage: Storage, entries: Map<String, String>) {
        synchronized(namesLock) {
            val paths = entries.values.map { it.lowercase() }.toSet()
            val items = JSONObject()
            ownList(storage).filterValues { it.lowercase() !in paths }.forEach { (key, path) -> items.put(key, path) }
            entries.forEach { (key, path) -> items.put(key, path) }
            storage.writeText(listName(), JSONObject().put("items", items).toString(2))
        }
    }

    /** Reserves a file name for [item], numbering it if another item owns it. */
    fun claim(storage: Storage, item: Download) {
        synchronized(namesLock) {
            fun inUse(name: String) =
                storage.find(item.folder, name) != null || storage.find(item.folder, "$name.part") != null

            val owners = owners(storage)
            val previous = owners.filterValues { it == item.key }.keys
                .filter { it.substringBeforeLast('/') == item.folder.lowercase() }
            // Paths are lower-cased in the map, so compare the candidates the same way
            numbered(item.fileName).take(100)
                .find { pathOf(item.folder, it).lowercase() in previous && inUse(it) }
                ?.let {
                    item.fileName = it
                    return
                }
            item.fileName = numbered(item.fileName).first {
                val owner = owners[pathOf(item.folder, it).lowercase()]
                owner == null || owner == item.key || !inUse(it)
            }
            register(storage, mapOf(item.key to pathOf(item.folder, item.fileName)))
        }
    }

    /** Records files with no known item, such as ones copied from another device. */
    fun adopt(items: List<Download>) {
        scope.launch {
            try {
                val storage = storage() ?: return@launch
                val owners = owners(storage)
                val present = files.map { pathOf(it.folder, it.name).lowercase() }.toSet()
                val found = items.filter {
                    val path = pathOf(it.folder, it.fileName).lowercase()
                    it.key !in library.byKey && path !in owners && path in present
                }.associate { it.key to pathOf(it.folder, it.fileName) }
                if (found.isEmpty()) return@launch
                register(storage, found)
                scan()
            } catch (e: Exception) {
                Log.w("Downloads", "List update failed: ${e.javaClass.simpleName}")
            }
        }
    }

    private fun index(all: List<Storage.Entry>, owners: Map<String, String>): Library {
        val videos = all.filter { it.name.substringAfterLast('.', "").lowercase() in VIDEO_TYPES }
            .sortedWith(compareBy({ it.folder }, { sortName(it.name) }))
        val keys = videos.associate {
            it.uri to (TAG.find(it.name)?.groupValues?.get(1) ?: owners[pathOf(it.folder, it.name).lowercase()])
        }
        val keyed = videos.mapNotNull { file -> keys[file.uri]?.let { it to file } }.toMap()
        val named = videos.filter { keys[it.uri] == null }
            .associateBy { Title.normalize(it.name.substringBeforeLast('.')) }
        return Library(videos, keyed, named, videos.map { it.folder }.toSet(), keys)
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
        else library.keys[Uri.parse(url)] ?: url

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
        return Download(key, title, folder, "${clean(title)}.$type", url, agent)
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
            // A download that never started must not remove another item's partial file
            if (owners(storage)[pathOf(item.folder, item.fileName).lowercase()] != item.key &&
                !item.fileName.contains("[${item.key}]")
            ) return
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
    private val LIST_NAME = Regex("streamnator-[0-9a-f]+\\.json")
    private val VIDEO_TYPES = setOf("mkv", "mp4", "avi", "ts", "m4v", "mov", "webm", "mpg", "mpeg", "flv", "wmv", "3gp")
}

