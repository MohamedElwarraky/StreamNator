package com.streamnator.app.parental

import android.text.InputType
import android.widget.EditText
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.streamnator.app.StreamNatorApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

object ParentalPrompt {
    fun protectScreen(activity: AppCompatActivity, show: () -> Unit) {
        val app = activity.application as StreamNatorApp
        val active = app.prefs.getActivePlaylistId()
        if (active > 0) app.parental.activate(active)
        unlock(activity) { allowed ->
            if (!allowed) {
                activity.finish()
                return@unlock
            }
            show()
            val session = (activity.application as StreamNatorApp).parental
            session.changed.observe(activity) {
                if (session.locked) activity.finish()
            }
        }
    }

    fun unlock(activity: AppCompatActivity, result: (Boolean) -> Unit) {
        val session = (activity.application as StreamNatorApp).parental
        if (!session.unknownRequiresPin()) {
            result(true)
            return
        }
        if (session.error != null) {
            AlertDialog.Builder(activity)
                .setTitle("Parental controls unavailable")
                .setMessage("Content is locked because parental settings could not be read.")
                .setPositiveButton("OK") { _, _ -> result(false) }
                .setCancelable(false)
                .show()
            return
        }
        val pin = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            hint = "PIN"
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle("Parental controls")
            .setMessage("Enter your PIN")
            .setView(pin)
            .setPositiveButton("Unlock", null)
            .setNegativeButton("Cancel") { _, _ -> result(false) }
            .setCancelable(false)
            .create()
        dialog.setOnShowListener {
            val button = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            button.setOnClickListener {
                button.isEnabled = false
                val value = pin.text.toString()
                activity.lifecycleScope.launch {
                    val valid = withContext(Dispatchers.Default) {
                        try {
                            session.controls!!.unlock(value)
                        } catch (_: IllegalArgumentException) {
                            false
                        }
                    }
                    if (valid && !session.unknownRequiresPin()) {
                        session.notifyChanged()
                        dialog.dismiss()
                        result(true)
                    } else {
                        pin.error = "The PIN is incorrect."
                        button.isEnabled = true
                    }
                }
            }
        }
        dialog.show()
        pin.requestFocus()
    }
}
