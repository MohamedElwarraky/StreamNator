package com.streamnator.app.sync

import android.content.Context
import android.text.format.DateFormat
import android.util.AtomicFile
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.asFlow
import com.google.gson.JsonObject
import com.streamnator.app.StreamNatorApp
import com.streamnator.app.data.db.ChannelEntity
import com.streamnator.app.data.db.FavoriteEntity
import com.streamnator.app.data.db.PlaylistEntity
import com.streamnator.app.download.Downloads
import com.streamnator.app.history.History
import com.streamnator.app.history.HistoryEntry
import com.streamnator.app.ui.main.Kind
import com.streamnator.app.ui.player.PlayerQueue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID

/** Keeps watch history and favorites the same on every device. Use it from the main thread. */
object Sync {
    const val DEFAULT_URL = "https://app.koofr.net/dav/Koofr"

    val status = MutableLiveData<String>()
    /** Movie or series favorites were changed by another device. */
    val favoritesChanged = MutableLiveData<Unit>()

    private lateinit var app: StreamNatorApp
    private val prefs by lazy { app.getSharedPreferences("sync", Context.MODE_PRIVATE) }
    private val favoritePrefs by lazy { app.getSharedPreferences("vod_favorites", Context.MODE_PRIVATE) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null
    private var again = false

    val url: String get() = prefs.getString("url", null) ?: DEFAULT_URL
    val user: String get() = prefs.getString("user", null).orEmpty()
    val password: String get() = prefs.getString("password", null).orEmpty()
    private val device: String
        get() = prefs.getString("device", null) ?: UUID.randomUUID().toString().replace("-", "").take(12)
            .also { prefs.edit().putString("device", it).apply() }

    fun init(application: StreamNatorApp) {
        app = application
    }

    fun save(url: String, user: String, password: String) {
        prefs.edit()
            .putString("url", url.trim().ifEmpty { DEFAULT_URL })
            .putString("user", user.trim())
            .putString("password", password.trim())
            .apply()
        if (user.isBlank() || password.isBlank()) status.value = "Sync is off" else request()
    }

    /** Syncs now, or once more after the sync that is running. */
    fun request() {
        if (user.isEmpty() || password.isEmpty()) return
        if (job?.isActive == true) {
            again = true
            return
        }
        job = scope.launch {
            do {
                again = false
                run()
            } while (again)
        }
    }

    /** Remembers that the user removed a favorite, so that it is removed on the other devices too. */
    fun favoriteToggled(playlistId: Long, key: String, on: Boolean) {
        val removed = prefs.getStringSet("removed", emptySet()).orEmpty().toMutableSet()
        if (on) removed.remove("$playlistId|$key") else removed.add("$playlistId|$key")
        prefs.edit().putStringSet("removed", removed).apply()
    }

    fun liveKey(url: String): String? = streamId(url)?.let { "live:$it" }

    private fun streamId(url: String): String? = url.substringBefore('?').substringAfterLast('/')
        .substringBeforeLast('.').takeIf { id -> id.isNotEmpty() && id.all { it.isDigit() } }

    private suspend fun run() {
        status.value = "Syncing…"
        try {
            val active = app.prefs.getActivePlaylistId()
            val accounts = app.database.playlistDao().getAllNow()
                .filter { it.type == "xtream" && !it.xtreamHost.isNullOrBlank() }
                .groupBy { SyncState.accountKey(it.xtreamHost!!.trimEnd('/'), it.xtreamUser.orEmpty()) }
            if (accounts.isEmpty() || accounts.keys.all { it == null }) {
                status.value = "Sync needs a valid Xtream account"
                return
            }
            var error = ""
            for ((account, playlists) in accounts) {
                if (account == null) continue
                val main = playlists.find { it.id == active } ?: playlists.first()
                try {
                    syncAccount(account, main, playlists.map { it.id }.toSet())
                } catch (e: SyncException) {
                    error = e.message.orEmpty()
                }
            }
            status.value = error.ifEmpty {
                "Last synced at " + DateFormat.getTimeFormat(app).format(System.currentTimeMillis())
            }
        } catch (e: IOException) {
            status.value = "Sync failed: could not update the local files"
        } catch (e: RuntimeException) {
            // The type only: messages can include URLs
            status.value = "Sync failed (${e.javaClass.simpleName})"
        }
    }

    private suspend fun syncAccount(account: String, playlist: PlaylistEntity, ids: Set<Long>) {
        val folder = WebDav(url, user, password, account, device)
        var remote = emptyList<JsonObject>()
        var failure: SyncException? = null
        try {
            remote = withContext(Dispatchers.IO) { folder.download() }
        } catch (e: SyncException) {
            failure = e // Local changes are still noted, so that they keep their time
        }

        val favoriteDao = app.database.favoriteDao()
        val channels = app.database.channelDao().getByPlaylist(playlist.id).asFlow().first()
            .mapNotNull { channel -> liveKey(channel.url)?.let { it to channel } }.toMap()
        val starred = favoriteDao.getFavoritesWithChannels(playlist.id).asFlow().first()
            .mapNotNull { channel -> liveKey(channel.url)?.let { it to channel } }.toMap()

        val allIds = app.database.playlistDao().getAllNow().map { it.id }.toSet()
        // No suspension until the history is saved, so nothing can change in between
        val file = AtomicFile(File(app.filesDir, "sync_state.$account.json"))
        val saved = try {
            file.openRead().bufferedReader().use { it.readText() }
        } catch (_: java.io.FileNotFoundException) {
            null
        }
        val state = SyncState.load(saved)
        val entries = History.all()
        // Entries of a playlist that was removed and added again still count as present
        val synced = SyncState.held(state, false)
        val local = entries.filter { it.playlistId in ids || it.playlistId !in allIds }
            .mapNotNull { entry -> record(entry)?.let { (key, value) -> Triple(key, value, entry) } }
            .filter { (key, _, entry) -> entry.playlistId in ids || key in synced }
        val history = LinkedHashMap<String, JsonObject>()
        local.forEach { history.putIfAbsent(it.first, it.second) } // Newest first
        val vod = readVod(playlist.id)
        val favorites = HashMap<String, JsonObject>()
        vod.forEach { (key, value) ->
            favorites[key] = JsonObject().apply {
                addProperty("name", value.optString("name"))
                addProperty("image", value.optString("image"))
                addProperty("ext", value.optString("ext"))
            }
        }
        starred.forEach { (key, channel) ->
            favorites[key] = JsonObject().apply {
                addProperty("name", channel.name)
                addProperty("image", channel.tvgLogo)
            }
        }
        val prefix = "${playlist.id}|"
        val pending = prefs.getStringSet("removed", emptySet()).orEmpty()
            .filter { it.startsWith(prefix) }.map { it.removePrefix(prefix) }.toSet()
        val full = entries.size >= History.MAX_ENTRIES
        val oldest = entries.lastOrNull()?.watchedAt ?: 0L
        SyncState.noteLocal(state, history, favorites, pending, System.currentTimeMillis()) { time ->
            full && time <= oldest
        }
        remote.forEach { SyncState.merge(state, it) }

        SyncState.setHeld(state, false, saveHistory(state, playlist, ids, local, channels))
        val (held, add, remove) = saveFavorites(state, playlist.id, vod, channels, starred.keys)
        SyncState.setHeld(state, true, held)
        val output = file.startWrite()
        try {
            output.write(state.toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(output)
        } catch (e: IOException) {
            file.failWrite(output)
            throw e
        }
        // These removals are part of the saved state now. One made while the favorites
        // were being read is still listed in them, so it waits for the next sync.
        val applied = pending.filter { it !in favorites }.map { prefix + it }.toSet()
        val left = prefs.getStringSet("removed", emptySet()).orEmpty() - applied
        prefs.edit().putStringSet("removed", left).apply()

        remove.forEach { favoriteDao.delete(it.id, playlist.id) }
        add.forEach { favoriteDao.insert(FavoriteEntity(channelId = it.id, playlistId = playlist.id)) }

        failure?.let { throw it }
        val data = SyncState.shared(state).deepCopy()
        withContext(Dispatchers.IO) { folder.upload(data) }
    }

    /** One history entry in the shared format, without its credentialed URL. */
    internal fun record(entry: HistoryEntry): Pair<String, JsonObject>? {
        val item = entry.item
        if (!item.url.startsWith("http")) return null
        val id = streamId(item.url) ?: return null
        val record = JsonObject()
        record.addProperty("t", entry.watchedAt)
        fun put(key: String, value: String?) {
            if (!value.isNullOrEmpty()) record.addProperty(key, value)
        }
        put("title", item.title)
        put("subtitle", item.subtitle)
        put("image", item.image)
        put("ext", item.url.substringBefore('?').substringAfterLast('/').substringAfter('.', ""))
        put("series", item.series)
        put("series_id", item.seriesId)
        put("provider_cat", item.providerCategoryId)
        if (item.finale) record.addProperty("finale", true)
        record.addProperty("position", entry.position)
        record.addProperty("duration", entry.duration)
        return "${entry.kind.name.lowercase()}:$id" to record
    }

    /** @return the shared keys this device now holds. */
    private fun saveHistory(
        state: JsonObject, playlist: PlaylistEntity, ids: Set<Long>,
        local: List<Triple<String, JsonObject, HistoryEntry>>, channels: Map<String, ChannelEntity>
    ): Set<String> {
        val existing = local.groupBy({ it.first }, { it.third })
        val host = playlist.xtreamHost!!.trimEnd('/')
        val login = "${playlist.xtreamUser.orEmpty()}/${playlist.xtreamPass.orEmpty()}"
        val put = ArrayList<Pair<String, HistoryEntry>>()
        val remove = HashSet<String>()
        for ((key, value) in SyncState.history(state).entrySet()) {
            val record = value.asJsonObject
            val old = existing[key].orEmpty()
            if (SyncState.deleted(record)) {
                old.forEach { remove.add(it.key) }
                continue
            }
            fun text(name: String) = record.get(name)?.asString.orEmpty()
            val kind = Kind.values().find { it.name == key.substringBefore(':').uppercase() } ?: continue
            val id = key.substringAfter(':')
            if (text("title").isEmpty() || id.isEmpty() || !id.all { it.isDigit() }) continue
            val ext = text("ext").filter { it.isLetterOrDigit() }.ifEmpty { "mp4" }
            // An entry of a removed playlist gets this one's address and login
            val current = old.find { it.playlistId in ids }
            val url = current?.item?.url ?: when (kind) {
                Kind.LIVE -> channels[key]?.url ?: "$host/$login/$id"
                Kind.MOVIE -> "$host/movie/$login/$id.$ext"
                Kind.SERIES -> "$host/series/$login/$id.$ext"
            }
            val season = text("season")
            val item = PlayerQueue.Item(
                text("title"), text("subtitle").ifEmpty { if (season.isEmpty()) "" else "S$season" },
                text("image"), url, 0, text("series"), text("series_id"),
                record.get("finale")?.asBoolean == true,
                text("provider_cat").ifEmpty { current?.item?.providerCategoryId.orEmpty() }
            )
            val entryKey = current?.key ?: Downloads.historyKey(url)
            old.filter { it.playlistId !in ids && it.key != entryKey }.forEach { remove.add(it.key) }
            put.add(key to HistoryEntry(
                entryKey, kind, item, current?.playlistId ?: playlist.id,
                record.get("position")?.asLong ?: 0L, record.get("duration")?.asLong ?: 0L,
                SyncState.time(record)
            ))
        }
        History.sync(put.map { it.second }, remove)
        // Only entries that will be read back as local history can later count as removed
        return put.filter { History.get(it.second.key)?.item?.url?.startsWith("http") == true }
            .map { it.first }.toSet()
    }

    private fun readVod(playlistId: Long): LinkedHashMap<String, JSONObject> {
        val array = JSONArray(favoritePrefs.getString(playlistId.toString(), "[]"))
        val result = LinkedHashMap<String, JSONObject>()
        for (i in 0 until array.length()) {
            val o = array.getJSONObject(i)
            result["${o.getString("kind").lowercase()}:${o.getString("id")}"] = o
        }
        return result
    }

    /** @return the keys this device holds, and the channels to add to and remove from favorites. */
    private fun saveFavorites(
        state: JsonObject, playlistId: Long, vod: LinkedHashMap<String, JSONObject>,
        channels: Map<String, ChannelEntity>, starred: Set<String>
    ): Triple<Set<String>, List<ChannelEntity>, List<ChannelEntity>> {
        val result = LinkedHashMap(vod)
        val held = HashSet<String>()
        val add = ArrayList<ChannelEntity>()
        val remove = ArrayList<ChannelEntity>()
        var changed = false
        for ((key, value) in SyncState.favorites(state).entrySet()) {
            val record = value.asJsonObject
            val on = SyncState.on(record)
            val kind = Kind.values().find { it.name == key.substringBefore(':').uppercase() } ?: continue
            if (kind == Kind.LIVE) {
                val channel = channels[key] ?: continue
                if (on) {
                    held.add(key)
                    if (key !in starred) add.add(channel)
                } else if (key in starred) remove.add(channel)
                continue
            }
            if (!on) {
                if (result.remove(key) != null) changed = true
                continue
            }
            if (key !in result) {
                val name = record.get("name")?.asString.orEmpty()
                if (name.isEmpty()) continue
                result[key] = JSONObject().put("kind", kind.name).put("id", key.substringAfter(':'))
                    .put("name", name).put("image", record.get("image")?.asString.orEmpty())
                    .put("ext", record.get("ext")?.asString.orEmpty())
                changed = true
            }
            held.add(key)
        }
        if (changed) {
            favoritePrefs.edit().putString(playlistId.toString(), JSONArray(result.values).toString()).apply()
            favoritesChanged.value = Unit
        }
        return Triple(held, add, remove)
    }
}
