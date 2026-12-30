package com.streamnator.app.sync

import com.google.gson.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncStateTest {
    private fun json(text: String) = SyncState.parse(text)!!
    private val none = emptyMap<String, JsonObject>()

    @Test
    fun accountKeyMatchesThePcApp() {
        // iptv_player.sync.account_key("http://Host.TV:8080/", "me")
        assertEquals("217520005e75f773", SyncState.accountKey("http://Host.TV:8080/", "me"))
        assertEquals(SyncState.accountKey("host.tv", "me"), SyncState.accountKey("https://HOST.tv/", "me"))
    }

    @Test
    fun newestRecordWinsAndKeepsTheFieldsOnlyTheOtherDeviceHas() {
        val state = SyncState.load("""{"history":{"movie:1":{"t":10,"position":5,"cat_id":"3"}}}""")
        SyncState.merge(state, json("""{"history":{"movie:1":{"t":20,"position":9}}}"""))
        SyncState.merge(state, json("""{"history":{"movie:1":{"t":15,"position":7,"image":"a"}}}"""))
        val record = SyncState.history(state).getAsJsonObject("movie:1")
        assertEquals(9, record.get("position").asInt)
        assertEquals("3", record.get("cat_id").asString)
        assertEquals("a", record.get("image").asString)
    }

    @Test
    fun removedHistoryBecomesADeletionUnlessTheLimitDroppedIt() {
        val state = SyncState.load(
            """{"history":{"movie:1":{"t":10},"movie:2":{"t":30}},"local_history":["movie:1","movie:2"]}"""
        )
        SyncState.noteLocal(state, none, none, emptySet(), 100) { it <= 10 }
        val history = SyncState.history(state)
        assertFalse(SyncState.deleted(history.getAsJsonObject("movie:1")))
        assertTrue(SyncState.deleted(history.getAsJsonObject("movie:2")))
    }

    @Test
    fun missingFavoriteIsRemovedOnlyWhenTheUserRemovedIt() {
        val state = SyncState.load(
            """{"favorites":{"live:1":{"t":10,"on":true},"live:2":{"t":10,"on":true}},""" +
                """"local_favorites":["live:1","live:2"]}"""
        )
        SyncState.noteLocal(state, none, none, setOf("live:2"), 100) { false }
        val favorites = SyncState.favorites(state)
        assertTrue(SyncState.on(favorites.getAsJsonObject("live:1")))
        assertFalse(SyncState.on(favorites.getAsJsonObject("live:2")))
    }
}
