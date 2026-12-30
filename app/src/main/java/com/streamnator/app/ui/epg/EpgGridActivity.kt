package com.streamnator.app.ui.epg

import android.os.Bundle
import android.database.SQLException
import android.util.Log
import android.text.InputType
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.EditText
import android.widget.Toast
import android.widget.TwoLineListItem
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.ListView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.streamnator.app.R
import com.streamnator.app.StreamNatorApp
import com.streamnator.app.parental.ParentalPrompt
import com.streamnator.app.data.db.EpgSourceEntity
import com.streamnator.app.data.db.ChannelEntity
import com.streamnator.app.data.network.ApiClient
import com.streamnator.app.data.prefs.PreferencesHelper
import com.streamnator.app.data.repository.EpgRepository
import com.streamnator.app.data.repository.XtreamGuide
import com.streamnator.app.domain.model.EpgProgram
import com.google.gson.JsonParseException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import retrofit2.HttpException
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class EpgGridActivity : AppCompatActivity() {
    private lateinit var epgRepo: EpgRepository
    private lateinit var status: TextView
    private lateinit var list: RecyclerView
    private val adapter = EpgAdapter(::showReminderMenu)
    private val overviewAdapter = ProviderOverviewAdapter { channel ->
        overviewMode = false
        providerChannel = channel
        loadEpg()
    }
    private var sources = emptyList<EpgSourceEntity>()
    private var sourceSignature: List<Pair<Long, String>>? = null
    private var loadJob: Job? = null
    private var providerChannel: ChannelEntity? = null
    private var overviewMode = false
    private var overviewPage = 0
    private var overviewChannels = emptyList<ChannelEntity>()
    private var overviewPlaylistId = -1L

    private data class ChannelChoice(val label: String, val channel: ChannelEntity) {
        override fun toString() = label
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ParentalPrompt.protectScreen(this) { initialize() }
    }

    override fun onResume() {
        super.onResume()
        if (::status.isInitialized && overviewMode && overviewPlaylistId > 0 &&
            overviewPlaylistId != (application as StreamNatorApp).prefs.getActivePlaylistId()
        ) {
            loadJob?.cancel()
            overviewChannels = emptyList()
            overviewAdapter.submitList(emptyList())
            findViewById<View>(R.id.btn_guide_previous).isEnabled = false
            findViewById<View>(R.id.btn_guide_next).isEnabled = false
            status.setText(R.string.guide_no_provider)
        }
    }

    private fun initialize() {
        setContentView(R.layout.activity_epg)

        epgRepo = EpgRepository((application as StreamNatorApp).database, this)
        status = findViewById(R.id.epg_status)
        list = findViewById<RecyclerView>(R.id.epg_list).apply {
            layoutManager = LinearLayoutManager(this@EpgGridActivity)
            adapter = this@EpgGridActivity.adapter
        }
        findViewById<View>(R.id.btn_today).setOnClickListener { loadEpg() }
        findViewById<View>(R.id.btn_back).setOnClickListener { finish() }
        findViewById<View>(R.id.btn_epg_sources).setOnClickListener { showSources() }
        findViewById<View>(R.id.btn_provider_channels).setOnClickListener { showProviderChannels() }
        findViewById<View>(R.id.btn_xmltv).setOnClickListener {
            overviewMode = false
            providerChannel = null
            loadEpg()
        }
        findViewById<View>(R.id.btn_now_next).setOnClickListener { openOverview() }
        findViewById<View>(R.id.btn_guide_previous).setOnClickListener {
            if (overviewPage > 0) { overviewPage--; loadEpg() }
        }
        findViewById<View>(R.id.btn_guide_next).setOnClickListener {
            if ((overviewPage + 1) * OVERVIEW_PAGE_SIZE < overviewChannels.size) {
                overviewPage++
                loadEpg()
            }
        }
        epgRepo.getEpgSources().observe(this) { updated ->
            sources = updated
            val signature = updated.map { it.id to it.url }.sortedBy { it.first }
            if (sourceSignature != signature) {
                sourceSignature = signature
                if (providerChannel == null && !overviewMode) loadEpg()
            }
        }
    }

    private fun showProviderChannels() {
        lifecycleScope.launch {
            val db = (application as StreamNatorApp).database
            val id = PreferencesHelper(this@EpgGridActivity).getActivePlaylistId()
            val channels = try {
                val playlist = db.playlistDao().getById(id)
                if (playlist?.type != "xtream") emptyList()
                else db.channelDao().getByPlaylistNow(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: SQLException) {
                Log.w("EpgGridActivity", "Channel lookup failed: ${e.javaClass.simpleName}")
                Toast.makeText(this@EpgGridActivity, R.string.guide_provider_failed, Toast.LENGTH_SHORT).show()
                return@launch
            } catch (e: IllegalStateException) {
                Log.w("EpgGridActivity", "Channel lookup failed: ${e.javaClass.simpleName}")
                Toast.makeText(this@EpgGridActivity, R.string.guide_provider_failed, Toast.LENGTH_SHORT).show()
                return@launch
            }
            if (channels.isEmpty()) {
                Toast.makeText(this@EpgGridActivity, R.string.guide_no_provider, Toast.LENGTH_SHORT).show()
                return@launch
            }
            val choices = channels.map { ChannelChoice("${it.groupTitle} — ${it.name}", it) }
            val items = ArrayAdapter(this@EpgGridActivity, android.R.layout.simple_list_item_1, choices)
            val search = EditText(this@EpgGridActivity).apply {
                hint = getString(R.string.guide_channel_filter)
                inputType = InputType.TYPE_CLASS_TEXT
            }
            val list = ListView(this@EpgGridActivity).apply {
                adapter = items
                isFocusable = true
            }
            val content = LinearLayout(this@EpgGridActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(search)
                addView(list, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, (360 * resources.displayMetrics.density).toInt()
                ))
            }
            search.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    items.filter.filter(s)
                }
                override fun afterTextChanged(s: Editable?) {}
            })
            val dialog = AlertDialog.Builder(this@EpgGridActivity)
                .setTitle(R.string.guide_provider_channels)
                .setView(content)
                .setNegativeButton(android.R.string.cancel, null)
                .create()
            list.setOnItemClickListener { _, _, position, _ ->
                overviewMode = false
                providerChannel = items.getItem(position)?.channel
                dialog.dismiss()
                loadEpg()
            }
            dialog.show()
        }
    }

    private fun showSources() {
        val displayed = sources.toList()
        val choices = listOf(getString(R.string.guide_add_source)) + displayed.map {
            getString(R.string.guide_remove_source, it.url.toHttpUrlOrNull()?.host ?: "XMLTV")
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.guide_sources)
            .setItems(choices.toTypedArray()) { _, index ->
                if (index == 0) showAddSource()
                else {
                    val source = displayed[index - 1]
                    AlertDialog.Builder(this)
                        .setMessage(choices[index] + "?")
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            lifecycleScope.launch {
                                try {
                                    epgRepo.removeEpgSource(source)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    Toast.makeText(this@EpgGridActivity, R.string.guide_source_failed, Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                        .show()
                    }
            }
            .show()
    }

    private fun showAddSource() {
        val input = EditText(this).apply {
            hint = getString(R.string.guide_source_url)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.guide_add_source)
            .setView(input)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val url = input.text.toString().trim()
                if (url.toHttpUrlOrNull() == null) {
                    input.error = getString(R.string.guide_invalid_url)
                } else {
                    dialog.dismiss()
                    lifecycleScope.launch {
                        try {
                            epgRepo.addEpgSource(url)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Toast.makeText(this@EpgGridActivity, R.string.guide_source_failed, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        }
        dialog.show()
    }

    private fun loadEpg() {
        loadJob?.cancel()
        val previous = findViewById<View>(R.id.btn_guide_previous)
        val next = findViewById<View>(R.id.btn_guide_next)
        previous.visibility = if (overviewMode) View.VISIBLE else View.GONE
        next.visibility = if (overviewMode) View.VISIBLE else View.GONE
        if (overviewMode) {
            list.adapter = overviewAdapter
            loadOverview()
            return
        }
        list.adapter = adapter
        val selectedChannel = providerChannel
        if (selectedChannel != null) {
            loadProviderEpg(selectedChannel)
            return
        }
        val selectedSources = sources.toList()
        if (selectedSources.isEmpty()) {
            adapter.submitList(emptyList())
            status.setText(R.string.guide_no_sources)
            return
        }
        status.setText(R.string.loading)
        loadJob = lifecycleScope.launch {
            val programmes = mutableListOf<EpgProgram>()
            var failures = 0
            for (source in selectedSources) {
                try {
                    programmes.addAll(epgRepo.fetchEpg(source))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failures++
                    Log.w("EpgGridActivity", "Guide source failed: ${e.javaClass.simpleName}")
                }
            }
            val upcoming = programmes.filter { it.endTime > System.currentTimeMillis() }
            adapter.submitList(upcoming)
            status.text = when {
                failures > 0 -> getString(R.string.guide_load_failed)
                upcoming.isEmpty() -> getString(R.string.guide_empty)
                else -> ""
            }
        }
    }

    private fun openOverview() {
        loadJob?.cancel()
        overviewMode = true
        overviewChannels = emptyList()
        overviewPage = 0
        providerChannel = null
        list.adapter = overviewAdapter
        overviewAdapter.submitList(emptyList())
        findViewById<View>(R.id.btn_guide_previous).visibility = View.GONE
        findViewById<View>(R.id.btn_guide_next).visibility = View.GONE
        status.setText(R.string.loading)
        loadJob = lifecycleScope.launch {
            try {
                val app = application as StreamNatorApp
                val id = app.prefs.getActivePlaylistId()
                val playlist = app.database.playlistDao().getById(id)
                val channels = if (playlist?.type == "xtream") {
                    app.database.channelDao().getByPlaylistNow(id)
                } else emptyList()
                if (id != app.prefs.getActivePlaylistId() || !overviewMode) return@launch
                if (channels.isEmpty()) {
                    status.setText(R.string.guide_no_provider)
                    return@launch
                }
                overviewPlaylistId = id
                overviewChannels = channels
                loadEpg()
            } catch (e: CancellationException) {
                throw e
            } catch (e: SQLException) {
                providerFailure(e)
            } catch (e: IllegalStateException) {
                providerFailure(e)
            }
        }
    }

    private fun loadOverview() {
        val channels = overviewChannels
        val start = overviewPage * OVERVIEW_PAGE_SIZE
        if (start !in channels.indices) {
            overviewAdapter.submitList(emptyList())
            status.setText(R.string.guide_no_provider)
            return
        }
        val page = channels.subList(start, minOf(start + OVERVIEW_PAGE_SIZE, channels.size))
        findViewById<View>(R.id.btn_guide_previous).isEnabled = overviewPage > 0
        findViewById<View>(R.id.btn_guide_next).isEnabled = start + page.size < channels.size
        overviewAdapter.submitList(emptyList())
        status.setText(R.string.loading)
        loadJob = lifecycleScope.launch {
            try {
                val app = application as StreamNatorApp
                val id = overviewPlaylistId
                require(id == app.prefs.getActivePlaylistId())
                val playlist = requireNotNull(app.database.playlistDao().getById(id))
                require(playlist.type == "xtream")
                val api = ApiClient.createXtreamApi(
                    requireNotNull(playlist.xtreamHost), playlist.userAgent ?: "StreamNator/1.0"
                )
                val user = requireNotNull(playlist.xtreamUser)
                val password = requireNotNull(playlist.xtreamPass)
                val now = System.currentTimeMillis()
                val results = coroutineScope {
                    page.map { channel ->
                        async {
                            try {
                                val streamId = requireNotNull(XtreamGuide.streamId(channel.url))
                                val response = api.getShortEpg(user, password, streamId, limit = 4)
                                val programmes = withContext(Dispatchers.Default) {
                                    XtreamGuide.parse(response, channel.name)
                                }
                                val (current, next) = XtreamGuide.nowAndNext(programmes, now)
                                ProviderOverview(channel, current, next)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                if (e !is IOException && e !is HttpException &&
                                    e !is JsonParseException && e !is IllegalArgumentException &&
                                    e !is IllegalStateException) throw e
                                Log.w("EpgGridActivity", "Channel guide failed: ${e.javaClass.simpleName}")
                                ProviderOverview(channel, null, null, failed = true)
                            }
                        }
                    }.awaitAll()
                }
                if (id != app.prefs.getActivePlaylistId() || !overviewMode) {
                    overviewAdapter.submitList(emptyList())
                    overviewChannels = emptyList()
                    status.setText(R.string.guide_no_provider)
                    return@launch
                }
                overviewAdapter.submitList(results)
                status.text = getString(
                    if (results.any { it.failed }) R.string.guide_overview_partial else R.string.guide_overview_page,
                    start + 1, start + page.size, channels.size
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: SQLException) {
                providerFailure(e)
            } catch (e: IllegalArgumentException) {
                providerFailure(e)
            } catch (e: IllegalStateException) {
                providerFailure(e)
            }
        }
    }

    companion object {
        private const val OVERVIEW_PAGE_SIZE = 10
    }

    private fun loadProviderEpg(channel: ChannelEntity) {
        adapter.submitList(emptyList())
        status.setText(R.string.loading)
        loadJob = lifecycleScope.launch {
            try {
                val db = (application as StreamNatorApp).database
                val activeId = PreferencesHelper(this@EpgGridActivity).getActivePlaylistId()
                require(activeId == channel.playlistId)
                val playlist = requireNotNull(db.playlistDao().getById(activeId))
                require(playlist.type == "xtream")
                val host = requireNotNull(playlist.xtreamHost)
                val user = requireNotNull(playlist.xtreamUser)
                val pass = requireNotNull(playlist.xtreamPass)
                val streamId = requireNotNull(XtreamGuide.streamId(channel.url))
                val api = ApiClient.createXtreamApi(host, playlist.userAgent ?: "StreamNator/1.0")
                val response = api.getShortEpg(user, pass, streamId)
                val upcoming = XtreamGuide.parse(response, channel.name)
                    .filter { it.endTime > System.currentTimeMillis() }
                adapter.submitList(upcoming)
                status.text = if (upcoming.isEmpty()) {
                    "${channel.name}: ${getString(R.string.guide_empty)}"
                } else channel.name
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                providerFailure(e)
            } catch (e: HttpException) {
                providerFailure(e)
            } catch (e: JsonParseException) {
                providerFailure(e)
            } catch (e: SQLException) {
                providerFailure(e)
            } catch (e: IllegalArgumentException) {
                providerFailure(e)
            } catch (e: IllegalStateException) {
                providerFailure(e)
            }
        }
    }

    private fun providerFailure(error: Exception) {
        Log.w("EpgGridActivity", "Provider guide failed: ${error.javaClass.simpleName}")
        status.setText(R.string.guide_provider_failed)
    }

    private fun showReminderMenu(program: EpgProgram) {
        if (program.startTime <= System.currentTimeMillis()) {
            Toast.makeText(this, R.string.guide_program_started, Toast.LENGTH_SHORT).show()
            return
        }
        val action = if (GuideReminders.contains(program)) R.string.guide_cancel_reminder
                     else R.string.guide_remind
        AlertDialog.Builder(this)
            .setTitle(program.title)
            .setItems(arrayOf(getString(action))) { _, _ ->
                if (program.startTime <= System.currentTimeMillis()) {
                    Toast.makeText(this, R.string.guide_program_started, Toast.LENGTH_SHORT).show()
                } else {
                    val added = GuideReminders.toggle(program)
                    Toast.makeText(this, if (added) R.string.guide_reminder_set
                                   else R.string.guide_reminder_cancelled, Toast.LENGTH_SHORT).show()
                }
            }
            .show()
    }
}

private data class ProviderOverview(
    val channel: ChannelEntity,
    val current: EpgProgram?,
    val next: EpgProgram?,
    val failed: Boolean = false
)

private class ProviderOverviewAdapter(
    private val onClick: (ChannelEntity) -> Unit
) : RecyclerView.Adapter<ProviderOverviewAdapter.VH>() {
    private var items = emptyList<ProviderOverview>()

    fun submitList(list: List<ProviderOverview>) {
        items = list
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val view = LayoutInflater.from(parent.context).inflate(android.R.layout.simple_list_item_2, parent, false)
        view.isFocusable = true
        view.isFocusableInTouchMode = true
        return VH(view)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        (holder.itemView as TwoLineListItem).apply {
            val unavailable = context.getString(R.string.guide_not_available)
            text1.text = item.channel.name
            text2.text = if (item.failed) context.getString(R.string.guide_provider_failed) else listOf(
                context.getString(R.string.guide_current, item.current?.title ?: unavailable),
                context.getString(R.string.guide_next, item.next?.title ?: unavailable)
            ).joinToString("  ·  ")
            setOnClickListener { onClick(item.channel) }
        }
    }

    override fun getItemCount() = items.size
    class VH(view: View) : RecyclerView.ViewHolder(view)
}

class EpgAdapter(private val onClick: (EpgProgram) -> Unit) : RecyclerView.Adapter<EpgAdapter.VH>() {
    private var items = listOf<EpgProgram>()
    private val dateFormat = SimpleDateFormat("EEE d MMM HH:mm", Locale.getDefault())

    fun submitList(list: List<EpgProgram>) {
        items = list.sortedBy { it.startTime }
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val view = LayoutInflater.from(parent.context).inflate(android.R.layout.simple_list_item_2, parent, false)
        view.isFocusable = true
        view.isFocusableInTouchMode = true
        return VH(view)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val program = items[position]
        (holder.itemView as TwoLineListItem).apply {
            text1.text = "${dateFormat.format(Date(program.startTime))} - ${program.title}"
            text2.text = listOf(program.channelId, program.description).filter { it.isNotBlank() }.joinToString(" — ")
            setOnClickListener { onClick(program) }
        }
    }

    override fun getItemCount() = items.size

    class VH(view: View) : RecyclerView.ViewHolder(view)
}
