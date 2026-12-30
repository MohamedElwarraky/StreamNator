package com.streamnator.app.update

import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

internal fun updateFolder(url: String): HttpUrl =
    url.toHttpUrlOrNull()?.takeIf {
        it.isHttps && it.username.isEmpty() && it.password.isEmpty() &&
            it.query == null && it.fragment == null
    }?.newBuilder()?.addPathSegments("StreamNator/updates/")?.build()
        ?: throw UpdateException("The update WebDAV address must be HTTPS without credentials.")

class KoofrUpdates(url: String, user: String, password: String) {
    private val base = updateFolder(url)
    private val auth: String

    init {
        if (user.isBlank() || password.isBlank()) {
            throw UpdateException("Configure and save the Koofr sync settings first.")
        }
        auth = Credentials.basic(user, password, Charsets.UTF_8)
    }

    private fun get(name: String): Response {
        val request = Request.Builder().url(base.newBuilder().addPathSegment(name).build())
            .header("Authorization", auth).get().build()
        val response = try {
            client.newCall(request).execute()
        } catch (_: IOException) {
            throw UpdateException("Could not connect to the update server.")
        }
        if (response.code != 200) {
            val code = response.code
            response.close()
            throw UpdateException(when (code) {
                401, 403 -> "Koofr sign-in failed. Check the sync settings."
                404 -> "The update file was not found on Koofr."
                else -> "The update server returned HTTP $code."
            })
        }
        return response
    }

    fun manifest(): UpdateArtifact {
        try {
            get("updates.json").use { response ->
                val body = response.body ?: throw UpdateException("The update manifest is empty.")
                val bytes = ByteArrayOutputStream()
                body.byteStream().use { input ->
                    val buffer = ByteArray(8192)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (bytes.size() + count > 65536) throw UpdateException("The update manifest is too large.")
                        bytes.write(buffer, 0, count)
                    }
                }
                return UpdateManifest.parse(bytes.toString(Charsets.UTF_8.name()))
            }
        } catch (_: IOException) {
            throw UpdateException("Could not read the update manifest.")
        }
    }

    fun download(artifact: UpdateArtifact, destination: File) {
        try {
            get(artifact.filename).use { response ->
                val body = response.body ?: throw UpdateException("The update file is empty.")
                body.byteStream().use { input ->
                    destination.outputStream().use { output ->
                        UpdateStream.copy(input, output, artifact)
                    }
                }
            }
        } catch (_: IOException) {
            throw UpdateException("Could not download or save the update.")
        }
    }

    object UpdateStream {
        fun copy(input: InputStream, output: OutputStream, artifact: UpdateArtifact) {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(1024 * 1024)
            var size = 0L
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                size += count
                if (size > artifact.size) throw UpdateException("The update file has an unexpected size.")
                digest.update(buffer, 0, count)
                output.write(buffer, 0, count)
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
            if (size != artifact.size || actual != artifact.sha256) {
                throw UpdateException("The update file failed its integrity check.")
            }
        }
    }

    private companion object {
        val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .connectTimeout(10, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
    }
}
