package com.streamnator.app.history

import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.streamnator.app.R
import com.streamnator.app.parental.ParentalPrompt
import com.streamnator.app.ui.main.EntryAdapter

/** Everything watched, newest first, with the time it was watched and where it stopped. */
class HistoryActivity : AppCompatActivity() {
    private var entries = emptyList<HistoryEntry>()
    private val adapter = EntryAdapter { index -> entries.getOrNull(index)?.let { History.play(this, it) } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ParentalPrompt.protectScreen(this) { initialize() }
    }

    private fun initialize() {
        setContentView(R.layout.activity_history)
        findViewById<View>(R.id.btn_back).setOnClickListener { finish() }
        findViewById<View>(R.id.history_clear).setOnClickListener { confirmClear() }
        findViewById<RecyclerView>(R.id.history_list).apply {
            layoutManager = LinearLayoutManager(this@HistoryActivity)
            itemAnimator = null
            adapter = this@HistoryActivity.adapter
        }
        adapter.status = { "\u2715" }
        adapter.onAction = { index -> entries.getOrNull(index)?.let { confirmRemove(it) } }
        History.changed.observe(this) { show() }
        show()
    }

    private fun show() {
        entries = History.all()
        adapter.submit(entries.map {
            val episode = if (it.item.series.isEmpty()) "" else "${it.item.subtitle}  ${it.item.title}"
            val details = listOf(episode, History.progressText(it), History.dateText(it))
            EntryAdapter.Entry(it.name, details.filter { text -> text.isNotBlank() }.joinToString("\n"), it.item.image)
        })
        findViewById<TextView>(R.id.history_message).visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE
        findViewById<View>(R.id.history_clear).visibility = if (entries.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun confirmRemove(entry: HistoryEntry) {
        AlertDialog.Builder(this)
            .setTitle("Remove from history?")
            .setMessage(entry.name)
            .setPositiveButton("Remove") { _, _ -> History.remove(entry.key) }
            .setNegativeButton("Keep", null)
            .show()
    }

    private fun confirmClear() {
        AlertDialog.Builder(this)
            .setTitle("Clear all watch history?")
            .setMessage("Saved resume positions will also be removed.")
            .setPositiveButton("Clear") { _, _ -> History.clear() }
            .setNegativeButton("Cancel", null)
            .show()
    }
}

