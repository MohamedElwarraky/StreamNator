package com.streamnator.app.sync

import com.google.gson.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.streamnator.app.history.HistoryEntry
import com.streamnator.app.ui.main.Kind
import com.streamnator.app.ui.player.PlayerQueue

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
    fun historySyncIncludesKnownProviderCategoryAndOmitsUnknown() {
        fun record(category: String): JsonObject {
            val item = PlayerQueue.Item("Film", "", null, "http://example.test/movie/123.mp4", 0,
                providerCategoryId = category)
            return Sync.record(HistoryEntry("key", Kind.MOVIE, item, 1, 2000, 10000, 50))!!.second
        }
        val known = record("77")
        val unknown = record("")
        assertEquals("77", known.get("provider_cat").asString)
        assertFalse(unknown.has("provider_cat"))
        val state = SyncState.load(null)
        SyncState.noteLocal(state, mapOf("movie:123" to known), none, emptySet(), 100) { false }
        val other = SyncState.load(null)
        SyncState.merge(other, SyncState.shared(state))
        assertEquals("77", SyncState.history(other).getAsJsonObject("movie:123").get("provider_cat").asString)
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

    @Test
    fun explicitRemovalWinsEvenBeforeTheFirstRemoteDownload() {
        val state = SyncState.load(null)
        SyncState.noteLocal(state, none, none, setOf("movie:1"), 100) { false }
        SyncState.merge(state, json("""{"favorites":{"movie:1":{"t":50,"on":true}}}"""))
        assertFalse(SyncState.on(SyncState.favorites(state).getAsJsonObject("movie:1")))
    }

    @Test
    fun invalidRemoteDataIsRejectedBeforeItCanBeOverwritten() {
        assertTrue(SyncState.validShared(json("""{"v":1,"history":{},"favorites":{}}""")))
        assertFalse(SyncState.validShared(json("""{"v":2,"history":{},"favorites":{}}""")))
        assertFalse(SyncState.validShared(json("""{"v":1,"history":{"movie:1":{}},"favorites":{}}""")))
    }

    @Test(expected = SyncException::class)
    fun invalidLocalStateIsNotTreatedAsEmpty() {
        SyncState.load("{")
    }

    @Test(expected = SyncException::class)
    fun invalidLocalRecordsAreNotDiscarded() {
        SyncState.load("""{"history":{"movie:1":{}}}""")
    }
}
