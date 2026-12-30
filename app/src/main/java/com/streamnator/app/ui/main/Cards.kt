package com.streamnator.app.ui.main

import android.content.Context
import android.os.Parcelable
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import com.streamnator.app.R
import com.streamnator.app.download.Downloads
import com.streamnator.app.history.History
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

/** Fixed card sizes, so loading images never moves the layout. */
class CardSize(context: Context, kind: Kind) {
    private val large = context.resources.configuration.smallestScreenWidthDp >= 600
    val width = context.dp(if (kind == Kind.LIVE) (if (large) 208 else 160) else (if (large) 136 else 108))
    val artHeight = if (kind == Kind.LIVE) width * 9 / 16 else width * 3 / 2
    val height = artHeight + context.dp(if (kind == Kind.LIVE) 44 else 26)
    val outerWidth = width + context.dp(10)
}

/** Shows initials until (and unless) the image loads. */
fun loadArt(image: ImageView, initials: TextView, name: String, url: String?, width: Int, height: Int) {
    initials.text = name.split(' ', '-', ':', '|').filter { it.firstOrNull()?.isLetterOrDigit() == true }
        .take(2).joinToString("") { it.take(1).uppercase() }
    initials.visibility = View.VISIBLE
    if (url.isNullOrBlank()) {
        image.dispose()
        image.setImageDrawable(null)
        return
    }
    image.load(url) {
        size(width, height)
        allowRgb565(true)
        crossfade(150)
        placeholder(null)
        listener(onSuccess = { _, _ -> initials.visibility = View.INVISIBLE })
    }
}

/** Lightweight focus and hover scale; only GPU properties are animated. */
fun View.scaleOnFocus() {
    fun scale(active: Boolean) {
        val target = if (active) 1.05f else 1f
        animate().scaleX(target).scaleY(target).setDuration(120).start()
    }
    setOnFocusChangeListener { _, focused -> scale(focused) }
    setOnHoverListener { _, event ->
        when (event.action) {
            MotionEvent.ACTION_HOVER_ENTER -> scale(true)
            MotionEvent.ACTION_HOVER_EXIT -> scale(isFocused)
        }
        false
    }
}

class CardActions(
    val scope: CoroutineScope,
    val model: MainViewModel,
    val onClick: (Title, List<Title>) -> Unit,
    val onLongClick: (Title) -> Unit
)

class CardAdapter(private val actions: CardActions) : RecyclerView.Adapter<CardAdapter.VH>() {
    private var items = emptyList<Title>()

    init { setHasStableIds(false) }

    fun submit(list: List<Title>) {
        val visible = actions.model.visibleTitles(list)
        if (visible === items) return
        items = visible
        notifyDataSetChanged()
    }

    override fun getItemCount() = items.size
    override fun getItemViewType(position: Int) = items[position].kind.ordinal

    fun refreshBadges() = notifyItemRangeChanged(0, itemCount, Unit)

    override fun onBindViewHolder(holder: VH, position: Int, payloads: MutableList<Any>) {
        if (payloads.isEmpty()) onBindViewHolder(holder, position) else showBadge(holder, items[position])
    }

    private fun showBadge(holder: VH, title: Title) {
        val downloaded = Downloads.isDownloaded(title, actions.model.catalog)
        holder.badge.visibility = if (downloaded) View.VISIBLE else View.GONE
        val url = when {
            title.kind == Kind.LIVE -> null
            title.kind == Kind.MOVIE -> title.url ?: actions.model.catalog?.streamUrl(title)
            else -> title.url
        }
        val percent = url?.let { History.percent(it) } ?: 0
        holder.progress.progress = percent
        holder.progress.visibility = if (percent > 0) View.VISIBLE else View.GONE
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_card, parent, false)
        return VH(view, Kind.values()[viewType])
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val title = items[position]
        holder.name.text = title.name
        showBadge(holder, title)
        loadArt(holder.image, holder.initials, title.name, title.image, holder.size.width, holder.size.artHeight)
        holder.itemView.setOnClickListener { actions.onClick(title, items) }
        holder.itemView.setOnLongClickListener { actions.onLongClick(title); true }
        holder.job?.cancel()
        if (title.kind == Kind.LIVE) {
            holder.programme.text = ""
            holder.job = actions.scope.launch {
                delay(350) // Skip cards that are only scrolled past
                val name = try {
                    actions.model.catalog?.programme(title).orEmpty()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    "" // Programme data is optional
                }
                holder.programme.text = name
            }
        }
    }

    override fun onViewRecycled(holder: VH) {
        holder.job?.cancel()
        holder.image.dispose()
        holder.itemView.animate().cancel()
        holder.itemView.scaleX = 1f
        holder.itemView.scaleY = 1f
    }

    class VH(view: View, kind: Kind) : RecyclerView.ViewHolder(view) {
        val size = CardSize(view.context, kind)
        val image: ImageView = view.findViewById(R.id.card_image)
        val initials: TextView = view.findViewById(R.id.card_initials)
        val name: TextView = view.findViewById(R.id.card_name)
        val programme: TextView = view.findViewById(R.id.card_programme)
        val badge: View = view.findViewById(R.id.card_badge)
        val progress: ProgressBar = view.findViewById(R.id.card_progress)
        var job: Job? = null

        init {
            view.layoutParams.width = size.width
            view.layoutParams.height = size.height
            val art = view.findViewById<View>(R.id.card_art)
            art.layoutParams.height = size.artHeight
            art.clipToOutline = true
            image.scaleType = if (kind == Kind.LIVE) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
            programme.visibility = if (kind == Kind.LIVE) View.VISIBLE else View.GONE
            view.scaleOnFocus()
        }
    }
}

/** Virtualized category rows; each row virtualizes its own cards from a shared pool. */
class RowAdapter(
    private val actions: CardActions,
    private val onHeaderClick: (Row) -> Unit
) : ListAdapter<Row, RowAdapter.VH>(Diff) {
    private val pool = RecyclerView.RecycledViewPool().apply {
        Kind.values().forEach { setMaxRecycledViews(it.ordinal, 24) }
    }
    private val scroll = HashMap<String, Parcelable?>()
    private val cardAdapters = mutableListOf<CardAdapter>()
    var onHeaderLongClick: ((Row) -> Unit)? = null
    private var version = 0

    /** Reloads every row from its start in the new order. */
    fun sortChanged() {
        version++
        scroll.clear()
        notifyDataSetChanged()
    }

    private fun save(holder: VH) { if (holder.version == version) holder.save(scroll) }

    fun refreshBadges() = cardAdapters.forEach { it.refreshBadges() }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_row, parent, false)
        return VH(view).also { holder ->
            holder.list.setRecycledViewPool(pool)
            holder.list.adapter = CardAdapter(actions).also { holder.cards = it; cardAdapters.add(it) }
        }
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val row = getItem(position)
        save(holder)
        holder.version = version
        holder.row = row
        holder.header.text = row.name
        holder.kind.text = MainViewModel.kindLabel(row.kind)
        holder.headerBar.setOnClickListener { onHeaderClick(row) }
        holder.headerBar.setOnLongClickListener { onHeaderLongClick?.invoke(row); true }
        val height = CardSize(holder.itemView.context, row.kind).height + holder.itemView.context.dp(16)
        if (holder.content.layoutParams.height != height) {
            holder.content.layoutParams.height = height
            holder.content.requestLayout()
        }
        load(holder, row)
    }

    private fun load(holder: VH, row: Row) {
        holder.job?.cancel()
        holder.status.setOnClickListener(null)
        holder.status.isClickable = false
        val ready = row.items.takeIf { !actions.model.needsSort(row) }
        if (ready != null) {
            show(holder, row, ready)
            return
        }
        holder.cards.submit(emptyList())
        holder.status.text = "Loading..."
        holder.job = actions.scope.launch {
            delay(100) // Skip rows that are only scrolled past
            try {
                show(holder, row, actions.model.items(row))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                holder.status.text = "Could not load. Select to retry."
                holder.status.setOnClickListener { load(holder, row) }
            }
        }
    }

    private fun show(holder: VH, row: Row, items: List<Title>) {
        holder.cards.submit(items)
        holder.status.text = if (items.isEmpty()) "Nothing here" else ""
        val saved = scroll[row.id]
        if (saved != null) holder.manager.onRestoreInstanceState(saved) else holder.manager.scrollToPosition(0)
    }

    override fun onViewRecycled(holder: VH) {
        holder.job?.cancel()
        save(holder)
        holder.row = null
    }

    class VH(view: View) : RecyclerView.ViewHolder(view) {
        val headerBar: View = view.findViewById(R.id.row_header)
        val header: TextView = view.findViewById(R.id.row_name)
        val kind: TextView = view.findViewById(R.id.row_kind)
        val content: View = view.findViewById(R.id.row_content)
        val list: RecyclerView = view.findViewById(R.id.row_list)
        val status: TextView = view.findViewById(R.id.row_status)
        val manager = LinearLayoutManager(view.context, LinearLayoutManager.HORIZONTAL, false)
        lateinit var cards: CardAdapter
        var row: Row? = null
        var version = 0
        var job: Job? = null

        init {
            manager.initialPrefetchItemCount = 6
            list.layoutManager = manager
            list.setHasFixedSize(true)
            list.itemAnimator = null
        }

        fun save(into: MutableMap<String, Parcelable?>) {
            row?.let { if (cards.itemCount > 0) into[it.id] = manager.onSaveInstanceState() }
        }
    }

    private object Diff : DiffUtil.ItemCallback<Row>() {
        override fun areItemsTheSame(a: Row, b: Row) = a.id == b.id
        override fun areContentsTheSame(a: Row, b: Row): Boolean {
            val x = a.items
            val y = b.items
            if (x === y) return true
            if (x == null || y == null || x.size != y.size) return false
            return x.indices.all { x[it].key == y[it].key }
        }
    }
}

/** Compact thumbnail list, used for episodes and the player drawer. */
class EntryAdapter(private val onClick: (Int) -> Unit) : RecyclerView.Adapter<EntryAdapter.VH>() {
    class Entry(val title: String, val subtitle: String, val image: String?)

    /** Text of the button beside an entry; the button is hidden when this is null. */
    var status: ((Int) -> String)? = null
    /** Runs for the button and, for remote controls, a long press on the entry. */
    var onAction: ((Int) -> Unit)? = null
    private var items = emptyList<Entry>()

    fun refreshStatus() = notifyItemRangeChanged(0, itemCount, Unit)

    override fun onBindViewHolder(holder: VH, position: Int, payloads: MutableList<Any>) {
        if (payloads.isEmpty() || payloads.any { it != Unit }) onBindViewHolder(holder, position)
        else holder.action.text = status?.invoke(position).orEmpty()
    }
    var selected = -1
        set(value) {
            val old = field
            field = value
            if (old in items.indices) notifyItemChanged(old)
            if (value in items.indices) notifyItemChanged(value)
        }

    fun submit(list: List<Entry>) { items = list; notifyDataSetChanged() }

    /** Updates changed subtitles only, which keeps the scroll position and focus. */
    fun update(list: List<Entry>) {
        val old = items
        if (old.size != list.size) { submit(list); return }
        items = list
        list.indices.forEach { if (old[it].subtitle != list[it].subtitle) notifyItemChanged(it) }
    }

    override fun getItemCount() = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_entry, parent, false))

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        holder.title.text = item.title
        holder.subtitle.text = item.subtitle
        holder.subtitle.visibility = if (item.subtitle.isEmpty()) View.GONE else View.VISIBLE
        holder.itemView.isActivated = position == selected
        holder.action.visibility = if (status == null) View.GONE else View.VISIBLE
        holder.action.text = status?.invoke(position).orEmpty()
        val act = {
            val index = holder.bindingAdapterPosition
            if (index != RecyclerView.NO_POSITION) onAction?.invoke(index)
        }
        holder.action.setOnClickListener { act() }
        holder.itemView.setOnLongClickListener { act(); onAction != null }
        val context = holder.itemView.context
        loadArt(holder.image, holder.initials, item.title, item.image, context.dp(112), context.dp(63))
        holder.itemView.setOnClickListener {
            val index = holder.bindingAdapterPosition
            if (index != RecyclerView.NO_POSITION) onClick(index)
        }
    }

    class VH(view: View) : RecyclerView.ViewHolder(view) {
        val image: ImageView = view.findViewById(R.id.entry_image)
        val initials: TextView = view.findViewById(R.id.entry_initials)
        val title: TextView = view.findViewById(R.id.entry_title)
        val subtitle: TextView = view.findViewById(R.id.entry_subtitle)
        val action: TextView = view.findViewById(R.id.entry_action)
        init { view.findViewById<View>(R.id.entry_art).clipToOutline = true }
    }
}

