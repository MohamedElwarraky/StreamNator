package com.streamnator.app.sync

import com.google.gson.JsonObject
import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/** A message that is safe to show: no URL or credentials. */
class SyncException(message: String) : Exception(message)

/** The sync files of one provider account in a WebDAV folder. Call it off the main thread. */
class WebDav(url: String, user: String, password: String, private val account: String, device: String) {
    private val folder = (url.trimEnd('/') + "/StreamNator/").toHttpUrlOrNull()?.takeIf { it.isHttps }
    private val auth = Credentials.basic(user, password, Charsets.UTF_8)
    private val own = "sync-$account-$device.json"
    private var uploaded: JsonObject? = null

    /** Every device's file for this account, creating the folder. */
    fun download(): List<JsonObject> {
        val (code, listing) = request("PROPFIND", accept = 404)
        if (code == 404) {
            request("MKCOL", accept = 405)
            return emptyList()
        }
        return Regex("sync-$account-[0-9a-f]+\\.json").findAll(listing).map { it.value }.toSortedSet()
            .mapNotNull { name ->
                val (status, text) = request("GET", name, accept = 404)
                val data = if (status == 404) null else {
                    val parsed = SyncState.parse(text)
                    if (parsed == null || !SyncState.validShared(parsed)) {
                        throw SyncException("Sync failed: a server sync file is invalid or unsupported")
                    }
                    parsed
                }
                if (name == own) uploaded = data
                data
            }
    }

    fun upload(data: JsonObject) {
        if (data == uploaded) return
        request("PUT", own, data.toString().toRequestBody("application/json".toMediaType()))
        uploaded = data
    }

    private fun request(method: String, name: String = "", body: RequestBody? = null, accept: Int = 0): Pair<Int, String> {
        val base = folder ?: throw SyncException("The sync address must start with https://")
        val request = Request.Builder().url(base.newBuilder().addPathSegments(name).build())
            .method(method, body).header("Authorization", auth)
        if (method == "PROPFIND") request.header("Depth", "1")
        try {
            client.newCall(request.build()).execute().use { response ->
                if (response.code == 401 || response.code == 403) {
                    throw SyncException("Sign-in failed. Check the email and app password")
                }
                if (!response.isSuccessful && response.code != accept) {
                    throw SyncException("Sync server error ${response.code}")
                }
                return response.code to response.body?.string().orEmpty()
            }
        } catch (_: IOException) {
            throw SyncException("No connection to the sync server")
        }
    }

    private companion object {
        val client = OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS).build()
    }
}
