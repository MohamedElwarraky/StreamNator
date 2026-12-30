package com.streamnator.app.parental

import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class ParentalControlsTest {
    private class Store(var data: String? = null, var fail: Boolean = false) : ParentalStore {
        override fun read(): String? = data
        override fun write(data: String) {
            if (fail) throw IOException("disk full")
            this.data = data
        }
    }

    @Test
    fun categoriesAreDeviceLocalAndReopenLocked() {
        val store = Store()
        val controls = ParentalControls(store)
        controls.createPin("1357")
        controls.setCategories("account-a", "Movies", setOf("10"))
        controls.lock()
        assertTrue(controls.requiresPin("account-a", "Movies", "10", true))
        assertFalse(controls.requiresPin("account-a", "Movies", "11", true))
        assertFalse(controls.requiresPin("account-b", "Movies", "10", true))
        assertTrue(controls.requiresPin("account-a", "Movies", null, true))
        assertTrue(controls.requiresPin("account-a", "Movies", "11", false))
        assertTrue(controls.requiresPin(null, "Movies", "11", true))
        assertTrue(controls.requiresPin("account-a", "unknown", "11", true))
        val reopened = ParentalControls(store)
        assertTrue(reopened.requiresPin("account-a", "Movies", "10", true))
        assertFalse(reopened.unlock("2468"))
        assertTrue(reopened.unlock("1357"))
        assertFalse(reopened.requiresPin(null, null, null, false))
        assertFalse(store.data!!.contains("1357"))
    }

    @Test
    fun changingSettingsRequiresAuthenticationAndCannotResetPin() {
        val controls = ParentalControls(Store())
        controls.createPin("1357")
        assertThrows(ParentalSettingsException::class.java) { controls.createPin("2468") }
        controls.lock()
        assertThrows(ParentalSettingsException::class.java) {
            controls.setCategories("account-a", "Series", setOf("3"))
        }
        assertThrows(ParentalSettingsException::class.java) { controls.changePin("2468", "9876") }
        controls.changePin("1357", "9876")
        controls.lock()
        assertFalse(controls.unlock("1357"))
        assertTrue(controls.unlock("9876"))
    }

    @Test
    fun malformedSettingsDoNotDisableProtection() {
        for (text in listOf("{", "{}", """{"version":1,"categories":{}}""", "[]")) {
            assertThrows(ParentalSettingsException::class.java) { ParentalControls(Store(text)) }
        }
    }

    @Test
    fun failedWriteLeavesPolicyUnchanged() {
        val store = Store()
        val controls = ParentalControls(store)
        controls.createPin("1357")
        store.fail = true
        assertThrows(IOException::class.java) {
            controls.setCategories("account-a", "Movies", setOf("10"))
        }
        controls.lock()
        assertFalse(controls.requiresPin("account-a", "Movies", "10", true))
    }

    @Test
    fun invalidPinsAndCategoriesAreRejected() {
        val controls = ParentalControls(Store())
        for (pin in listOf("123", "123456789", "12a4", "١٢٣٤")) {
            assertThrows(IllegalArgumentException::class.java) { controls.createPin(pin) }
        }
        controls.createPin("1357")
        assertThrows(IllegalArgumentException::class.java) { controls.setCategories("", "Movies", setOf("1")) }
        assertThrows(IllegalArgumentException::class.java) { controls.setCategories("a", "Invalid", setOf("1")) }
        assertThrows(IllegalArgumentException::class.java) { controls.setCategories("a", "Movies", setOf("")) }
    }

    @Test
    fun lockDuringPinCreationRemainsLocked() {
        val writing = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val store = object : ParentalStore {
            override fun read(): String? = null
            override fun write(data: String) {
                writing.countDown()
                check(finish.await(10, TimeUnit.SECONDS))
            }
        }
        val controls = ParentalControls(store)
        val worker = thread { controls.createPin("1357") }
        assertTrue(writing.await(10, TimeUnit.SECONDS))
        controls.lock()
        finish.countDown()
        worker.join(10_000)
        assertFalse(worker.isAlive)
        assertTrue(controls.enabled)
        assertFalse(controls.unlocked)
    }
}
