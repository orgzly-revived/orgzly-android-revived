package com.orgzly.android.util

import org.junit.Assert.assertEquals
import org.junit.Test

class EventsInNoteTest {
    private fun events(content: String) =
        EventsInNote("Title", content).timestamps.map { it.toString() }

    @Test
    fun timestampsInPlainTextAreEvents() {
        assertEquals(listOf("<2020-12-12 Sat 08:30>"), events("Workout <2020-12-12 Sat 08:30>"))
    }

    @Test
    fun timestampsInFixedWidthLinesAreIgnored() {
        val content = """
            : TODO Workout Scheduled: <2020-12-12 Sat 08:30-10:30 +2d>
            :
            :    <2020-12-13 Sun>
            Real one <2020-12-14 Mon>
        """.trimIndent()
        assertEquals(listOf("<2020-12-14 Mon>"), events(content))
    }

    @Test
    fun drawerLinesAreNotFixedWidth() {
        assertEquals(listOf("<2020-12-14 Mon>"), events(":PROPERTIES:\n:END:\n<2020-12-14 Mon>"))
    }

    @Test
    fun timestampsInBlocksAreIgnored() {
        val content = """
            #+BEGIN_SRC org
            * TODO Task <2020-12-12 Sat>
            #+END_SRC
            #+begin_example
            <2020-12-13 Sun>
            #+end_example
            After <2020-12-14 Mon>
        """.trimIndent()
        assertEquals(listOf("<2020-12-14 Mon>"), events(content))
    }

    @Test
    fun replaceEventsKeepsVerbatimTimestamps() {
        val content = ": <2020-12-12 Sat>\n<2020-12-14 Mon>"
        val eventsInNote = EventsInNote("Title", content)
        val moved = eventsInNote.timestamps.map { com.orgzly.org.datetime.OrgRange.parse("<2020-12-15 Tue>") }
        assertEquals(": <2020-12-12 Sat>\n<2020-12-15 Tue>", eventsInNote.replaceEvents(moved).second)
    }
}
