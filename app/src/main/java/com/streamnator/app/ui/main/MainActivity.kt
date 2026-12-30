package com.streamnator.app.ui.main

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.activity.addCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.streamnator.app.R
import com.streamnator.app.StreamNatorApp
import com.streamnator.app.download.DownloadUi
import com.streamnator.app.download.Downloads
import com.streamnator.app.download.DownloadsActivity
import com.streamnator.app.history.History
import com.streamnator.app.sync.Sync
import com.streamnator.app.history.HistoryActivity
import com.streamnator.app.history.HistoryEntry
import com.streamnator.app.parental.ParentalPrompt
import com.streamnator.app.ui.epg.EpgGridActivity
import com.streamnator.app.ui.home.HomeActivity
import com.streamnator.app.ui.player.PlayerActivity
import com.streamnator.app.ui.player.PlayerQueue
import com.streamnator.app.ui.settings.SettingsActivity
import com.streamnator.app.update.UpdateUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    val downloads = DownloadUi(this)
    private val updates = UpdateUi(this)
    private lateinit var model: MainViewModel
    private lateinit var rowList: RecyclerView
    private lateinit var grid: RecyclerView
    private lateinit var message: TextView
    private lateinit var search: EditText
    private lateinit var filter: TextView
    private lateinit var rowAdapter: RowAdapter
    private lateinit var gridAdapter: CardAdapter
    private val tabs = mutableMapOf<Tab, TextView>()
    private var shownKey: String? = null
    private var gridJob: Job? = null
    private var activeDialog: AlertDialog? = null
    private var rowsSuppressed = false
    private var renderGeneration = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        if (savedInstanceState == null) updates.checkAutomatically()
        model = ViewModelProvider(this)[MainViewModel::class.java]
        rowList = findViewById(R.id.main_rows)
        grid = findViewById(R.id.main_grid)
        message = findViewById(R.id.main_message)
        search = findViewById(R.id.main_search)
        filter = findViewById(R.id.main_filter)

        val actions = CardActions(lifecycleScope, model, ::openTitle, ::showActions)
        rowAdapter = RowAdapter(actions) { model.selectCategory(it) }
        rowAdapter.onHeaderLongClick = ::downloadRow
        gridAdapter = CardAdapter(actions)
        rowList.layoutManager = LinearLayoutManager(this)
        rowList.adapter = rowAdapter
        rowList.itemAnimator = null
        rowList.setHasFixedSize(true)
        grid.adapter = gridAdapter
        grid.itemAnimator = null
        grid.setHasFixedSize(true)

        setupTabs()
        search.setText(model.query)
        search.doAfterTextChanged { model.setQuery(it?.toString().orEmpty()) }
        search.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_SEARCH) {
                getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(search.windowToken, 0)
                rowList.requestFocus()
                true
            } else false
        }
        filter.setOnClickListener { showFilter() }
        findViewById<View>(R.id.main_sort).setOnClickListener { showSort() }
        findViewById<View>(R.id.main_menu).setOnClickListener { showMenu(it) }
        onBackPressedDispatcher.addCallback(this) { if (!model.back()) finish() }
        model.screen.observe(this) { show(it) }
        (application as StreamNatorApp).parental.changed.observe(this) {
            if ((application as StreamNatorApp).parental.locked) {
                gridJob?.cancel()
                activeDialog?.dismiss()
                activeDialog = null
                rowsSuppressed = true
                renderGeneration++
                rowList.visibility = View.GONE
                grid.visibility = View.GONE
                rowAdapter.submitList(emptyList())
                gridAdapter.submit(emptyList())
                (supportFragmentManager.findFragmentByTag("movie") as? MovieDialog)?.dismissAllowingStateLoss()
                (supportFragmentManager.findFragmentByTag("series") as? SeriesDialog)?.dismissAllowingStateLoss()
            }
        }
        History.changed.observe(this) {
            rowAdapter.refreshBadges()
            gridAdapter.refreshBadges()
        }
        Downloads.libraryChanged.observe(this) {
            rowAdapter.refreshBadges()
            gridAdapter.refreshBadges()
        }
        tabs[model.tab]?.requestFocus()
    }

    override fun onStart() {
        super.onStart()
        val app = application as StreamNatorApp
        val active = app.prefs.getActivePlaylistId()
        if (active > 0) app.parental.activate(active)
        model.checkPlaylist()
        Downloads.scan()
        Downloads.resume()
        Sync.request()
    }

    override fun onStop() {
        super.onStop()
        Sync.request()
    }

    private fun setupTabs() {
        val bar = findViewById<LinearLayout>(R.id.main_tabs)
        for (tab in Tab.values()) {
            val view = LayoutInflater.from(this).inflate(R.layout.item_tab, bar, false) as TextView
            view.text = tab.label
            view.setOnClickListener { model.selectTab(tab) }
            bar.addView(view)
            tabs[tab] = view
        }
    }

    private fun show(screen: Screen) {
        val generation = ++renderGeneration
        val changed = screen.key != shownKey
        shownKey = screen.key
        tabs.forEach { (tab, view) -> view.isSelected = tab == model.tab }
        filter.text = getString(R.string.filter_label, model.category?.name ?: getString(R.string.all_categories))
        if (model.query.isEmpty() && search.text.isNotEmpty()) search.setText("")

        val category = screen.grid
        rowList.visibility = if (category == null && !rowsSuppressed) View.VISIBLE else View.GONE
        grid.visibility = if (category == null) View.GONE else View.VISIBLE
        if (category != null) {
            if (changed) showGrid(category)
            return
        }
        gridJob?.cancel()
        message.text = screen.message
        rowAdapter.submitList(screen.rows) {
            if (generation == renderGeneration) {
                rowsSuppressed = false
                rowList.visibility = View.VISIBLE
                if (changed) rowList.scrollToPosition(0)
            }
        }
    }

    private fun showGrid(row: Row) {
        gridJob?.cancel()
        val side = resources.getDimensionPixelSize(R.dimen.screen_side)
        val width = resources.displayMetrics.widthPixels - side * 2
        grid.layoutManager = GridLayoutManager(this, maxOf(2, width / CardSize(this, row.kind).outerWidth))
        gridAdapter.submit(emptyList())
        message.text = getString(R.string.loading)
        gridJob = lifecycleScope.launch {
            try {
                val items = model.items(row)
                gridAdapter.submit(items)
                message.text = if (items.isEmpty()) "Nothing here" else ""
                grid.post { if (!search.hasFocus()) grid.requestFocus() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                message.text = getString(R.string.load_failed)
            }
        }
    }

    private fun showFilter() {
        val rows = model.filterRows()
        val names = listOf(getString(R.string.all_categories)) +
            rows.map { "${it.name}  ·  ${MainViewModel.kindLabel(it.kind)}" }
        activeDialog = AlertDialog.Builder(this)
            .setTitle(R.string.categories)
            .setItems(names.toTypedArray()) { _, index -> model.selectCategory(rows.getOrNull(index - 1)) }
            .show()
    }

    private fun showSort() {
        val orders = SortOrder.values()
        activeDialog = AlertDialog.Builder(this)
            .setTitle(R.string.sort)
            .setSingleChoiceItems(orders.map { it.label }.toTypedArray(), model.sort.ordinal) { dialog, index ->
                dialog.dismiss()
                model.sort = orders[index]
                rowAdapter.sortChanged()
                rowList.scrollToPosition(0)
                if (model.query.isEmpty()) model.category?.let { showGrid(it) }
            }
            .show()
    }

    private fun showMenu(anchor: View) {
        PopupMenu(this, anchor).apply {
            menu.add("Playlists").setOnMenuItemClickListener { open(HomeActivity::class.java) }
            menu.add("Watch History").setOnMenuItemClickListener { open(HistoryActivity::class.java) }
            menu.add("Downloads").setOnMenuItemClickListener { open(DownloadsActivity::class.java) }
            model.category?.takeIf { it.kind == Kind.MOVIE }?.let { row ->
                menu.add("Download this category").setOnMenuItemClickListener { downloadRow(row); true }
            }
            menu.add("Refresh").setOnMenuItemClickListener { refresh(); true }
            menu.add("TV Guide").setOnMenuItemClickListener { open(EpgGridActivity::class.java) }
            menu.add("Settings").setOnMenuItemClickListener { open(SettingsActivity::class.java) }
        }.show()
    }

    private fun open(screen: Class<*>): Boolean {
        startActivity(Intent(this, screen))
        return true
    }

    private fun refresh() {
        toast("Refreshing...")
        lifecycleScope.launch { toast(if (model.refresh()) "Playlist refreshed" else "Refresh failed") }
    }

    /** Cards in Continue Watching are history entries, not catalogue titles. */
    private fun historyOf(title: Title): HistoryEntry? =
        if (title.url != null && title.channelId == 0L) History.get(title.id) else null

    /** Long press on a card. */
    private fun showActions(title: Title) {
        val catalog = model.catalog ?: return
        val watched = historyOf(title)
        val parental = (application as StreamNatorApp).parental
        val blocked = if (watched != null) parental.itemRequiresPin(watched.playlistId, watched.kind, watched.item)
            else parental.titleRequiresPin(catalog.playlist.id, title)
        if (blocked) {
            ParentalPrompt.unlock(this) { if (it) showActions(title) }
            return
        }
        if (watched != null) {
            activeDialog = AlertDialog.Builder(this)
                .setTitle(title.name)
                .setMessage(History.progressText(watched))
                .setPositiveButton("Resume") { _, _ -> openHistory(watched) }
                .setNegativeButton("Remove from history") { _, _ -> History.removeContinued(watched) }
                .show()
            return
        }
        if (title.kind == Kind.LIVE) {
            toggleFavorite(title)
            return
        }
        val wholeSeries = title.kind == Kind.SERIES && title.url == null
        val item = if (wholeSeries) null else Downloads.of(title, catalog)
        val label = when {
            wholeSeries -> "Download all episodes"
            item != null && Downloads.queued(item.url) != null -> "Manage download"
            item != null && Downloads.find(item.url) != null -> "Delete download"
            else -> "Download"
        }
        activeDialog = AlertDialog.Builder(this)
            .setTitle(title.name)
            .setItems(arrayOf(label, "Add to or remove from Favorites")) { _, index ->
                when {
                    index == 1 -> toggleFavorite(title)
                    wholeSeries -> downloadSeries(title, catalog)
                    item != null -> downloads.act(item)
                    else -> toast("This cannot be downloaded")
                }
            }
            .show()
    }

    private fun downloadSeries(title: Title, catalog: Catalog) {
        lifecycleScope.launch {
            try {
                val episodes = catalog.series(title.id).seasons.flatMap { it.episodes }
                downloads.confirmDownload(title.name, episodes.mapNotNull { Downloads.of(it, title.name, catalog) })
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                toast("Could not load the episodes")
            }
        }
    }

    /** Series rows can hold thousands of episodes, so only movie rows download as a whole. */
    private fun downloadRow(row: Row) {
        val catalog = model.catalog ?: return
        if (row.kind != Kind.MOVIE) return
        if ((application as StreamNatorApp).parental.categoryRequiresPin(
                catalog.playlist.id, row.kind, row.categoryId
            )) {
            ParentalPrompt.unlock(this) { if (it) downloadRow(row) }
            return
        }
        lifecycleScope.launch {
            try {
                downloads.confirmDownload(row.name, model.items(row).mapNotNull { Downloads.of(it, catalog) })
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                toast("Could not load the category")
            }
        }
    }

    private fun toggleFavorite(title: Title) {
        lifecycleScope.launch {
            toast(if (model.toggleFavorite(title)) "Added to Favorites" else "Removed from Favorites")
        }
    }

    private fun openTitle(title: Title, siblings: List<Title>) {
        val catalog = model.catalog ?: return
        val watched = historyOf(title)
        val parental = (application as StreamNatorApp).parental
        val blocked = if (watched != null) parental.itemRequiresPin(watched.playlistId, watched.kind, watched.item)
            else parental.titleRequiresPin(catalog.playlist.id, title)
        if (blocked) {
            ParentalPrompt.unlock(this) { if (it) openTitle(title, siblings) }
            return
        }
        watched?.let { openHistory(it); return }
        if (title.kind == Kind.SERIES && title.url == null) {
            if (supportFragmentManager.findFragmentByTag("series") == null) {
                SeriesDialog.create(title).show(supportFragmentManager, "series")
            }
            return
        }
        if (title.kind == Kind.MOVIE) {
            if (supportFragmentManager.findFragmentByTag("movie") == null) {
                model.movieQueue = siblings
                MovieDialog.create(title).show(supportFragmentManager, "movie")
            }
            return
        }
        lifecycleScope.launch { model.markWatched(title) }
        val index = siblings.indexOf(title)
        PlayerQueue.set(
            siblings.map { PlayerQueue.Item(it.name, "", it.image, catalog.streamUrl(it), it.channelId) },
            index, live = title.kind == Kind.LIVE, autoNext = title.kind == Kind.SERIES
        )
        PlayerActivity.start(this, catalog.playlist.id)
    }

    /** A series opens its episode list; anything else plays. */
    private fun openHistory(entry: HistoryEntry) {
        if (entry.kind != Kind.SERIES || entry.item.series.isEmpty() ||
            model.catalog?.playlist?.id != entry.playlistId
        ) {
            resumeHistory(entry)
            return
        }
        lifecycleScope.launch {
            val series = try {
                val id = entry.item.seriesId.ifEmpty { model.resolveSeriesId(entry.item.series).orEmpty() }
                if (id.isEmpty()) null
                else model.seriesTitle(id) ?: Title(Kind.SERIES, id, entry.item.series, entry.item.image,
                    categoryId = entry.item.providerCategoryId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                entry.item.seriesId.takeIf { it.isNotEmpty() }
                    ?.let { Title(Kind.SERIES, it, entry.item.series, entry.item.image,
                        categoryId = entry.item.providerCategoryId) }
            }
            if ((application as StreamNatorApp).parental.itemRequiresPin(entry.playlistId, entry.kind, entry.item)) {
                return@launch
            }
            if (series == null) resumeHistory(entry)
            else if (supportFragmentManager.findFragmentByTag("series") == null) {
                SeriesDialog.create(series, entry.key).show(supportFragmentManager, "series")
            }
        }
    }

    private fun resumeHistory(entry: HistoryEntry) {
        if (entry.kind != Kind.SERIES) {
            History.play(this, entry)
            return
        }
        lifecycleScope.launch {
            val catalog = model.catalog
            if (catalog == null || catalog.playlist.id != entry.playlistId) {
                History.play(this@MainActivity, entry)
                return@launch
            }
            try {
                val seriesId = entry.item.seriesId.ifEmpty {
                    model.resolveSeriesId(entry.item.series).orEmpty()
                }
                if (seriesId.isEmpty()) {
                    toast("Could not find the series. Resuming this episode only.")
                    History.play(this@MainActivity, entry)
                    return@launch
                }
                val evidence = (application as StreamNatorApp).parental.catalog
                val revision = evidence.seriesRevision()
                val episodes = catalog.series(seriesId).seasons.flatMap { it.episodes }
                evidence.registerEpisodes(catalog.playlist.id, seriesId, episodes.map { it.url }, revision)
                val queue = episodes.map {
                    PlayerQueue.Item(
                        it.title, it.subtitle, it.image, it.url, 0, entry.item.series, seriesId,
                        it === episodes.last(), entry.item.providerCategoryId
                    )
                }
                val index = queue.indexOfFirst { Downloads.historyKey(it.url) == entry.key }
                if (index < 0) {
                    toast("Could not find this episode in the series. Resuming this episode only.")
                    History.play(this@MainActivity, entry)
                    return@launch
                }
                PlayerQueue.set(queue, index, live = false, autoNext = true)
                PlayerActivity.start(this@MainActivity, entry.playlistId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                toast("Could not load the episode list. Resuming this episode only.")
                History.play(this@MainActivity, entry)
            }
        }
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
}

