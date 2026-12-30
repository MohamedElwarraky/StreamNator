package com.streamnator.app.update

import com.google.gson.JsonElement
import com.google.gson.JsonParseException
import com.google.gson.JsonParser

data class UpdateArtifact(
    val version: String,
    val versionCode: Long,
    val filename: String,
    val size: Long,
    val sha256: String
)

class UpdateException(message: String) : Exception(message)

object UpdateManifest {
    private fun fieldText(value: JsonElement?): String? =
        value?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

    private fun number(value: JsonElement?): Long? {
        if (value == null || !value.isJsonPrimitive || !value.asJsonPrimitive.isNumber) return null
        val raw = value.asString
        return raw.takeIf { it.matches(Regex("[0-9]+")) }?.toLongOrNull()
    }

    fun parse(text: String): UpdateArtifact {
        try {
            val root = JsonParser.parseString(text).takeIf { it.isJsonObject }?.asJsonObject
                ?: throw UpdateException("The update manifest is invalid.")
            if (number(root.get("schema")) != 1L) throw UpdateException("The update manifest is unsupported.")
            val item = root.get("android") ?: throw UpdateException("No Android update is published.")
            if (!item.isJsonObject) throw UpdateException("The Android update entry is invalid.")
            val obj = item.asJsonObject
            val version = fieldText(obj.get("version"))
            val code = number(obj.get("version_code"))
            val filename = fieldText(obj.get("filename"))
            val size = number(obj.get("size"))
            val digest = fieldText(obj.get("sha256"))
            if (version == null || !version.matches(Regex("v?\\d+(?:\\.\\d+){0,3}(?:[-_.]?(?:alpha|beta|rc)\\d*)?", RegexOption.IGNORE_CASE))
                || code == null || code < 1 || filename == null
                || !filename.matches(Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,119}"))
                || filename.contains("..") || !filename.endsWith(".apk", ignoreCase = true)
                || size == null || size !in 1..(500L * 1024 * 1024)
                || digest == null || !digest.matches(Regex("[0-9a-f]{64}"))) {
                throw UpdateException("The Android update entry is invalid.")
            }
            return UpdateArtifact(version, code, filename, size, digest)
        } catch (_: JsonParseException) {
            throw UpdateException("The update manifest is invalid.")
        } catch (_: IllegalStateException) {
            throw UpdateException("The update manifest is invalid.")
        }
    }
}
