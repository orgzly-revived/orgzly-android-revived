package com.orgzly.android.ui.notes.query.search

import com.orgzly.android.query.Condition
import org.junit.Assert.assertEquals
import org.junit.Test

class SearchHighlighterTest {
    @Test
    fun termsCollectsTextFromNestedConditions() {
        val condition = Condition.And(listOf(
            Condition.HasText("foo", false),
            Condition.HasTag("work"),
            Condition.Or(listOf(Condition.HasText("bar baz", true), Condition.HasText("foo", false)))
        ))

        assertEquals(listOf("foo", "bar baz"), SearchHighlighter.terms(condition))
    }

    @Test
    fun termsIsEmptyWithoutText() {
        assertEquals(emptyList<String>(), SearchHighlighter.terms(null))
        assertEquals(emptyList<String>(), SearchHighlighter.terms(Condition.HasTag("work")))
    }

    @Test
    fun rangesIgnoreCase() {
        assertEquals(listOf(0..2, 8..10), SearchHighlighter.ranges("Foo and foo", listOf("foo")))
    }

    @Test
    fun rangesDoNotOverlap() {
        assertEquals(listOf(0..5), SearchHighlighter.ranges("foobar", listOf("foo", "foobar", "bar")))
        assertEquals(listOf(0..1, 2..3), SearchHighlighter.ranges("aaaa", listOf("aa")))
    }

    @Test
    fun rangesEmptyWhenNoMatch() {
        assertEquals(emptyList<IntRange>(), SearchHighlighter.ranges("title", listOf("xyz")))
    }
}
