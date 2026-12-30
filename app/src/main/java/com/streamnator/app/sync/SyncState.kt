package com.streamnator.app.sync

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.security.MessageDigest

/**
 * The merge rules and file format shared with the PC app (`iptv_player/sync.py`).
 * Keys are `live:<stream id>`, `movie:<stream id>` and `series:<id>` (an episode id in
 * history, a series id in favorites). `t` is epoch ms and the newest one wins.
 */
object SyncState {
    private const val HISTORY = "history"
    private const val FAVORITES = "favorites"

    /** Identifies one provider account the same way on every device. */
    fun accountKey(server: String, user: String): String? {
        val url = (if ("://" in server) server else "http://$server").toHttpUrlOrNull() ?: return null
        val host = if (url.port == 80 || url.port == 443) url.host else "${url.host}:${url.port}"
        return MessageDigest.getInstance("SHA-256").digest("$host\u0000$user".toByteArray())
            .joinToString("") { "%02x".format(it) }.take(16)
    }

    /** The merged records, and the keys this device held after the last sync. */
    fun load(text: String?): JsonObject {
        val data = if (text == null) JsonObject() else parse(text)
            ?: throw SyncException("Sync failed: the local sync state is invalid")
        for (section in listOf(HISTORY, FAVORITES)) {
            val entries = data.get(section)
            val local = data.get("local_$section")
            if ((entries != null && (!entries.isJsonObject ||
                    entries.asJsonObject.size() != records(entries).size())) ||
                (local != null && (!local.isJsonArray || local.asJsonArray.any {
                    !it.isJsonPrimitive || !it.asJsonPrimitive.isString
                }))) {
                throw SyncException("Sync failed: the local sync state is invalid")
            }
        }
        return JsonObject().apply {
            add(HISTORY, records(data.get(HISTORY)))
            add(FAVORITES, records(data.get(FAVORITES)))
            add("local_$HISTORY", data.get("local_$HISTORY")?.takeIf { it.isJsonArray } ?: JsonArray())
            add("local_$FAVORITES", data.get("local_$FAVORITES")?.takeIf { it.isJsonArray } ?: JsonArray())
        }
    }

    fun parse(text: String?): JsonObject? = try {
        text?.let { JsonParser.parseString(it) }?.takeIf { it.isJsonObject }?.asJsonObject
    } catch (_: RuntimeException) {
        null
    }

    fun validShared(data: JsonObject): Boolean {
        val version = data.get("v")
        if (version == null || !version.isJsonPrimitive ||
            !version.asJsonPrimitive.isNumber || version.toString() != "1") return false
        return listOf(HISTORY, FAVORITES).all { section ->
            val entries = data.get(section)
            entries != null && entries.isJsonObject &&
                entries.asJsonObject.size() == records(entries).size()
        }
    }

    fun history(state: JsonObject): JsonObject = state.getAsJsonObject(HISTORY)
    fun favorites(state: JsonObject): JsonObject = state.getAsJsonObject(FAVORITES)

    fun held(state: JsonObject, favorites: Boolean): Set<String> =
        state.getAsJsonArray("local_" + if (favorites) FAVORITES else HISTORY).map { it.asString }.toSet()

    fun setHeld(state: JsonObject, favorites: Boolean, keys: Collection<String>) {
        state.add(
            "local_" + if (favorites) FAVORITES else HISTORY,
            JsonArray().also { array -> keys.sorted().forEach { array.add(it) } }
        )
    }

    fun time(record: JsonObject): Long = record.get("t").asLong
    fun deleted(record: JsonObject): Boolean = record.get("deleted")?.asBoolean == true
    fun on(record: JsonObject): Boolean = record.get("on")?.asBoolean == true

    /**
     * Folds what changed on this device since the last sync into the state.
     * [trimmed] tells whether a missing item was dropped by the history limit.
     * A favorite missing here is only removed everywhere when [removed] says the user did it.
     */
    fun noteLocal(
        state: JsonObject, history: Map<String, JsonObject>, favorites: Map<String, JsonObject>,
        removed: Set<String>, now: Long, trimmed: (Long) -> Boolean
    ) {
        val watched = history(state)
        for ((key, record) in history) {
            val old = watched.getAsJsonObject(key)
            if (old == null || time(record) > time(old)) {
                val kept = if (old == null || deleted(old)) JsonObject() else old
                watched.add(key, join(kept, record))
            }
        }
        for (key in held(state, false) - history.keys) {
            val old = watched.getAsJsonObject(key) ?: continue
            if (deleted(old) || trimmed(time(old))) continue
            watched.add(key, JsonObject().apply {
                addProperty("t", maxOf(now, time(old) + 1))
                addProperty("deleted", true)
            })
        }

        val starred = favorites(state)
        fun mark(key: String, record: JsonObject?, on: Boolean) {
            val old = starred.getAsJsonObject(key) ?: JsonObject()
            val result = join(old, record ?: JsonObject())
            result.addProperty("on", on)
            result.addProperty("t", maxOf(now, (old.get("t")?.asLong ?: 0L) + 1))
            starred.add(key, result)
        }
        val previous = held(state, true)
        for ((key, record) in favorites) if (key !in previous) mark(key, record, true)
        for (key in removed) if (key !in favorites) mark(key, null, false)
    }

    /** Takes every newer record from another device's file. */
    fun merge(state: JsonObject, remote: JsonObject) {
        for (section in listOf(HISTORY, FAVORITES)) {
            val mine = state.getAsJsonObject(section)
            for ((key, value) in records(remote.get(section)).entrySet()) {
                val record = value.asJsonObject
                val old = mine.getAsJsonObject(key)
                if (old == null || deleted(old)) {
                    if (old == null || time(record) > time(old)) mine.add(key, record)
                } else if (time(record) > time(old)) {
                    mine.add(key, if (deleted(record)) record else join(old, record))
                } else if (!deleted(record)) {
                    mine.add(key, join(record, old))
                }
            }
        }
    }

    /** What is uploaded. */
    fun shared(state: JsonObject) = JsonObject().apply {
        addProperty("v", 1)
        add(HISTORY, history(state))
        add(FAVORITES, favorites(state))
    }

    private fun join(base: JsonObject, over: JsonObject) = base.deepCopy().also { result ->
        over.entrySet().forEach { result.add(it.key, it.value) }
    }

    private fun records(value: JsonElement?) = JsonObject().also { result ->
        if (value != null && value.isJsonObject) {
            for ((key, record) in value.asJsonObject.entrySet()) {
                val t = if (record.isJsonObject) record.asJsonObject.get("t") else null
                if (t != null && t.isJsonPrimitive && t.asJsonPrimitive.isNumber) result.add(key, record)
            }
        }
    }
}
