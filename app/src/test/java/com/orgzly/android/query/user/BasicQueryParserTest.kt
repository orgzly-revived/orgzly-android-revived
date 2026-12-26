package com.orgzly.android.query.user

import com.orgzly.android.query.Condition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BasicQueryParserTest {

    private fun parseSingle(query: String): Condition =
        (BasicQueryParser().parse(query).condition as Condition.And).operands.single()

    @Test
    fun `property condition with value`() {
        assertEquals(
            Condition.HasProperty("ID", "abc", false),
            parseSingle("property:ID=abc")
        )
    }

    @Test
    fun `negated property condition with value`() {
        assertEquals(
            Condition.HasProperty("ID", "abc", true),
            parseSingle("-property:ID=abc")
        )
    }

    @Test
    fun `property condition without value means existence`() {
        val condition = parseSingle("property:ID")

        assertEquals(
            Condition.HasProperty("ID", null, false),
            condition
        )
        assertNull((condition as Condition.HasProperty).value)
    }

    @Test
    fun `quoted property payload preserves spaces`() {
        assertEquals(
            Condition.HasProperty("CREATED", "2026-01-01 10:00", false),
            parseSingle("property:\"CREATED=2026-01-01 10:00\"")
        )
    }

    @Test
    fun `quoted property value preserves spaces`() {
        assertEquals(
            Condition.HasProperty("ID", "value with spaces", false),
            parseSingle("property:ID=\"value with spaces\"")
        )
    }

    @Test
    fun `property condition serializes to dotted syntax`() {
        assertEquals(
            "pr.ID=abc",
            DottedQueryBuilder().build(BasicQueryParser().parse("property:ID=abc"))
        )
        assertEquals(
            ".pr.ID=abc",
            DottedQueryBuilder().build(BasicQueryParser().parse("-property:ID=abc"))
        )
    }

    @Test
    fun `priority condition is not affected by property syntax`() {
        assertEquals(
            Condition.HasPriority("A", false),
            parseSingle("priority:A")
        )
    }
}
