package com.streamnator.app.download

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.File
import java.io.IOException

/** The download folder: an app folder (file://) or one chosen in the system picker (content://). */
class Storage(context: Context, private val root: Uri) {
    class Entry(val uri: Uri, val name: String, val folder: String, val size: Long, val isDirectory: Boolean,
        val modified: Long = 0)

    private val resolver = context.contentResolver
    private val isFile = root.scheme == "file"
    private val rootDocument: Uri = if (isFile) root
    else DocumentsContract.buildDocumentUriUsingTree(root, DocumentsContract.getTreeDocumentId(root))

    /** All files, a few folder levels deep. */
    fun files(): List<Entry> {
        val found = ArrayList<Entry>()
        fun visit(directory: Uri, path: String, depth: Int) {
            for (entry in children(directory, path)) {
                if (found.size >= MAX_FILES) return
                if (!entry.isDirectory) found.add(entry)
                else if (depth < MAX_DEPTH) visit(entry.uri, "$path/${entry.name}".trim('/'), depth + 1)
            }
        }
        visit(rootDocument, "", 0)
        return found
    }

    /** The files directly in the download folder. */
    fun rootFiles(): List<Entry> = children(rootDocument, "").filter { !it.isDirectory }

    fun readText(uri: Uri): String = resolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
        ?: throw IOException("Could not read the file")

    /** Creates or replaces a file directly in the download folder. */
    fun writeText(name: String, text: String) {
        val uri = rootFiles().find { it.name == name }?.uri ?: create(rootDocument, name, false)
        val output = resolver.openOutputStream(uri, "wt") ?: throw IOException("Could not write to the folder")
        output.bufferedWriter().use { it.write(text) }
    }

    fun find(folder: String, name: String): Entry? {
        var directory = rootDocument
        for (part in folder.split('/')) {
            directory = children(directory, "").find { it.isDirectory && it.name == part }?.uri ?: return null
        }
        return children(directory, folder).find { !it.isDirectory && it.name == name }
    }

    fun findOrCreate(folder: String, name: String): Entry {
        var directory = rootDocument
        for (part in folder.split('/')) {
            directory = children(directory, "").find { it.isDirectory && it.name == part }?.uri
                ?: create(directory, part, true)
        }
        return children(directory, folder).find { !it.isDirectory && it.name == name }
            ?: Entry(create(directory, name, false), name, folder, 0, false)
    }

    fun rename(uri: Uri, name: String) {
        if (isFile) {
            val file = File(uri.path!!)
            if (!file.renameTo(File(file.parentFile, name))) throw IOException("Rename failed")
        } else {
            DocumentsContract.renameDocument(resolver, uri, name) ?: throw IOException("Rename failed")
        }
    }

    fun delete(uri: Uri): Boolean =
        if (isFile) File(uri.path!!).delete() else DocumentsContract.deleteDocument(resolver, uri)

    private fun create(directory: Uri, name: String, isDirectory: Boolean): Uri {
        if (isFile) {
            val file = File(directory.path!!, name)
            val created = if (isDirectory) file.mkdirs() else file.createNewFile()
            if (!created) throw IOException("Could not write to the folder")
            return Uri.fromFile(file)
        }
        val type = if (isDirectory) Document.MIME_TYPE_DIR else "application/octet-stream"
        return DocumentsContract.createDocument(resolver, directory, type, name)
            ?: throw IOException("Could not write to the folder")
    }

    private fun children(directory: Uri, path: String): List<Entry> {
        if (isFile) {
            val files = File(directory.path!!).listFiles() ?: throw IOException("Folder unavailable")
            return files.map { Entry(Uri.fromFile(it), it.name, path, it.length(), it.isDirectory, it.lastModified()) }
        }
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(root, DocumentsContract.getDocumentId(directory))
        val columns = arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE,
            Document.COLUMN_LAST_MODIFIED
        )
        val cursor = resolver.query(uri, columns, null, null, null) ?: throw IOException("Folder unavailable")
        return cursor.use {
            val entries = ArrayList<Entry>(it.count)
            while (it.moveToNext()) {
                entries.add(
                    Entry(
                        DocumentsContract.buildDocumentUriUsingTree(root, it.getString(0)),
                        it.getString(1).orEmpty(), path, if (it.isNull(3)) 0 else it.getLong(3),
                        it.getString(2) == Document.MIME_TYPE_DIR,
                        if (it.isNull(4)) 0 else it.getLong(4)
                    )
                )
            }
            entries
        }
    }

    private companion object {
        const val MAX_DEPTH = 4
        const val MAX_FILES = 20_000
    }
}

