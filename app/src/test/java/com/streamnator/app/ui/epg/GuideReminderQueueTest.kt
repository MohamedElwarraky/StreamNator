package com.streamnator.app.ui.epg

import org.junit.Assert.*
import org.junit.Test

class GuideReminderQueueTest {
    @Test fun remindersCanBeCancelledAndOnlyFireOnceAtTheirStart() {
        val queue = GuideReminderQueue()
        val first = GuideReminder("channel", "First", 100)
        val second = GuideReminder("channel", "Second", 200)
        assertTrue(queue.toggle(first))
        assertTrue(queue.toggle(second))
        assertFalse(queue.toggle(second))
        assertEquals(100L, queue.nextStart())
        assertTrue(queue.takeDue(99).isEmpty())
        assertEquals(listOf(first), queue.takeDue(100))
        assertTrue(queue.takeDue(200).isEmpty())
        assertNull(queue.nextStart())
    }
}
