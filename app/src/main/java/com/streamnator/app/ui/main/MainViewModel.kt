package com.streamnator.app.ui.main

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.asFlow
import androidx.lifecycle.viewModelScope
import com.streamnator.app.StreamNatorApp
import com.streamnator.app.data.db.PlaylistEntity
import com.streamnator.app.data.repository.ChannelRepository
import com.streamnator.app.data.repository.PlaylistRepository
import com.streamnator.app.history.History
import com.streamnator.app.parental.ParentalCatalog
import com.streamnator.app.parental.ParentalSession
import com.streamnator.app.sync.Sync
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

enum class Tab(val label: String) {
    ALL("All"), LIVE("Live TV"), MOVIES("Movies"), SERIES("Series"), FAVORITES("Favorites")
}

enum class SortOrder(val label: String, val comparator: Comparator<Title>?) {
    DEFAULT("Default order", null),
    NAME("Name (A-Z)", compareBy { it.searchKey }),
    NAME_DESC("Name (Z-A)", compareByDescending { it.searchKey }),
    NEWEST("Newest first", compareByDescending { it.added }),
    OLDEST("Oldest first", compareBy { it.added }),
    RATING("Highest rated", compareByDescending { it.rating })
}

/** What the main screen shows: category rows, or one category as a [grid]. */
class Screen(val key: String, val rows: List<Row>, val grid: Row?, val message: String)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as StreamNatorApp
    private val parental get() = app.parental
    private val channels = with(app.database) {
        ChannelRepository(channelDao(), favoriteDao(), recentlyWatchedDao())
    }
    private val playlistRepository = PlaylistRepository(app.database)
    private val favoritePrefs = app.getSharedPreferences("vod_favorites", Context.MODE_PRIVATE)

    val screen = MutableLiveData<Screen>()
    var catalog: Catalog? = null
        private set
    var tab = Tab.ALL
        private set
    var category: Row? = null
        private set
    var query = ""
        private set

    /** The list a movie was opened from, for next, previous and the player drawer. */
    var movieQueue = emptyList<Title>()

    private val playlistCheck = MutableStateFlow(0)
    private var stored = emptyList<Title>() // Everything in the channels table
    private var storedRows = emptyList<Row>()
    private var movieRows = emptyList<Row>()
    private var seriesRows = emptyList<Row>()
    private var movies: List<Title>? = null
    private var series: List<Title>? = null
    private var storedFavorites = emptyList<Title>()
    private var vodFavorites = emptyList<Title>()
    private var recent = emptyList<Title>()
    private val loads = HashMap<String, Deferred<List<Title>>>()
    private val sorted = HashMap<String, Pair<List<Title>, List<Title>>>() // Source list to sorted list
    private val viewPrefs = app.getSharedPreferences("main_view", Context.MODE_PRIVATE)
    var sort = SortOrder.values().find { it.name == viewPrefs.getString("sort", null) } ?: SortOrder.DEFAULT
        set(value) {
            field = value
            sorted.clear()
            viewPrefs.edit().putString("sort", value.name).apply()
        }
    private var searchJob: Job? = null
    private var indexJob: Job? = null
    private var status = "Loading..."
    private var channelRefreshing = false
    private var catalogRefreshing = false
    private var catalogRevision = 0L
    private val channelRefreshLock = Mutex()
    private val catalogRefreshLock = Mutex()

    init {
        viewModelScope.launch {
            parental.changed.asFlow().collect {
                screen.value = Screen("parental-refresh", emptyList(), null, "")
                if (parental.locked) buildIndex()
                if (query.length >= 2) {
                    searchJob?.cancel()
                    searchJob = viewModelScope.launch { search() }
                } else publish()
            }
        }
        viewModelScope.launch { History.changed.asFlow().collect { publish() } }
        viewModelScope.launch {
            Sync.favoritesChanged.asFlow().collect {
                catalog?.let { current -> vodFavorites = readFavorites(current.playlist.id) }
                publish()
            }
        }
        viewModelScope.launch {
            combine(app.database.playlistDao().getAll().asFlow(), playlistCheck) { list, _ ->
                val active = app.prefs.getActivePlaylistId()
                list.find { it.id == active } ?: list.firstOrNull()
            }.distinctUntilChangedBy { it?.id }.collectLatest { open(it) }
        }
    }

    /** The active playlist can change on the playlists screen. */
    fun checkPlaylist() { playlistCheck.value++ }

    private suspend fun open(playlist: PlaylistEntity?) {
        reset()
        if (playlist == null) {
            status = "Add a playlist from the menu to start watching"
            publish()
            return
        }
        app.prefs.setActivePlaylistId(playlist.id)
        parental.activate(playlist.id)
        val current = Catalog(app, app.database, playlist)
        catalog = current
        publish()
        coroutineScope {
            launch { watchChannels(playlist, current.isXtream) }
            launch {
                channels.getFavorites(playlist.id).asFlow().collect { list ->
                    storedFavorites = list.map { Title.from(it, current.isXtream) }
                    publish()
                }
            }
            launch {
                channels.getRecentlyWatched(playlist.id, 60).asFlow().collect { list ->
                    recent = list.distinctBy { it.id }.map { Title.from(it, current.isXtream) }
                    publish()
                }
            }
            if (current.isXtream) {
                vodFavorites = readFavorites(playlist.id)
                val revision = catalogRevision
                launch {
                    val rows = categories(current, Kind.MOVIE)
                    if (catalog === current && catalogRevision == revision && !catalogRefreshing) {
                        movieRows = rows; updateVodCatalog(Kind.MOVIE); publish()
                    }
                }
                launch {
                    val rows = categories(current, Kind.SERIES)
                    if (catalog === current && catalogRevision == revision && !catalogRefreshing) {
                        seriesRows = rows; updateVodCatalog(Kind.SERIES); publish()
                    }
                }
                launch {
                    delay(4000) // Let the first rows load before the large download
                    val network = app.getSystemService(ConnectivityManager::class.java)
                    if (parental.locked || !network.isActiveNetworkMetered) buildIndex()
                }
            }
            val stale = System.currentTimeMillis() - playlist.lastUpdated > REFRESH_MS
            if (stale && playlist.autoRefresh && app.prefs.getAutoRefresh()) launch { refreshChannels(playlist) }
        }
    }

    private fun reset() {
        catalogRevision++
        indexJob?.cancel(); indexJob = null
        searchJob?.cancel()
        loads.values.forEach { it.cancel() }
        loads.clear()
        sorted.clear()
        catalog = null; category = null; query = ""; tab = Tab.ALL
        stored = emptyList(); storedRows = emptyList(); movieRows = emptyList(); seriesRows = emptyList()
        movies = null; series = null
        storedFavorites = emptyList(); vodFavorites = emptyList(); recent = emptyList()
        status = "Loading..."
    }

    private suspend fun watchChannels(playlist: PlaylistEntity, xtream: Boolean) {
        channels.getChannelsByPlaylist(playlist.id).asFlow().collectLatest { list ->
            if (stored.isNotEmpty()) delay(500) // A refresh writes the table in many steps
            val (titles, rows) = withContext(Dispatchers.Default) {
                val titles = list.map { Title.from(it, xtream) }
                titles to titles.groupBy { it.kind to it.categoryId }.map { (group, items) ->
                    val (kind, name) = group
                    Row("stored:$kind:$name", name.ifEmpty { "Other" }, kind, name, items)
                }
            }
            stored = titles
            storedRows = rows
            if (!channelRefreshing) updateStoredCatalog(playlist.id, xtream)
            if (titles.isEmpty() && !xtream) status = "This playlist is empty or still loading. Try Refresh in the menu."
            publish()
        }
    }

    private suspend fun categories(current: Catalog, kind: Kind): List<Row> = try {
        current.categories(kind)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logFailure("categories", e)
        status = "Could not reach the server. Try Refresh in the menu."
        emptyList()
    }

    fun buildIndex() {
        val current = catalog ?: return
        if (catalogRefreshing || !current.isXtream || indexJob?.isActive == true ||
            (movies != null && series != null)) return
        val revision = catalogRevision
        indexJob = viewModelScope.launch {
            try {
                if (movies == null) {
                    val loaded = current.index(Kind.MOVIE)
                    if (catalog !== current || catalogRevision != revision || catalogRefreshing) return@launch
                    movies = loaded
                }
                updateVodCatalog(Kind.MOVIE)
                if (query.length >= 2) search()
                if (catalog !== current || catalogRevision != revision || catalogRefreshing) return@launch
                if (series == null) {
                    val loaded = current.index(Kind.SERIES)
                    if (catalog !== current || catalogRevision != revision || catalogRefreshing) return@launch
                    series = loaded
                }
                updateVodCatalog(Kind.SERIES)
                if (query.length >= 2) search()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logFailure("index", e)
            }
        }
    }

    suspend fun resolveSeriesId(name: String): String? {
        val key = Title.normalize(name)
        return seriesTitles().singleOrNull { it.searchKey == key }?.id
    }

    suspend fun seriesTitle(id: String): Title? = seriesTitles().find { it.id == id }

    private suspend fun seriesTitles(): List<Title> {
        val current = catalog ?: return emptyList()
        if (catalogRefreshing) return emptyList()
        series?.let { return it }
        val revision = catalogRevision
        val titles = current.index(Kind.SERIES)
        if (catalog !== current || catalogRevision != revision || catalogRefreshing) return emptyList()
        series = titles
        updateVodCatalog(Kind.SERIES)
        return titles
    }

    private fun updateStoredCatalog(playlistId: Long, xtream: Boolean) {
        for (kind in Kind.values()) {
            if (xtream && kind != Kind.LIVE) continue
            val titles = stored.filter { it.kind == kind }
            parental.catalog.replace(
                playlistId, ParentalSession.policyKind(kind),
                titles.map { it.categoryId }.filter { it.isNotEmpty() }.toSet(),
                titles.map { ParentalCatalog.Entry(it.id, it.categoryId, it.url) }
            )
        }
        parental.notifyChanged()
    }

    private fun updateVodCatalog(kind: Kind) {
        val current = catalog ?: return
        val titles = if (kind == Kind.MOVIE) movies else series
        val rows = if (kind == Kind.MOVIE) movieRows else seriesRows
        if (titles == null || rows.isEmpty()) return
        parental.catalog.replace(
            current.playlist.id, ParentalSession.policyKind(kind),
            rows.map { it.categoryId }.filter { it.isNotEmpty() }.toSet(),
            titles.map {
                ParentalCatalog.Entry(it.id, it.categoryId,
                    if (kind == Kind.MOVIE) current.streamUrl(it) else it.url)
            }
        )
        parental.notifyChanged()
    }

    private fun allowed(title: Title): Boolean {
        val current = catalog ?: return false
        val history = if (title.url != null && title.channelId == 0L) History.get(title.id) else null
        return if (history != null) !parental.itemRequiresPin(history.playlistId, history.kind, history.item)
        else !parental.titleRequiresPin(current.playlist.id, title)
    }

    fun visibleTitles(titles: List<Title>): List<Title> =
        if (parental.locked) titles.filter(::allowed) else titles

    /** Viewing history rows always stay in the order they were watched. */
    fun needsSort(row: Row) = sort != SortOrder.DEFAULT &&
        !row.id.startsWith("recent:") && !row.id.startsWith("continue:")

    suspend fun items(row: Row): List<Title> {
        val source = loadItems(row)
        val list = if (parental.locked) source.filter(::allowed) else source
        val order = sort
        val comparator = order.comparator
        if (comparator == null || !needsSort(row)) return list
        sorted[row.id]?.let { (source, result) -> if (source === list) return result }
        val result = withContext(Dispatchers.Default) { list.sortedWith(comparator) }
        if (order == sort) sorted[row.id] = list to result
        return result
    }

    private suspend fun loadItems(row: Row): List<Title> {
        row.items?.let { return it }
        val current = catalog ?: return emptyList()
        val load = loads.getOrPut(row.id) { viewModelScope.async { current.category(row) } }
        try {
            return load.await()
        } catch (e: Exception) {
            if (load.isCompleted && loads[row.id] === load) loads.remove(row.id) // Allow a retry
            throw e
        }
    }

    fun selectTab(value: Tab) {
        tab = value; category = null; query = ""
        publish()
    }

    fun selectCategory(row: Row?) {
        category = row; query = ""
        publish()
    }

    fun setQuery(text: String) {
        val value = Title.normalize(text)
        if (value == query) return
        query = value
        searchJob?.cancel()
        if (value.length < 2) { publish(); return }
        buildIndex()
        searchJob = viewModelScope.launch {
            delay(200)
            search()
        }
    }

    /** @return false when there is nothing left to go back from. */
    fun back(): Boolean {
        when {
            query.isNotEmpty() -> { query = ""; searchJob?.cancel() }
            category != null -> category = null
            tab != Tab.ALL -> tab = Tab.ALL
            else -> return false
        }
        publish()
        return true
    }

    private suspend fun search() {
        val text = query
        val sources = listOf(stored, movies.orEmpty(), series.orEmpty())
        val rows = withContext(Dispatchers.Default) {
            val found = sources.flatMap { list ->
                list.asSequence().filter { text in it.searchKey && allowed(it) }.take(MAX_RESULTS).toList()
            }.groupBy { it.kind }
            Kind.values().mapNotNull { kind ->
                found[kind]?.let { Row("search:$kind", kindLabel(kind), kind, items = it) }
            }
        }
        if (text != query) return
        val indexing = catalog?.isXtream == true && (movies == null || series == null)
        val message = when {
            rows.isNotEmpty() -> ""
            indexing && indexJob?.isActive == true -> "Searching... movies and series are still being indexed"
            indexing -> "No channels found. Movies and series could not be indexed."
            else -> "No results"
        }
        screen.value = Screen("search:$text", rows, null, message)
    }

    /** Categories offered by the filter for the current tab. */
    fun filterRows(): List<Row> = when (tab) {
        Tab.ALL, Tab.FAVORITES -> rowsOf(Kind.LIVE) + rowsOf(Kind.MOVIE) + rowsOf(Kind.SERIES)
        Tab.LIVE -> rowsOf(Kind.LIVE)
        Tab.MOVIES -> rowsOf(Kind.MOVIE)
        Tab.SERIES -> rowsOf(Kind.SERIES)
    }

    private fun rowsOf(kind: Kind): List<Row> = (storedRows.filter { it.kind == kind } + when (kind) {
        Kind.LIVE -> emptyList()
        Kind.MOVIE -> movieRows
        Kind.SERIES -> seriesRows
    }).filter { row ->
        catalog?.let { !parental.categoryRequiresPin(it.playlist.id, row.kind, row.categoryId) } == true
    }

    private fun publish() {
        if (query.length >= 2) return // Search results stay until the query is cleared
        val selected = category
        val current = catalog
        if (selected != null && current != null &&
            parental.categoryRequiresPin(current.playlist.id, selected.kind, selected.categoryId)
        ) category = null
        category?.let {
            screen.value = Screen("category:${it.id}", emptyList(), it, "")
            return
        }
        val rows = when (tab) {
            Tab.ALL -> personalRows() + interleave(Kind.values().map { rowsOf(it) })
            Tab.FAVORITES -> favoriteRows()
            else -> filterRows()
        }
        val message = when {
            rows.isNotEmpty() -> ""
            tab == Tab.FAVORITES -> "Long-press any title to add it to Favorites"
            else -> status
        }
        screen.value = Screen("tab:$tab", rows, null, message)
    }

    private fun personalRows(): List<Row> {
        val watched = recent.filter(::allowed).groupBy { it.kind }.map { (kind, items) ->
            Row("recent:$kind", "Recently Watched", kind, items = items.take(20))
        }
        val unfinished = catalog?.let { History.continueWatching(it.playlist.id) }.orEmpty()
            .filter { !parental.itemRequiresPin(it.playlistId, it.kind, it.item) }
        val resume = unfinished.groupBy { it.kind }.map { (kind, entries) ->
            Row("continue:$kind", "Continue Watching", kind, items = entries.take(20).map {
                val episode = if (it.item.series.isEmpty() || it.item.subtitle.isEmpty()) ""
                    else it.item.subtitle.substringBefore("  ") + " - "
                Title(kind, it.key, episode + it.name, it.item.image, url = it.item.url)
            })
        }
        return resume + watched + favoriteRows()
    }

    private fun favoriteRows(): List<Row> =
        (storedFavorites + vodFavorites).filter(::allowed).groupBy { it.kind }.toSortedMap().map { (kind, items) ->
            Row("favorites:$kind", "Favorite ${kindLabel(kind)}", kind, items = items)
        }

    private fun interleave(lists: List<List<Row>>): List<Row> =
        (0 until (lists.maxOfOrNull { it.size } ?: 0)).flatMap { i -> lists.mapNotNull { it.getOrNull(i) } }

    /** @return true when the title is now a favorite. */
    suspend fun toggleFavorite(title: Title): Boolean {
        val playlistId = catalog?.playlist?.id ?: return false
        if (title.channelId > 0) {
            channels.toggleFavorite(title.channelId, playlistId)
            return channels.isFavorite(title.channelId, playlistId)
        }
        val added = vodFavorites.none { it.key == title.key }
        vodFavorites = if (added) listOf(title) + vodFavorites else vodFavorites.filter { it.key != title.key }
        writeFavorites(playlistId)
        Sync.favoriteToggled(playlistId, "${title.kind.name.lowercase()}:${title.id}", added)
        publish()
        return added
    }

    fun isVodFavorite(key: String) = vodFavorites.any { it.key == key }

    fun isFavorite(title: Title) = (storedFavorites + vodFavorites).any { it.key == title.key }

    fun movieCategory(id: String): String =
        rowsOf(Kind.MOVIE).find { it.categoryId == id }?.name.orEmpty()

    private fun writeFavorites(playlistId: Long) {
        val array = JSONArray()
        vodFavorites.forEach {
            array.put(JSONObject().put("kind", it.kind.name).put("id", it.id).put("name", it.name)
                .put("image", it.image.orEmpty()).put("ext", it.extension))
        }
        favoritePrefs.edit().putString(playlistId.toString(), array.toString()).apply()
    }

    private fun readFavorites(playlistId: Long): List<Title> {
        val array = JSONArray(favoritePrefs.getString(playlistId.toString(), "[]"))
        return List(array.length()) { i ->
            val o = array.getJSONObject(i)
            Title(Kind.valueOf(o.getString("kind")), o.getString("id"), o.getString("name"),
                o.getString("image"), extension = o.getString("ext"))
        }
    }

    suspend fun markWatched(title: Title) {
        val playlistId = catalog?.playlist?.id ?: return
        if (title.channelId > 0) channels.addToRecentlyWatched(title.channelId, playlistId)
    }

    /** Reloads channels, categories and the search index. */
    suspend fun refresh(): Boolean = catalogRefreshLock.withLock {
        val current = catalog ?: return@withLock false
        catalogRevision++
        val revision = catalogRevision
        catalogRefreshing = true
        try {
            indexJob?.cancel(); indexJob = null
            movies = null; series = null
            if (current.isXtream) {
                for (kind in listOf(Kind.MOVIE, Kind.SERIES)) {
                    parental.catalog.replace(current.playlist.id, ParentalSession.policyKind(kind), emptySet(), emptyList())
                }
                parental.notifyChanged()
            }
            loads.values.forEach { it.cancel() }
            loads.clear()
            withContext(Dispatchers.IO) { current.clearCache() }
            val ok = refreshChannels(current.playlist)
            if (current.isXtream && catalog === current) {
                val newMovieRows = categories(current, Kind.MOVIE)
                val newSeriesRows = categories(current, Kind.SERIES)
                if (catalog === current && catalogRevision == revision) {
                    movieRows = newMovieRows
                    seriesRows = newSeriesRows
                    publish()
                }
            }
            return@withLock ok
        } finally {
            catalogRefreshing = false
            buildIndex()
        }
    }

    /** Refreshing recreates channel rows, which deletes their favorites, so restore them by URL. */
    private suspend fun refreshChannels(playlist: PlaylistEntity): Boolean = channelRefreshLock.withLock {
        channelRefreshing = true
        val current = catalog
        if (current?.playlist?.id == playlist.id) {
            for (kind in Kind.values()) {
                if (current.isXtream && kind != Kind.LIVE) continue
                parental.catalog.replace(playlist.id, ParentalSession.policyKind(kind), emptySet(), emptyList())
            }
            parental.notifyChanged()
        }
        var completed = false
        try {
            val favorites = channels.getFavorites(playlist.id).asFlow().first().map { it.url }.toSet()
            playlistRepository.refreshPlaylist(playlist)
            if (favorites.isNotEmpty()) {
                channels.getChannelsByPlaylist(playlist.id).asFlow().first()
                    .filter { it.url in favorites && !channels.isFavorite(it.id, playlist.id) }
                    .distinctBy { it.url }
                    .forEach { channels.toggleFavorite(it.id, playlist.id) }
            }
            completed = true
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logFailure("refresh", e)
            false
        } finally {
            channelRefreshing = false
            if (completed && catalog?.playlist?.id == playlist.id) {
                val latest = app.database.channelDao().getByPlaylistNow(playlist.id)
                stored = latest.map { Title.from(it, current?.isXtream == true) }
                updateStoredCatalog(playlist.id, current?.isXtream == true)
            }
        }
    }

    // The exception type only: messages can include the credentialed URL
    private fun logFailure(what: String, e: Exception) {
        Log.w("Main", "Loading $what failed: ${e.javaClass.simpleName}")
    }

    companion object {
        private const val MAX_RESULTS = 200
        private const val REFRESH_MS = 12 * 60 * 60 * 1000L

        fun kindLabel(kind: Kind) = when (kind) {
            Kind.LIVE -> "Live TV"
            Kind.MOVIE -> "Movies"
            Kind.SERIES -> "Series"
        }
    }
}

