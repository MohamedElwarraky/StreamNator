package com.streamnator.app.download

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.widget.EditText
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.streamnator.app.R
import com.streamnator.app.StreamNatorApp
import com.streamnator.app.parental.ParentalPrompt
import java.io.File

/** Folder selection and download prompts. Create it with the activity, before it starts. */
class DownloadUi(private val activity: AppCompatActivity) {
    private var afterFolder: (() -> Unit)? = null

    private val picker = activity.registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            activity.contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
            useFolder(uri)
        }
    }
    private val notifications = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    /** Android gives the app access only to the folder selected in the system picker. */
    fun chooseFolder(then: (() -> Unit)? = null) {
        afterFolder = then
        val options = mutableListOf<Pair<String, () -> Unit>>()
        for (folder in activity.getExternalFilesDirs(null).filterNotNull()) {
            val place = if (Environment.isExternalStorageRemovable(folder)) "SD card or USB" else "Internal storage"
            options.add("$place (${activity.getString(R.string.app_name)} app folder)" to { chooseAppFolder(folder) })
        }
        val volumes = activity.getSystemService(StorageManager::class.java).storageVolumes
        for (volume in volumes) {
            val root = volume.directory
            if (root == null || volume.state != Environment.MEDIA_MOUNTED) continue
            val name = if (volume.isPrimary) "Internal storage" else volume.getDescription(activity)
            val id = if (volume.isPrimary) "primary" else volume.uuid ?: continue
            options.add("$name (visible folder)" to { openPicker(suggestedFolder(root, id)) })
        }
        if (options.isEmpty()) {
            afterFolder = null
            toast("No download folders are available")
            return
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle("Where should downloads be saved?")
            .setItems(options.map { it.first }.toTypedArray()) { _, index -> options[index].second() }
            .create()
        dialog.show()
        dialog.listView.setSelection(0)
        dialog.listView.requestFocus()
    }

    private fun chooseAppFolder(root: File) {
        val subfolder = EditText(activity).apply {
            hint = "Optional subfolder name"
            isSingleLine = true
            isFocusable = true
            isFocusableInTouchMode = true
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle("${activity.getString(R.string.app_name)} app folder")
            .setMessage("This folder is private to ${activity.getString(R.string.app_name)}. Enter an optional subfolder name, or leave it blank.")
            .setView(subfolder)
            .setPositiveButton("Use folder", null)
            .setNegativeButton("Cancel", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val name = subfolder.text.toString().trim()
                if (name.isNotEmpty() && (
                        name == "." || name == ".." || name.any {
                            it == '/' || it == '\\' || it.code < 32
                        }
                    )) {
                    subfolder.error = "Enter one folder name"
                    return@setOnClickListener
                }
                val folder = if (name.isEmpty()) root else File(root, name)
                if ((!folder.isDirectory && !folder.mkdirs()) || !folder.isDirectory) {
                    toast("Could not create the download folder")
                    return@setOnClickListener
                }
                useFolder(Uri.fromFile(folder))
                dialog.dismiss()
            }
        }
        dialog.show()
        subfolder.requestFocus()
    }

    /** Where the picker opens: the previous folder, or Download/StreamNator when it can be created. */
    private fun suggestedFolder(root: File, volumeId: String): Uri {
        val previous = Downloads.folder?.takeIf { it.scheme == "file" && !isAppFolder(it) }?.path?.let { File(it) }
        val folder = previous?.takeIf { it.startsWith(root) } ?: File(root, "Download/StreamNator")
        val exists = folder.isDirectory || folder.mkdirs()
        val path = if (exists) folder.relativeTo(root).path else ""
        return DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "$volumeId:$path")
    }

    private fun openPicker(initial: Uri) {
        AlertDialog.Builder(activity)
            .setTitle("Select one folder")
            .setMessage(
                "On the next screen, open or create a folder such as StreamNator, tap \"Use this folder\", then Allow. " +
                    "${activity.getString(R.string.app_name)} will only be able to use that folder and what is inside it."
            )
            .setPositiveButton("Continue") { _, _ ->
                try {
                    picker.launch(initial)
                } catch (_: ActivityNotFoundException) {
                    toast("This device has no folder picker. Use a hidden app folder.")
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun isAppFolder(uri: Uri) = uri.scheme == "file" && "/Android/data/" in uri.path.orEmpty()

    private fun hasAccess(): Boolean {
        val folder = Downloads.folder ?: return false
        return isAppFolder(folder) || activity.contentResolver.persistedUriPermissions
            .any { it.uri == folder && it.isReadPermission && it.isWritePermission }
    }

    /** Also asks once to replace an app folder chosen before visible folders were available. */
    private fun shouldAskForFolder(): Boolean {
        if (!hasAccess()) return true
        if (!isAppFolder(Downloads.folder!!)) return false
        val prefs = activity.getSharedPreferences("downloads", Context.MODE_PRIVATE)
        if (prefs.getBoolean("asked_visible_folder", false)) return false
        prefs.edit().putBoolean("asked_visible_folder", true).apply()
        return true
    }

    private fun useFolder(uri: Uri) {
        Downloads.folder = uri
        // Give up access to folders that are no longer used
        val resolver = activity.contentResolver
        resolver.persistedUriPermissions.filter { it.uri != uri }.forEach {
            resolver.releasePersistableUriPermission(
                it.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        }
        afterFolder?.invoke()
        afterFolder = null
    }
    fun folderName(): String {
        val uri = Downloads.folder ?: return "No folder selected"
        if (!hasAccess()) return "Access needed: tap Change folder"
        return if (uri.scheme == "file") uri.path.orEmpty() else DocumentsContract.getTreeDocumentId(uri)
    }

    fun download(items: List<Download>) {
        if (!authorize { download(items) }) return
        if (items.isEmpty()) {
            toast("This cannot be downloaded")
            return
        }
        if (shouldAskForFolder()) {
            chooseFolder { download(items) }
            return
        }
        if (Build.VERSION.SDK_INT >= 33) notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        val added = Downloads.add(items)
        toast(if (added == 0) "Already downloaded or queued" else "Added to downloads: $added")
    }

    /** For lists, which can be very large. */
    fun confirmDownload(name: String, items: List<Download>) {
        if (!authorize { confirmDownload(name, items) }) return
        val dialog = AlertDialog.Builder(activity)
            .setTitle("Download $name?")
            .setMessage("${items.size} files. Files you already have are skipped.")
            .setPositiveButton("Download") { _, _ -> download(items) }
            .setNegativeButton("Cancel", null)
            .show()
        dismissWhenLocked(dialog)
    }

    /** The next sensible step: download, cancel, retry or delete. */
    fun act(item: Download) {
        if (!authorize { act(item) }) return
        val queued = Downloads.queued(item.url)
        val file = Downloads.find(item.url)
        when {
            queued != null -> manage(queued)
            file != null -> confirmDelete(item.title, file)
            else -> download(listOf(item))
        }
    }

    fun manage(item: Download) {
        if (!authorize { manage(item) }) return
        val builder = AlertDialog.Builder(activity).setTitle(item.title)
            .setMessage(Downloads.detailOf(item))
            .setNegativeButton("Cancel download") { _, _ -> Downloads.cancel(item) }
            .setNeutralButton("Close", null)
        if (item.state == DownloadState.FAILED) {
            builder.setPositiveButton("Retry") { _, _ -> if (hasAccess()) Downloads.retry(item) else chooseFolder { Downloads.retry(item) } }
        }
        val dialog = builder.show()
        val observer = androidx.lifecycle.Observer<Unit> {
            if (item in Downloads.queue) dialog.setMessage(Downloads.detailOf(item)) else dialog.dismiss()
        }
        Downloads.changed.observe(activity, observer)
        dismissWhenLocked(dialog) { Downloads.changed.removeObserver(observer) }
    }

    fun confirmDelete(name: String, uri: Uri) {
        if (!authorize { confirmDelete(name, uri) }) return
        val dialog = AlertDialog.Builder(activity)
            .setTitle("Delete download?")
            .setMessage(name)
            .setPositiveButton("Delete") { _, _ -> Downloads.delete(uri) }
            .setNegativeButton("Keep", null)
            .show()
        dismissWhenLocked(dialog)
    }

    private fun authorize(next: () -> Unit): Boolean {
        if (!(activity.application as StreamNatorApp).parental.unknownRequiresPin()) return true
        ParentalPrompt.unlock(activity) { if (it) next() }
        return false
    }

    private fun dismissWhenLocked(dialog: AlertDialog, onDismiss: () -> Unit = {}) {
        val session = (activity.application as StreamNatorApp).parental
        val observer = androidx.lifecycle.Observer<Unit> {
            if (session.locked) dialog.dismiss()
        }
        session.changed.observe(activity, observer)
        dialog.setOnDismissListener {
            session.changed.removeObserver(observer)
            onDismiss()
        }
    }

    private fun toast(text: String) = Toast.makeText(activity, text, Toast.LENGTH_SHORT).show()
}

