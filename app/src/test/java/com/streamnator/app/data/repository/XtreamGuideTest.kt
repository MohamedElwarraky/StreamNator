package com.streamnator.app.data.repository

import com.google.gson.JsonParser
import com.streamnator.app.domain.model.EpgProgram
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class XtreamGuideTest {
    @Test
    fun parsesEncodedScheduleAndSkipsInvalidTimes() {
        val json = JsonParser.parseString("""{"epg_listings":[
            {"title":"TGF0ZXI=","description":"TmV3cw==","start_timestamp":"200","stop_timestamp":"250"},
            {"title":"Tm93","start_timestamp":100,"stop_timestamp":200},
            {"title":"QmFk","start_timestamp":"200","stop_timestamp":"150"}
        ]}""").asJsonObject
        val result = XtreamGuide.parse(json, "Channel")
        assertEquals(listOf("Now", "Later"), result.map { it.title })
        assertEquals(100000L, result.first().startTime)
        assertEquals("News", result.last().description)
        assertEquals("Channel", result.first().channelId)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsMalformedResponse() {
        XtreamGuide.parse(JsonParser.parseString("""{"epg_listings":false}""").asJsonObject, "Channel")
    }

    @Test
    fun extractsOnlyNumericStreamIds() {
        assertEquals("123", XtreamGuide.streamId("http://host/live/user/pass/123.ts?token=x"))
        assertEquals("123", XtreamGuide.streamId("http://host/user/pass/123"))
        assertNull(XtreamGuide.streamId("http://host/live/channel"))
    }

    @Test
    fun nowAndNextHandlesGapsBoundariesAndUnsortedSchedules() {
        val first = EpgProgram("Channel", "First", "", 100, 200)
        val second = EpgProgram("Channel", "Second", "", 250, 300)
        val schedule = listOf(second, first)
        assertEquals(first to second, XtreamGuide.nowAndNext(schedule, 150))
        assertEquals(null to second, XtreamGuide.nowAndNext(schedule, 200))
        assertEquals(second to null, XtreamGuide.nowAndNext(schedule, 250))
        assertEquals(null to null, XtreamGuide.nowAndNext(schedule, 300))
    }
}
