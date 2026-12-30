package com.streamnator.app.ui.main

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.TextView
import androidx.core.os.bundleOf
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.streamnator.app.R
import com.streamnator.app.StreamNatorApp
import com.streamnator.app.download.Downloads
import com.streamnator.app.history.History
import com.streamnator.app.ui.player.PlayerActivity
import com.streamnator.app.ui.player.PlayerQueue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Movie details with play, favorite and download actions. */
class MovieDialog : DialogFragment() {
    private lateinit var model: MainViewModel

    private val title by lazy {
        val args = requireArguments()
        Title(
            Kind.MOVIE, args.getString("id")!!, args.getString("name")!!, args.getString("image"),
            args.getString("category").orEmpty(), args.getString("extension").orEmpty(),
            args.getString("url"), args.getLong("channel")
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NO_TITLE, R.style.Theme_StreamNator_Modal)
        model = ViewModelProvider(requireActivity())[MainViewModel::class.java]
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View =
        inflater.inflate(R.layout.dialog_movie, container, false)

    override fun onStart() {
        super.onStart()
        val app = requireActivity().application as StreamNatorApp
        val id = model.catalog?.playlist?.id ?: -1
        if (app.parental.titleRequiresPin(id, title)) {
            dismissAllowingStateLoss()
            return
        }
        dialog?.window?.setLayout(
            minOf((resources.displayMetrics.widthPixels * 0.94f).toInt(), requireContext().dp(760)),
            WindowManager.LayoutParams.WRAP_CONTENT
        )
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val context = requireContext()
        view.findViewById<TextView>(R.id.movie_title).text = title.name
        val art = view.findViewById<View>(R.id.movie_art)
        val metrics = resources.displayMetrics
        val dialogWidth = minOf(metrics.widthPixels * 0.94f, context.dp(760).toFloat())
        val artWidth = maxOf(minOf(dialogWidth * 0.38f, metrics.heightPixels * 0.4f).toInt(), context.dp(120))
        val artHeight = artWidth * 3 / 2
        art.layoutParams.width = artWidth
        art.layoutParams.height = artHeight
        art.clipToOutline = true
        loadArt(
            view.findViewById(R.id.movie_image), view.findViewById(R.id.movie_initials),
            title.name, title.image, artWidth, artHeight
        )
        view.findViewById<View>(R.id.movie_close).setOnClickListener { dismiss() }

        val favorite = view.findViewById<TextView>(R.id.movie_favorite)
        fun showFavorite(on: Boolean) { favorite.text = if (on) "\u2713 My List" else "+ My List" }
        showFavorite(model.isFavorite(title))
        favorite.setOnClickListener {
            viewLifecycleOwner.lifecycleScope.launch { showFavorite(model.toggleFavorite(title)) }
        }
        showCategory(view, title.categoryId)

        val status = view.findViewById<TextView>(R.id.movie_status)
        val catalog = model.catalog
        if (catalog == null) { // The process was restarted
            status.text = getString(R.string.load_failed)
            return
        }
        val play = view.findViewById<View>(R.id.movie_play)
        play.setOnClickListener { play(catalog) }
        play.requestFocus()
        bindDownload(view.findViewById(R.id.movie_download), catalog)

        val url = catalog.streamUrl(title)
        fun showProgress() { view.findViewById<TextView>(R.id.movie_progress).show(History.progressText(url)) }
        showProgress()
        History.changed.observe(viewLifecycleOwner) { showProgress() }

        viewLifecycleOwner.lifecycleScope.launch {
            try {
                showInfo(view, catalog.movie(title))
                status.show("")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                status.text = getString(R.string.details_failed)
            }
        }
    }

    private fun showInfo(view: View, info: MovieInfo) {
        val missing = getString(R.string.not_provided)
        view.findViewById<TextView>(R.id.movie_meta).show(info.meta)
        view.findViewById<TextView>(R.id.movie_genre).show(label("Genre", info.genre))
        view.findViewById<TextView>(R.id.movie_director).show(label("Director", info.director))
        view.findViewById<TextView>(R.id.movie_cast).show(label("Actors", info.cast.ifEmpty { missing }))
        view.findViewById<TextView>(R.id.movie_plot).show(label("Description", info.plot.ifEmpty { missing }))
        if (title.categoryId.isEmpty()) showCategory(view, info.categoryId)
    }

    private fun showCategory(view: View, id: String) {
        view.findViewById<TextView>(R.id.movie_category).show(label("Category", model.movieCategory(id)))
    }

    private fun label(name: String, value: String) = if (value.isEmpty()) "" else "$name: $value"

    private fun TextView.show(value: String) {
        text = value
        visibility = if (value.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun bindDownload(button: TextView, catalog: Catalog) {
        val item = Downloads.of(title, catalog)
        if (item == null) {
            button.visibility = View.GONE
            return
        }
        fun showState() {
            val queued = Downloads.queued(item.url)
            button.text = when {
                queued != null -> "Download ${Downloads.statusOf(queued)}"
                Downloads.find(item.url) != null -> "\u2713 Downloaded"
                else -> "\u2193 Download"
            }
        }
        showState()
        Downloads.changed.observe(viewLifecycleOwner) { showState() }
        Downloads.libraryChanged.observe(viewLifecycleOwner) { showState() }
        button.setOnClickListener { (requireActivity() as MainActivity).downloads.act(item) }
    }

    /** The player asks whether to continue when the movie was already started. */
    private fun play(catalog: Catalog) {
        requireActivity().lifecycleScope.launch { model.markWatched(title) }
        val queue = model.movieQueue.takeIf { list -> list.any { it.key == title.key } } ?: listOf(title)
        PlayerQueue.set(
            queue.map {
                PlayerQueue.Item(it.name, "", it.image, catalog.streamUrl(it), it.channelId,
                    providerCategoryId = if (catalog.isXtream) it.categoryId else "")
            },
            queue.indexOfFirst { it.key == title.key }, live = false, autoNext = false
        )
        PlayerActivity.start(requireContext(), catalog.playlist.id)
    }

    companion object {
        fun create(title: Title) = MovieDialog().apply {
            arguments = bundleOf(
                "id" to title.id, "name" to title.name, "image" to title.image, "category" to title.categoryId,
                "extension" to title.extension, "url" to title.url, "channel" to title.channelId
            )
        }
    }
}

