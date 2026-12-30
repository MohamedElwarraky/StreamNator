package com.streamnator.app.download

import android.os.Bundle
import android.text.format.Formatter
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.streamnator.app.R
import com.streamnator.app.parental.ParentalPrompt
import com.streamnator.app.ui.main.EntryAdapter
import com.streamnator.app.ui.player.PlayerActivity
import com.streamnator.app.ui.player.PlayerQueue

/** Queued downloads followed by every video in the download folder. Works offline. */
class DownloadsActivity : AppCompatActivity() {
    private val ui = DownloadUi(this)
    private var queue = emptyList<Download>()
    private var files = emptyList<Storage.Entry>()
    private val adapter = EntryAdapter(::open)
    private val prefs by lazy { getSharedPreferences("downloads", MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ParentalPrompt.protectScreen(this) { initialize() }
    }

    private fun initialize() {
        setContentView(R.layout.activity_downloads)
        findViewById<View>(R.id.btn_back).setOnClickListener { finish() }
        findViewById<View>(R.id.downloads_sort).setOnClickListener { chooseSort() }
        findViewById<View>(R.id.downloads_change).setOnClickListener { ui.chooseFolder() }
        findViewById<RecyclerView>(R.id.downloads_list).apply {
            layoutManager = LinearLayoutManager(this@DownloadsActivity)
            itemAnimator = null
            adapter = this@DownloadsActivity.adapter
        }
        adapter.status = { index -> queue.getOrNull(index)?.let { Downloads.statusOf(it) } ?: "\u2715" }
        adapter.onAction = { index ->
            val item = queue.getOrNull(index)
            if (item != null) ui.manage(item)
            else files.getOrNull(index - queue.size)?.let { ui.confirmDelete(Downloads.displayName(it), it.uri) }
        }
        Downloads.changed.observe(this) { if (queue == Downloads.queue.toList()) adapter.update(entries()) else show() }
        Downloads.libraryChanged.observe(this) { show() }
        show()
    }

    override fun onStart() {
        super.onStart()
        Downloads.scan()
        Downloads.resume()
    }

    private fun show() {
        queue = Downloads.queue.toList()
        files = sorted(Downloads.files)
        adapter.submit(entries())
        findViewById<TextView>(R.id.downloads_folder).text = ui.folderName()
        findViewById<TextView>(R.id.downloads_message).text =
            if (queue.isEmpty() && files.isEmpty()) "No downloads in this folder" else ""
    }

    private fun entries() = queue.map {
        EntryAdapter.Entry(it.title, "${it.folder}\n${Downloads.detailOf(it)}", null)
    } + files.map {
        val size = Formatter.formatShortFileSize(this, it.size)
        val details = listOf(it.folder, size).filter { text -> text.isNotEmpty() }
        EntryAdapter.Entry(Downloads.displayName(it), details.joinToString("  -  "), null)
    }

    private fun sorted(list: List<Storage.Entry>) = when (prefs.getInt("sort", 0)) {
        1 -> list.sortedBy { Downloads.sortName(it.name) }
        2 -> list.sortedByDescending { Downloads.sortName(it.name) }
        3 -> list.sortedByDescending { it.modified }
        4 -> list.sortedBy { it.modified }
        5 -> list.sortedByDescending { it.size }
        else -> list
    }

    private fun chooseSort() {
        val names = arrayOf("Folder", "Name (A-Z)", "Name (Z-A)", "Newest first", "Oldest first", "Largest first")
        AlertDialog.Builder(this)
            .setTitle(R.string.sort)
            .setSingleChoiceItems(names, prefs.getInt("sort", 0)) { dialog, index ->
                prefs.edit().putInt("sort", index).apply()
                dialog.dismiss()
                show()
                findViewById<RecyclerView>(R.id.downloads_list).scrollToPosition(0)
            }
            .show()
    }

    private fun open(index: Int) {
        queue.getOrNull(index)?.let { ui.manage(it); return }
        val file = files.getOrNull(index - queue.size) ?: return
        val siblings = Downloads.files.filter { it.folder == file.folder }
        PlayerQueue.set(
            siblings.map { PlayerQueue.Item(Downloads.displayName(it), "", null, it.uri.toString(), 0) },
            siblings.indexOf(file), live = false, autoNext = file.folder.startsWith("Series")
        )
        PlayerActivity.start(this, -1)
    }
}

