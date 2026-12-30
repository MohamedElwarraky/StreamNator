package com.streamnator.app.parental

import android.content.Context
import androidx.lifecycle.MutableLiveData
import com.streamnator.app.ui.main.Kind
import com.streamnator.app.ui.main.Title
import com.streamnator.app.ui.player.PlayerQueue
import java.io.File
import java.io.IOException

/** Device-local session and in-memory evidence for the active playlist. */
class ParentalSession(context: Context) {
    val changed = MutableLiveData<Unit>()
    val catalog = ParentalCatalog()
    val controls: ParentalControls?
    val error: String?
    @Volatile private var account: Long? = null

    init {
        var failure: String? = null
        controls = try {
            ParentalControls(ParentalFileStore(File(context.filesDir, "parental.json")))
        } catch (e: ParentalSettingsException) {
            failure = e.message ?: "Parental settings are invalid."
            null
        } catch (e: IOException) {
            failure = "Parental settings could not be read."
            null
        }
        error = failure
    }

    val locked: Boolean get() = error != null || (controls?.let { it.enabled && !it.unlocked } == true)

    fun activate(playlistId: Long) {
        if (account == playlistId) return
        if (account != null) controls?.lock()
        account = playlistId
        catalog.reset(playlistId)
        notifyChanged()
    }

    fun lock() {
        controls?.lock()
        notifyChanged()
    }

    fun notifyChanged() {
        changed.value = Unit
    }

    fun categoryRequiresPin(playlistId: Long, kind: Kind, category: String): Boolean =
        requires(playlistId, kind, category.takeIf {
            playlistId == account && catalog.containsCategory(playlistId, policyKind(kind), it)
        })

    fun titleRequiresPin(playlistId: Long, title: Title): Boolean {
        val category = catalog.category(playlistId, policyKind(title.kind), title.id)
            ?.takeIf { title.categoryId.isEmpty() || title.categoryId == it }
        return requires(playlistId, title.kind, category)
    }

    fun itemRequiresPin(playlistId: Long, kind: Kind, item: PlayerQueue.Item): Boolean =
        requires(playlistId, kind, catalog.urlCategory(playlistId, policyKind(kind), item.url))

    fun unknownRequiresPin(): Boolean = error != null ||
        controls?.requiresPin(null, null, null, false) == true

    private fun requires(playlistId: Long, kind: Kind, category: String?): Boolean {
        if (error != null) return true
        return controls?.requiresPin(
            playlistId.takeIf { it == account }?.toString(), policyKind(kind),
            category, category != null
        ) == true
    }

    companion object {
        fun policyKind(kind: Kind) = when (kind) {
            Kind.LIVE -> "LIVE"
            Kind.MOVIE -> "Movies"
            Kind.SERIES -> "Series"
        }
    }
}
