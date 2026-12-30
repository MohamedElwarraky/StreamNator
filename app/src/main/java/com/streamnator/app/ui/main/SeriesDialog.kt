package com.streamnator.app.ui.main

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.ImageView
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.os.bundleOf
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.streamnator.app.R
import com.streamnator.app.StreamNatorApp
import com.streamnator.app.download.Downloads
import com.streamnator.app.history.History
import com.streamnator.app.ui.player.PlayerActivity
import com.streamnator.app.ui.player.PlayerQueue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Series details with a season dropdown and the episode list. */
class SeriesDialog : DialogFragment() {
    private lateinit var model: MainViewModel
    private var episodes = emptyList<Episode>()
    private var seasons = emptyList<Season>()
    private val adapter = EntryAdapter(::play)
    private lateinit var list: RecyclerView
    private lateinit var resumeButton: TextView
    private var scrollToWatched = true

    private val title by lazy {
        val args = requireArguments()
        Title(Kind.SERIES, args.getString("id")!!, args.getString("name")!!, args.getString("image"),
            categoryId = args.getString("category").orEmpty())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NO_TITLE, R.style.Theme_StreamNator_Modal)
        model = ViewModelProvider(requireActivity())[MainViewModel::class.java]
        adapter.status = { index -> episodes.getOrNull(index)?.let { Downloads.status(it.url) }.orEmpty() }
        adapter.onAction = { index ->
            val catalog = model.catalog
            val item = if (catalog == null) null
            else episodes.getOrNull(index)?.let { Downloads.of(it, title.name, catalog) }
            if (item != null) (requireActivity() as MainActivity).downloads.act(item)
        }
        Downloads.changed.observe(this) { adapter.refreshStatus() }
        Downloads.libraryChanged.observe(this) { adapter.refreshStatus() }
        History.changed.observe(this) {
            adapter.update(entries())
            showContinue()
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View {
        val root = inflater.inflate(R.layout.dialog_series, container, false)
        resumeButton = root.findViewById(R.id.series_continue)
        list = root.findViewById(R.id.series_list)
        list.layoutManager = LinearLayoutManager(context)
        list.itemAnimator = null
        val header = inflater.inflate(R.layout.view_series_header, list, false)
        list.adapter = ConcatAdapter(HeaderAdapter(header), adapter)
        scrollToWatched = true
        bindHeader(header)
        return root
    }

    override fun onStart() {
        super.onStart()
        val app = requireActivity().application as StreamNatorApp
        val id = model.catalog?.playlist?.id ?: -1
        if (app.parental.titleRequiresPin(id, title)) {
            dismissAllowingStateLoss()
            return
        }
        val metrics = resources.displayMetrics
        dialog?.window?.setLayout(
            minOf((metrics.widthPixels * 0.94f).toInt(), requireContext().dp(820)),
            (metrics.heightPixels * 0.92f).toInt()
        )
    }

    private fun bindHeader(header: View) {
        val backdrop = header.findViewById<ImageView>(R.id.series_backdrop)
        (backdrop.parent as View).layoutParams.height =
            maxOf((resources.displayMetrics.heightPixels * 0.6f).toInt(), requireContext().dp(240))
        val status = header.findViewById<TextView>(R.id.series_status)
        val favorite = header.findViewById<TextView>(R.id.series_favorite)
        header.findViewById<TextView>(R.id.series_title).text = title.name
        backdrop.load(title.image)
        header.findViewById<View>(R.id.series_close).setOnClickListener { dismiss() }

        fun showFavorite(on: Boolean) { favorite.text = if (on) "✓ My List" else "+ My List" }
        showFavorite(model.isVodFavorite(title.key))
        favorite.setOnClickListener { lifecycleScope.launch { showFavorite(model.toggleFavorite(title)) } }

        val catalog = model.catalog
        if (catalog == null) { // The process was restarted
            status.text = getString(R.string.load_failed)
            return
        }
        lifecycleScope.launch {
            try {
                val evidence = (requireActivity().application as StreamNatorApp).parental.catalog
                val revision = evidence.seriesRevision()
                val info = catalog.series(title.id)
                evidence.registerEpisodes(
                    catalog.playlist.id, title.id, info.seasons.flatMap { season -> season.episodes.map { it.url } },
                    revision
                )
                Downloads.adopt(info.seasons.flatMap { it.episodes }
                    .mapNotNull { Downloads.of(it, title.name, catalog) })
                if (info.backdrop != null && info.backdrop != title.image) backdrop.load(info.backdrop)
                header.findViewById<TextView>(R.id.series_meta).text = info.meta
                header.findViewById<TextView>(R.id.series_plot).text = info.plot
                status.text = if (info.seasons.isEmpty()) "No episodes available" else ""
                if (info.seasons.isNotEmpty()) showSeasons(header.findViewById(R.id.series_season), info.seasons)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                status.text = getString(R.string.load_failed)
                offerSavedEpisode()
            }
        }
    }

    /** Without the episode list, the episode watched last can still play (it may be downloaded). */
    private fun offerSavedEpisode() {
        val entry = arguments?.getString("history")?.let { History.get(it) } ?: return
        if (entry.finished) return
        showButton(entry.item.subtitle) { History.play(requireContext(), entry) }
    }

    private fun showButton(subtitle: String, action: () -> Unit) {
        resumeButton.text = getString(R.string.continue_episode, subtitle.substringBefore("  "))
        resumeButton.setOnClickListener { action() }
        if (resumeButton.visibility != View.VISIBLE) {
            resumeButton.visibility = View.VISIBLE
            resumeButton.post { resumeButton.requestFocus() }
        }
    }

    private fun lastWatched(): Episode? = seasons.flatMap { it.episodes }
        .mapNotNull { episode -> History.get(Downloads.historyKey(episode.url))?.let { episode to it.watchedAt } }
        .maxByOrNull { it.second }?.first

    /** The episode watched last, or the one after it if that was finished. */
    private fun continueTarget(): Episode? {
        val last = lastWatched() ?: return null
        if (History.get(Downloads.historyKey(last.url))?.finished != true) return last
        val all = seasons.flatMap { it.episodes }
        return all.getOrNull(all.indexOf(last) + 1)
    }

    private fun showContinue() {
        if (seasons.isEmpty()) return
        val target = continueTarget()
        adapter.selected = episodes.indexOf(target ?: lastWatched())
        if (target == null) {
            resumeButton.visibility = View.GONE
            return
        }
        showButton(target.subtitle) {
            val all = seasons.flatMap { it.episodes }
            start(all, all.indexOf(target), resume = true)
        }
    }

    private fun showSeasons(spinner: Spinner, seasons: List<Season>) {
        spinner.visibility = View.VISIBLE
        spinner.rootView.findViewById<View>(R.id.series_download)?.apply {
            visibility = View.VISIBLE
            setOnClickListener { chooseDownload(seasons, spinner.selectedItemPosition) }
        }
        spinner.adapter = ArrayAdapter(
            requireContext(), android.R.layout.simple_spinner_dropdown_item,
            seasons.map { "${it.name} (${it.episodes.size})" }
        )
        this.seasons = seasons
        val watched = continueTarget() ?: lastWatched()
        spinner.setSelection(seasons.indexOfFirst { watched in it.episodes }.coerceAtLeast(0))
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                episodes = seasons[position].episodes
                adapter.submit(entries())
                showContinue()
                if (scrollToWatched) {
                    scrollToWatched = false
                    val index = adapter.selected
                    // Position 0 is the header
                    if (index > 0) (list.layoutManager as LinearLayoutManager)
                        .scrollToPositionWithOffset(index + 1, list.height / 3)
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        if (watched == null) spinner.requestFocus()
    }

    private fun chooseDownload(seasons: List<Season>, selected: Int) {
        val catalog = model.catalog ?: return
        val season = seasons.getOrNull(selected) ?: return
        AlertDialog.Builder(requireContext())
            .setTitle("Download")
            .setItems(arrayOf(season.name, "All seasons")) { _, index ->
                val chosen = if (index == 0) season.episodes else seasons.flatMap { it.episodes }
                val name = if (index == 0) "${title.name} - ${season.name}" else title.name
                (requireActivity() as MainActivity).downloads
                    .confirmDownload(name, chosen.mapNotNull { Downloads.of(it, title.name, catalog) })
            }
            .show()
    }

    private fun entries() = episodes.map {
        val details = listOf(it.subtitle, History.progressText(it.url)).filter { text -> text.isNotEmpty() }
        EntryAdapter.Entry(it.title, details.joinToString("\n"), it.image)
    }

    private fun play(index: Int) = start(episodes, index)

    private fun start(queue: List<Episode>, index: Int, resume: Boolean = false) {
        val playlistId = model.catalog?.playlist?.id ?: return
        val finale = seasons.lastOrNull { it.episodes.isNotEmpty() }?.episodes?.last()
        PlayerQueue.set(
            queue.map {
                PlayerQueue.Item(it.title, it.subtitle, it.image, it.url, 0, title.name, title.id,
                    it === finale, if (model.catalog?.isXtream == true) title.categoryId else "")
            },
            index, live = false, autoNext = true, resume = resume
        )
        PlayerActivity.start(requireContext(), playlistId)
    }

    private class HeaderAdapter(private val view: View) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = 1
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
            object : RecyclerView.ViewHolder(view) {}.apply { setIsRecyclable(false) }
        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) = Unit
    }

    companion object {
        fun create(title: Title, historyKey: String? = null) = SeriesDialog().apply {
            arguments = bundleOf(
                "id" to title.id, "name" to title.name, "image" to title.image,
                "category" to title.categoryId, "history" to historyKey
            )
        }
    }
}

