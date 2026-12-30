package com.streamnator.app.parental

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

interface ParentalStore {
    fun read(): String?
    fun write(data: String)
}

class ParentalSettingsException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Device-local PIN and protected-category policy. */
class ParentalControls(private val store: ParentalStore) {
    private data class Settings(
        val salt: ByteArray,
        val hash: ByteArray,
        val categories: Map<String, Map<String, Set<String>>>
    )

    private val kinds = setOf("LIVE", "Movies", "Series")
    @Volatile private var settings: Settings? = store.read()?.let(::parse)
    @Volatile
    var unlocked = false
        private set
    private var lockRevision = 0L
    val enabled: Boolean get() = settings != null

    fun createPin(pin: String) {
        if (enabled) throw ParentalSettingsException("A PIN has already been set.")
        checkPin(pin)
        val revision = synchronized(this) { lockRevision }
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        save(Settings(salt, hash(pin, salt), emptyMap()))
        synchronized(this) { unlocked = revision == lockRevision }
    }

    fun unlock(pin: String): Boolean {
        val (current, revision) = synchronized(this) {
            (settings ?: throw ParentalSettingsException("A PIN has not been set.")) to lockRevision
        }
        checkPin(pin)
        if (!MessageDigest.isEqual(current.hash, hash(pin, current.salt))) return false
        return synchronized(this) {
            if (revision != lockRevision || settings !== current) false
            else { unlocked = true; true }
        }
    }

    @Synchronized fun lock() {
        lockRevision++
        unlocked = false
    }

    fun categories(account: String, kind: String): Set<String> {
        val current = settings
        if (current == null || !unlocked) throw ParentalSettingsException("Unlock parental settings first.")
        return current.categories[account]?.get(kind).orEmpty().toSet()
    }

    fun changePin(oldPin: String, newPin: String) {
        checkPin(newPin)
        if (!unlock(oldPin)) throw ParentalSettingsException("The current PIN is incorrect.")
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        save(settings!!.copy(salt = salt, hash = hash(newPin, salt)))
    }

    fun setCategories(account: String, kind: String, categories: Set<String>) {
        val current = settings
        if (current == null || !unlocked) throw ParentalSettingsException("Unlock parental settings first.")
        require(account.isNotEmpty() && kind in kinds && categories.none { it.isEmpty() })
        val updated = current.categories.toMutableMap()
        val accountCategories = updated[account].orEmpty().toMutableMap()
        accountCategories[kind] = categories.toSet()
        updated[account] = accountCategories
        save(current.copy(categories = updated))
    }

    /** Mark verified only when account and category match the current catalog. */
    fun requiresPin(account: String?, kind: String?, category: String?, verified: Boolean): Boolean {
        val current = settings ?: return false
        if (unlocked) return false
        if (account.isNullOrEmpty() || kind !in kinds || category.isNullOrEmpty() || !verified) return true
        return category in current.categories[account]?.get(kind).orEmpty()
    }

    private fun save(value: Settings) {
        val categories = JsonObject()
        value.categories.forEach { (account, accountCategories) ->
            categories.add(account, JsonObject().apply {
                accountCategories.forEach { (kind, values) ->
                    add(kind, JsonArray().apply { values.sorted().forEach { add(it) } })
                }
            })
        }
        val json = JsonObject().apply {
            addProperty("version", 1)
            addProperty("salt", value.salt.hex())
            addProperty("pin_hash", value.hash.hex())
            add("categories", categories)
        }
        store.write(json.toString())
        settings = value
    }

    private fun parse(text: String): Settings {
        try {
            val root = JsonParser.parseString(text).asJsonObject
            require(root.get("version")?.toString() == "1")
            fun string(name: String): String {
                val value = root.get(name)
                require(value != null && value.isJsonPrimitive && value.asJsonPrimitive.isString)
                return value.asString
            }
            val salt = unhex(string("salt"))
            val digest = unhex(string("pin_hash"))
            require(salt.size == 16 && digest.size == 32)
            val all = root.get("categories")
            require(all != null && all.isJsonObject)
            val categories = all.asJsonObject.entrySet().associate { (account, value) ->
                require(account.isNotEmpty() && value.isJsonObject)
                account to value.asJsonObject.entrySet().associate { (kind, entries) ->
                    require(kind in kinds && entries.isJsonArray)
                    kind to entries.asJsonArray.map {
                        require(it.isJsonPrimitive && it.asJsonPrimitive.isString && it.asString.isNotEmpty())
                        it.asString
                    }.toSet()
                }
            }
            return Settings(salt, digest, categories)
        } catch (e: JsonParseException) {
            throw ParentalSettingsException("Parental settings are invalid.", e)
        } catch (e: IllegalStateException) {
            throw ParentalSettingsException("Parental settings are invalid.", e)
        } catch (e: IllegalArgumentException) {
            throw ParentalSettingsException("Parental settings are invalid.", e)
        } catch (e: UnsupportedOperationException) {
            throw ParentalSettingsException("Parental settings are invalid.", e)
        }
    }

    private fun checkPin(pin: String) {
        require(pin.length in 4..8 && pin.all { it in '0'..'9' }) { "A PIN must contain 4 to 8 digits." }
    }

    private fun hash(pin: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, 310_000, 256)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    private fun ByteArray.hex() = joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private fun unhex(text: String): ByteArray {
        require(text.length % 2 == 0 && text.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' })
        return text.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    }
}
