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
    private val adapter = EntryAdapter(::play)

    private val title by lazy {
        val args = requireArguments()
        Title(Kind.SERIES, args.getString("id")!!, args.getString("name")!!, args.getString("image"))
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
        History.changed.observe(this) { adapter.update(entries()) }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View {
        val list = RecyclerView(requireContext())
        list.layoutManager = LinearLayoutManager(context)
        list.itemAnimator = null
        val header = inflater.inflate(R.layout.view_series_header, list, false)
        list.adapter = ConcatAdapter(HeaderAdapter(header), adapter)
        bindHeader(header)
        return list
    }

    override fun onStart() {
        super.onStart()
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
                val info = catalog.series(title.id)
                if (info.backdrop != null && info.backdrop != title.image) backdrop.load(info.backdrop)
                header.findViewById<TextView>(R.id.series_meta).text = info.meta
                header.findViewById<TextView>(R.id.series_plot).text = info.plot
                status.text = if (info.seasons.isEmpty()) "No episodes available" else ""
                if (info.seasons.isNotEmpty()) showSeasons(header.findViewById(R.id.series_season), info.seasons)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                status.text = getString(R.string.load_failed)
            }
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
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                episodes = seasons[position].episodes
                adapter.submit(entries())
            }
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        spinner.requestFocus()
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

    private fun play(index: Int) {
        val playlistId = model.catalog?.playlist?.id ?: return
        PlayerQueue.set(
            episodes.map { PlayerQueue.Item(it.title, it.subtitle, it.image, it.url, 0, title.name, title.id) },
            index, live = false, autoNext = true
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
        fun create(title: Title) = SeriesDialog().apply {
            arguments = bundleOf("id" to title.id, "name" to title.name, "image" to title.image)
        }
    }
}

