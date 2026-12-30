package com.streamnator.app.data.repository

import com.google.gson.JsonObject
import com.streamnator.app.domain.model.EpgProgram
import java.util.Base64

internal object XtreamGuide {
    fun streamId(url: String): String? {
        val name = url.substringBefore('?').substringBefore('#').substringAfterLast('/')
        return name.substringBefore('.').takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
    }

    fun parse(root: JsonObject, channel: String): List<EpgProgram> {
        val listings = root.get("epg_listings")
        require(listings != null && listings.isJsonArray) { "Invalid provider guide response" }
        return listings.asJsonArray.mapNotNull { item ->
            if (!item.isJsonObject) return@mapNotNull null
            val entry = item.asJsonObject
            val start = entry.text("start_timestamp").toLongOrNull() ?: return@mapNotNull null
            val end = entry.text("stop_timestamp").toLongOrNull() ?: return@mapNotNull null
            if (start <= 0 || end <= start || end > Long.MAX_VALUE / 1000) return@mapNotNull null
            val title = decode(entry.text("title"))
            if (title.isBlank()) return@mapNotNull null
            EpgProgram(channel, title, decode(entry.text("description")), start * 1000, end * 1000)
        }.sortedBy { it.startTime }
    }

    fun nowAndNext(programmes: List<EpgProgram>, now: Long): Pair<EpgProgram?, EpgProgram?> {
        val current = programmes.filter { it.startTime <= now && now < it.endTime }
            .maxByOrNull { it.startTime }
        val next = programmes.filter { it.startTime > now }.minByOrNull { it.startTime }
        return current to next
    }

    private fun JsonObject.text(name: String): String =
        get(name)?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()

    private fun decode(value: String): String = try {
        String(Base64.getDecoder().decode(value.filterNot(Char::isWhitespace)), Charsets.UTF_8).trim()
    } catch (_: IllegalArgumentException) {
        value.trim()
    }
}
