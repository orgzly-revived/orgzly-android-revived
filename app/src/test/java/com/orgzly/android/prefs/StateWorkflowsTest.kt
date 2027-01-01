package com.orgzly.android.prefs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StateWorkflowsTest {
    @Test
    fun blankSettingsDeclareNoWorkflow() {
        for (text in listOf(null, "", " \t\r\n ")) {
            val workflows = StateWorkflows(text)
            assertTrue(workflows.isEmpty())
            assertEquals("", workflows.toString())
        }
    }

    @Test
    fun keepsWorkflowAndKeywordOrderAndSkipsEmptyLines() {
        val workflows = StateWorkflows("  TODO NEXT | DONE\n\nBUG WAIT | FIXED CLOSED  ")

        assertEquals(2, workflows.size)
        assertEquals(listOf("TODO", "NEXT"), workflows.first().todoKeywords)
        assertEquals(listOf("FIXED", "CLOSED"), workflows.last().doneKeywords)
        assertEquals("TODO NEXT | DONE\nBUG WAIT | FIXED CLOSED", workflows.toString())
    }

    @Test
    fun keywordsKeepTheirFirstPositionAcrossWorkflowsWithoutChangingTheDeclaration() {
        val declaration = "WAIT NEXT | CLOSED\nNEXT BUG | FIXED CLOSED"
        val workflows = StateWorkflows(declaration)
        assertEquals(listOf("WAIT", "NEXT", "BUG"), workflows.todoKeywords().toList())
        assertEquals(listOf("CLOSED", "FIXED"), workflows.doneKeywords().toList())
        assertEquals(declaration, workflows.toString())
    }

    @Test
    fun aBarDeclaresOneWorkflowWithNoStates() {
        val empty = StateWorkflows("|").single()
        assertTrue(empty.todoKeywords.isEmpty())
        assertTrue(empty.doneKeywords.isEmpty())
    }

    @Test
    fun withoutASeparatorTheLastKeywordIsDone() {
        val workflow = StateWorkflows("TODO NEXT FINISHED").single()
        assertEquals(listOf("TODO", "NEXT"), workflow.todoKeywords)
        assertEquals(listOf("FINISHED"), workflow.doneKeywords)
    }
}
