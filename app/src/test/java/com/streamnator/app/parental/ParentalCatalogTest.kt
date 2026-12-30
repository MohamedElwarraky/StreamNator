package com.streamnator.app.parental

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ParentalCatalogTest {
    @Test
    fun onlyCurrentUnambiguousMembershipIsTrusted() {
        val catalog = ParentalCatalog()
        catalog.reset(1)
        catalog.replace(1, "Movies", setOf("10", "11"), listOf(
            ParentalCatalog.Entry("1", "10", "movie-1"),
            ParentalCatalog.Entry("2", "10", "movie-2"),
            ParentalCatalog.Entry("2", "11", "movie-2"),
            ParentalCatalog.Entry("2", "10", "movie-2"),
            ParentalCatalog.Entry("3", "deleted", "movie-3")
        ))
        assertEquals("10", catalog.category(1, "Movies", "1"))
        assertEquals("10", catalog.urlCategory(1, "Movies", "movie-1"))
        assertTrue(catalog.containsCategory(1, "Movies", "10"))
        assertFalse(catalog.containsCategory(1, "Movies", "deleted"))
        assertFalse(catalog.containsCategory(2, "Movies", "10"))
        assertNull(catalog.category(1, "Movies", "2"))
        assertNull(catalog.urlCategory(1, "Movies", "movie-2"))
        assertNull(catalog.category(1, "Movies", "3"))
        assertNull(catalog.category(2, "Movies", "1"))
        catalog.reset(2)
        assertNull(catalog.category(1, "Movies", "1"))
        assertFalse(catalog.containsCategory(1, "Movies", "10"))
    }

    @Test
    fun episodesRequireAnUnambiguousCataloguedSeries() {
        val catalog = ParentalCatalog()
        catalog.reset(1)
        catalog.replace(1, "Series", setOf("10", "11"), listOf(
            ParentalCatalog.Entry("show-a", "10"),
            ParentalCatalog.Entry("show-b", "11")
        ))
        val revision = catalog.seriesRevision()
        catalog.registerEpisodes(1, "unknown", listOf("unknown-episode"), revision)
        catalog.registerEpisodes(1, "show-a", listOf("episode", "shared"), revision)
        assertEquals("10", catalog.urlCategory(1, "Series", "episode"))
        assertNull(catalog.urlCategory(1, "Series", "unknown-episode"))
        catalog.registerEpisodes(1, "show-b", listOf("shared"), revision)
        assertNull(catalog.urlCategory(1, "Series", "shared"))
        catalog.replace(1, "Series", setOf("10"), listOf(ParentalCatalog.Entry("show-a", "10")))
        assertNull(catalog.urlCategory(1, "Series", "episode"))
        catalog.registerEpisodes(1, "show-a", listOf("stale-episode"), revision)
        assertNull(catalog.urlCategory(1, "Series", "stale-episode"))
    }
}
