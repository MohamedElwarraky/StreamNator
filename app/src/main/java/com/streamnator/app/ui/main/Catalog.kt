package com.streamnator.app.ui.main

import android.content.Context
import android.util.Base64
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.streamnator.app.data.db.AppDatabase
import com.streamnator.app.data.db.ChannelEntity
import com.streamnator.app.data.db.PlaylistEntity
import com.streamnator.app.data.network.ApiClient
import com.streamnator.app.data.repository.EpgRepository
import com.streamnator.app.domain.model.EpgProgram
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

enum class Kind { LIVE, MOVIE, SERIES }

/** One card. Entries stored in the channels table have a [channelId] and a [url]. */
class Title(
    val kind: Kind,
    val id: String,
    val name: String,
    val image: String?,
    val categoryId: String = "",
    val extension: String = "",
    val url: String? = null,
    val channelId: Long = 0,
    val epgId: String = "",
    val added: Long = 0,
    val rating: Float = 0f
) {
    val key = "$kind:$id"
    val searchKey = normalize(name)

    companion object {
        /** Lower case, with the Arabic letter variants people type interchangeably merged. */
        fun normalize(text: String): String = buildString(text.length) {
            for (c in text) append(
                when (c) {
                    'أ', 'إ', 'آ' -> 'ا'
                    'ة' -> 'ه'
                    'ى' -> 'ي'
                    else -> c.lowercaseChar()
                }
            )
        }.trim()

        fun from(channel: ChannelEntity, xtream: Boolean): Title {
            val path = channel.url.substringBefore('?').lowercase()
            val kind = when {
                xtream -> Kind.LIVE
                "/series/" in path -> Kind.SERIES
                "/movie/" in path || VIDEO_FILES.any { path.endsWith(it) } -> Kind.MOVIE
                else -> Kind.LIVE
            }
            return Title(
                kind, channel.id.toString(), channel.name, channel.tvgLogo,
                categoryId = channel.groupTitle, url = channel.url, channelId = channel.id,
                epgId = channel.tvgId.ifEmpty { channel.tvgName }
            )
        }

        private val VIDEO_FILES = listOf(".mkv", ".mp4", ".avi")
    }
}

/** A category row. [items] is null when its content is loaded on demand. */
class Row(
    val id: String,
    val name: String,
    val kind: Kind,
    val categoryId: String = "",
    val items: List<Title>? = null
)

class Episode(val title: String, val subtitle: String, val image: String?, val url: String)
class Season(val name: String, val episodes: List<Episode>)
class MovieInfo(
    val plot: String = "", val cast: String = "", val director: String = "", val genre: String = "",
    val meta: String = "", val categoryId: String = ""
)
class SeriesInfo(val plot: String, val meta: String, val backdrop: String?, val seasons: List<Season>)

/** Reads one playlist's movies, series and programme data. */
class Catalog(private val context: Context, db: AppDatabase, val playlist: PlaylistEntity) {
    val isXtream = playlist.type == "xtream" && !playlist.xtreamHost.isNullOrBlank()

    private val host = playlist.xtreamHost.orEmpty().trimEnd('/')
    private val user = playlist.xtreamUser.orEmpty()
    private val pass = playlist.xtreamPass.orEmpty()
    val agent = playlist.userAgent ?: "StreamNator/1.0"
    private val client by lazy { ApiClient.createOkHttpClient(agent) }
    private val api by lazy { ApiClient.createXtreamApi(host, agent) }
    private val epgRepository = EpgRepository(db, context)
    private val epgSources = db.epgSourceDao()

    private val categoryLimit = Semaphore(3)
    private val epgLimit = Semaphore(3)
    private val indexes = ConcurrentHashMap<Kind, Map<String, List<Title>>>()
    private val nowPlaying = ConcurrentHashMap<String, Pair<Long, String>>()
    private val guideLock = Mutex()
    private var guide: Map<String, List<EpgProgram>>? = null

    suspend fun categories(kind: Kind): List<Row> {
        val result = if (kind == Kind.SERIES) api.getSeriesCategories(user, pass)
        else api.getVodCategories(user, pass)
        return result.map { Row("$kind:${it.categoryId}", it.categoryName, kind, it.categoryId) }
    }

    suspend fun category(row: Row): List<Title> =
        indexes[row.kind]?.let { it[row.categoryId].orEmpty() }
            ?: categoryLimit.withPermit { withContext(Dispatchers.IO) { fetch(row.kind, row.categoryId) } }

    /** Every title of a kind, from a disk copy when it is recent enough. */
    suspend fun index(kind: Kind): List<Title> = withContext(Dispatchers.IO) {
        val file = cacheFile(kind)
        val fresh = System.currentTimeMillis() - file.lastModified() < CACHE_MS
        val titles = (if (fresh) readCache(file, kind) else null)
            ?: fetch(kind, null).also { if (it.isNotEmpty()) writeCache(file, it) }
        if (titles.isNotEmpty()) indexes[kind] = titles.groupBy { it.categoryId }
        titles
    }

    fun clearCache() {
        indexes.clear()
        nowPlaying.clear()
        cacheFile(Kind.MOVIE).delete()
        cacheFile(Kind.SERIES).delete()
    }

    fun streamUrl(title: Title): String = title.url ?: vodUrl("movie", title.id, title.extension)

    /** Current programme, or an empty string when the provider has none. */
    suspend fun programme(title: Title): String {
        nowPlaying[title.key]?.let { (time, name) ->
            if (System.currentTimeMillis() - time < EPG_MS) return name
        }
        val name = if (isXtream) epgLimit.withPermit {
            withContext(Dispatchers.IO) { shortEpg(title.url.orEmpty().substringAfterLast('/')) }
        } else {
            val now = System.currentTimeMillis()
            guide()[title.epgId]?.find { now in it.startTime..it.endTime }?.title.orEmpty()
        }
        nowPlaying[title.key] = System.currentTimeMillis() to name
        return name
    }

    private fun shortEpg(streamId: String): String {
        val root = request("get_short_epg", "stream_id" to streamId, "limit" to "1").use {
            JsonParser.parseReader(it.body!!.charStream())
        }
        val first = root.takeIf { it.isJsonObject }?.asJsonObject?.get("epg_listings")
            ?.takeIf { it.isJsonArray }?.asJsonArray?.firstOrNull()?.takeIf { it.isJsonObject }
        val encoded = first?.asJsonObject?.text("title") ?: return ""
        return try {
            String(Base64.decode(encoded, Base64.DEFAULT), Charsets.UTF_8).trim()
        } catch (_: IllegalArgumentException) {
            encoded
        }
    }

    private suspend fun guide(): Map<String, List<EpgProgram>> = guideLock.withLock {
        guide ?: withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            epgSources.getAllNow().flatMap { source ->
                try {
                    epgRepository.fetchEpg(source)
                        .filter { it.endTime >= now && it.startTime < now + GUIDE_MS }
                } catch (_: IOException) {
                    emptyList()
                }
            }.groupBy { it.channelId }
        }.also { guide = it }
    }

    /** Details of a movie; M3U playlists do not have any. */
    suspend fun movie(title: Title): MovieInfo {
        if (!isXtream || title.channelId > 0) return MovieInfo()
        val root = withContext(Dispatchers.IO) {
            request("get_vod_info", "vod_id" to title.id).use { JsonParser.parseReader(it.body!!.charStream()) }
        }
        val response = root.takeIf { it.isJsonObject }?.asJsonObject ?: return MovieInfo()
        // Servers send an empty array instead of an object when there are no details
        val info = response.get("info")?.takeIf { it.isJsonObject }?.asJsonObject ?: JsonObject()
        val data = response.get("movie_data")?.takeIf { it.isJsonObject }?.asJsonObject
        fun first(vararg keys: String) = keys.firstNotNullOfOrNull { info.text(it) }?.trim()
        val rating = first("rating")?.takeIf { (it.toFloatOrNull() ?: 0f) > 0f }?.let { "\u2605 $it" }
        val released = first("releasedate", "releaseDate", "release_date")
        return MovieInfo(
            first("plot", "description").orEmpty(), first("cast", "actors").orEmpty(),
            first("director").orEmpty(), first("genre").orEmpty(),
            listOfNotNull(rating, released, first("duration"), first("country")).joinToString("  \u2022  "),
            data?.text("category_id").orEmpty()
        )
    }

    suspend fun series(id: String): SeriesInfo {
        val response = api.getSeriesInfo(user, pass, seriesId = id.toInt())
        return withContext(Dispatchers.Default) { parseSeries(response) }
    }

    /** Parsed by hand: servers return episodes as an object or an array. */
    private fun parseSeries(response: JsonObject): SeriesInfo {
        val info = response.get("info")?.takeIf { it.isJsonObject }?.asJsonObject ?: JsonObject()
        val cover = info.text("cover")
        val root = response.get("episodes")
        val groups = when {
            root == null -> emptyList()
            root.isJsonObject -> root.asJsonObject.entrySet().map { it.key to it.value }
            root.isJsonArray -> root.asJsonArray.map { "1" to it }
            else -> emptyList()
        }
        val seasons = groups
            .flatMap { (key, value) ->
                (if (value.isJsonArray) value.asJsonArray.toList() else listOf(value))
                    .filter { it.isJsonObject }
                    .map { (it.asJsonObject.text("season") ?: key) to it.asJsonObject }
            }
            .groupBy({ it.first }, { it.second }).toList()
            .sortedBy { it.first.toIntOrNull() ?: Int.MAX_VALUE }
            .map { (season, entries) ->
                Season("Season $season", entries
                    .sortedBy { it.text("episode_num")?.toIntOrNull() ?: Int.MAX_VALUE }
                    .mapNotNull { episode(it, season, cover) })
            }
        val backdrop = info.get("backdrop_path")?.let {
            if (it.isJsonArray) it.asJsonArray.firstOrNull()?.takeIf { e -> e.isJsonPrimitive }?.asString
            else info.text("backdrop_path")
        }
        val rating = info.text("rating")?.takeIf { (it.toFloatOrNull() ?: 0f) > 0f }?.let { "★ $it" }
        val year = (info.text("releaseDate") ?: info.text("release_date"))?.take(4)
        return SeriesInfo(
            info.text("plot").orEmpty(),
            listOfNotNull(rating, year, info.text("genre")).joinToString("  •  "),
            backdrop?.takeIf { it.isNotBlank() } ?: cover, seasons
        )
    }

    private fun episode(json: JsonObject, season: String, cover: String?): Episode? {
        val id = json.text("id") ?: return null
        val number = json.text("episode_num").orEmpty()
        val info = json.get("info")?.takeIf { it.isJsonObject }?.asJsonObject
        return Episode(
            json.text("title") ?: "Episode $number",
            listOfNotNull("S$season E$number", info?.text("duration")).joinToString("  •  "),
            info?.text("movie_image") ?: cover,
            vodUrl("series", id, json.text("container_extension").orEmpty())
        )
    }

    private fun vodUrl(type: String, id: String, extension: String) =
        "$host/$type/$user/$pass/$id.${extension.ifEmpty { "mp4" }}"

    private fun request(action: String, vararg params: Pair<String, String>): Response {
        val url = "$host/player_api.php".toHttpUrl().newBuilder()
            .addQueryParameter("username", user).addQueryParameter("password", pass)
            .addQueryParameter("action", action)
            .apply { params.forEach { addQueryParameter(it.first, it.second) } }.build()
        val response = client.newCall(Request.Builder().url(url).build()).execute()
        if (!response.isSuccessful) {
            response.close()
            throw IOException("HTTP ${response.code}")
        }
        return response
    }

    /** Streams the response: the full lists are tens of megabytes. */
    private fun fetch(kind: Kind, categoryId: String?): List<Title> {
        val action = if (kind == Kind.SERIES) "get_series" else "get_vod_streams"
        val params = listOfNotNull(categoryId?.let { "category_id" to it }).toTypedArray()
        return request(action, *params).use { response ->
            val reader = JsonReader(response.body!!.charStream())
            reader.isLenient = true
            val titles = ArrayList<Title>()
            if (reader.peek() != JsonToken.BEGIN_ARRAY) return emptyList()
            reader.beginArray()
            while (reader.hasNext()) readTitle(reader, kind)?.let { titles.add(it) }
            reader.endArray()
            titles
        }
    }

    private fun readTitle(reader: JsonReader, kind: Kind): Title? {
        var id = ""; var name = ""; var image = ""; var category = ""; var extension = ""
        var added = 0L; var rating = 0f
        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "stream_id", "series_id" -> id = reader.text()
                "name" -> name = reader.text()
                "stream_icon", "cover" -> image = reader.text()
                "category_id" -> category = reader.text()
                "container_extension" -> extension = reader.text()
                "added", "last_modified" -> added = reader.text().toLongOrNull() ?: 0
                "rating" -> rating = reader.text().toFloatOrNull() ?: 0f
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        return if (id.isEmpty()) null else Title(
            kind, id, name, image, category, extension, added = added, rating = rating
        )
    }

    private fun JsonReader.text(): String = when (peek()) {
        JsonToken.STRING, JsonToken.NUMBER -> nextString()
        else -> { skipValue(); "" }
    }

    private fun JsonObject.text(key: String): String? =
        get(key)?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.isNotBlank() }

    private fun cacheFile(kind: Kind) = File(context.cacheDir, "catalog2_${playlist.id}_$kind.bin")

    private fun writeCache(file: File, titles: List<Title>) {
        val temp = File(file.path + ".tmp")
        try {
            DataOutputStream(temp.outputStream().buffered()).use { out ->
                out.writeInt(titles.size)
                for (t in titles) {
                    out.writeUTF(t.id); out.writeUTF(t.name); out.writeUTF(t.image.orEmpty())
                    out.writeUTF(t.categoryId); out.writeUTF(t.extension)
                    out.writeLong(t.added); out.writeFloat(t.rating)
                }
            }
            temp.renameTo(file)
        } catch (_: IOException) {
            temp.delete() // The cache is optional
        }
    }

    private fun readCache(file: File, kind: Kind): List<Title>? = try {
        DataInputStream(file.inputStream().buffered()).use { input ->
            List(input.readInt()) {
                Title(
                    kind, input.readUTF(), input.readUTF(), input.readUTF(), input.readUTF(), input.readUTF(),
                    added = input.readLong(), rating = input.readFloat()
                )
            }
        }
    } catch (_: IOException) {
        null
    }

    private companion object {
        const val CACHE_MS = 12 * 60 * 60 * 1000L
        const val EPG_MS = 10 * 60 * 1000L
        const val GUIDE_MS = 6 * 60 * 60 * 1000L
    }
}
