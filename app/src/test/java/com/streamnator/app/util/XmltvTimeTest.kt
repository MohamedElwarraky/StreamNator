package com.streamnator.app.util

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant

class XmltvTimeTest {
    @Test fun parsesPositiveNegativeAndMissingOffsets() {
        val instant = Instant.parse("2026-01-01T10:00:00Z").toEpochMilli()
        assertEquals(instant, XmltvParser.parseTime("20260101120000 +0200"))
        assertEquals(instant, XmltvParser.parseTime("20260101050000 -0500"))
        assertEquals(instant, XmltvParser.parseTime("20260101100000"))
    }

    @Test fun rejectsInvalidTimestamps() {
        assertEquals(0L, XmltvParser.parseTime("20261301100000 +0000"))
        assertEquals(0L, XmltvParser.parseTime("20260101100000 +0200 extra"))
    }
}
