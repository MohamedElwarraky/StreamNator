package com.streamnator.app.parental

import android.text.InputType
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.streamnator.app.StreamNatorApp
import com.streamnator.app.ui.main.Catalog
import com.streamnator.app.ui.main.Kind
import com.streamnator.app.ui.main.Title
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

class ParentalSettings(private val activity: AppCompatActivity) {
    private val app = activity.application as StreamNatorApp
    private val session = app.parental

    fun open() {
        val active = app.prefs.getActivePlaylistId()
        if (active > 0) session.activate(active)
        if (session.error != null) {
            ParentalPrompt.unlock(activity) {}
            return
        }
        val controls = session.controls!!
        if (!controls.enabled) {
            AlertDialog.Builder(activity)
                .setTitle("Set parental PIN")
                .setMessage("The PIN is stored on this device. There is no in-app reset if it is forgotten. Downloaded files remain accessible to other apps.")
                .setPositiveButton("Continue") { _, _ ->
                    askPin("Enter a PIN of 4 to 8 digits") { pin ->
                        askPin("Confirm the PIN") { confirm ->
                            if (pin != confirm) {
                                message("The PINs do not match.")
                            } else {
                                activity.lifecycleScope.launch {
                                    try {
                                        withContext(Dispatchers.IO) { controls.createPin(pin) }
                                        session.notifyChanged()
                                        actions()
                                    } catch (e: IOException) {
                                        message("Could not save parental settings.")
                                    } catch (e: IllegalArgumentException) {
                                        message(e.message ?: "Invalid PIN.")
                                    } catch (e: ParentalSettingsException) {
                                        message(e.message ?: "Could not set the PIN.")
                                    }
                                }
                            }
                        }
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
        } else actions()
    }

    private fun actions() {
        val controls = session.controls ?: return
        val options = arrayOf(if (controls.unlocked) "Lock now" else "Unlock",
            "Choose protected categories", "Change PIN")
        AlertDialog.Builder(activity).setTitle("Parental controls")
            .setItems(options) { _, selected ->
                if (selected == 0 && controls.unlocked) {
                    session.lock()
                } else {
                    ParentalPrompt.unlock(activity) { unlocked ->
                        if (unlocked) when (selected) {
                            1 -> chooseKind()
                            2 -> changePin()
                        }
                    }
                }
            }.show()
    }

    private fun changePin() {
        askPin("Current PIN") { old ->
            askPin("New PIN") { new ->
                askPin("Confirm new PIN") { confirm ->
                    if (new != confirm) {
                        message("The PINs do not match.")
                    } else {
                        activity.lifecycleScope.launch {
                            try {
                                withContext(Dispatchers.IO) { session.controls!!.changePin(old, new) }
                                session.notifyChanged()
                                message("PIN changed.")
                            } catch (e: IOException) {
                                message("Could not save parental settings.")
                            } catch (e: IllegalArgumentException) {
                                message(e.message ?: "Invalid PIN.")
                            } catch (e: ParentalSettingsException) {
                                message(e.message ?: "Could not change the PIN.")
                            }
                        }
                    }
                }
            }
        }
    }

    private fun chooseKind() {
        val kinds = Kind.values()
        AlertDialog.Builder(activity).setTitle("Protected categories")
            .setItems(arrayOf("Live TV", "Movies", "Series")) { _, index ->
                loadCategories(kinds[index])
            }.show()
    }

    private fun loadCategories(kind: Kind) {
        val id = app.prefs.getActivePlaylistId()
        if (id <= 0) {
            message("Open a playlist first.")
            return
        }
        activity.lifecycleScope.launch {
            try {
                val playlist = app.database.playlistDao().getById(id)
                if (playlist == null) {
                    message("The playlist is no longer available.")
                    return@launch
                }
                val catalog = Catalog(app, app.database, playlist)
                val stored = app.database.channelDao().getByPlaylistNow(id)
                    .map { Title.from(it, catalog.isXtream) }
                    .filter { it.kind == kind && it.categoryId.isNotEmpty() }
                    .map { it.categoryId to it.categoryId }
                val provider = if (catalog.isXtream && kind != Kind.LIVE) {
                    catalog.categories(kind).map { it.categoryId to it.name }
                } else emptyList()
                val categories = (stored + provider).filter { it.first.isNotEmpty() }
                    .distinctBy { it.first }.sortedBy { it.second.lowercase() }
                if (categories.isEmpty()) {
                    message("No categories are available.")
                    return@launch
                }
                val controls = session.controls ?: return@launch
                val chosen = controls.categories(id.toString(), ParentalSession.policyKind(kind)).toMutableSet()
                AlertDialog.Builder(activity).setTitle("Select categories to protect")
                    .setMultiChoiceItems(
                        categories.map { it.second }.toTypedArray(),
                        categories.map { it.first in chosen }.toBooleanArray()
                    ) { _, index, checked ->
                        if (checked) chosen.add(categories[index].first) else chosen.remove(categories[index].first)
                    }
                    .setPositiveButton("Save") { _, _ ->
                        if (app.prefs.getActivePlaylistId() != id) {
                            message("The active playlist changed. Choose categories again.")
                        } else {
                            activity.lifecycleScope.launch {
                                try {
                                    withContext(Dispatchers.IO) {
                                        controls.setCategories(id.toString(), ParentalSession.policyKind(kind), chosen)
                                    }
                                    session.notifyChanged()
                                } catch (e: IOException) {
                                    message("Could not save parental settings.")
                                } catch (e: IllegalArgumentException) {
                                    message(e.message ?: "Invalid categories.")
                                } catch (e: ParentalSettingsException) {
                                    message(e.message ?: "Unlock parental settings first.")
                                }
                            }
                        }
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                message("Could not load categories. Check the connection and try again.")
            } catch (e: retrofit2.HttpException) {
                message("Could not load categories from the provider.")
            } catch (e: android.database.SQLException) {
                message("Could not load categories from the playlist.")
            }
        }
    }

    private fun askPin(title: String, onValue: (String) -> Unit) {
        val input = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            hint = "PIN"
        }
        AlertDialog.Builder(activity).setTitle(title).setView(input)
            .setPositiveButton("Continue") { _, _ -> onValue(input.text.toString()) }
            .setNegativeButton("Cancel", null).show()
        input.requestFocus()
    }

    private fun message(text: String) {
        Toast.makeText(activity, text, Toast.LENGTH_LONG).show()
    }
}
