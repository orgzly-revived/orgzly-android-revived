package com.orgzly.android.data

import com.orgzly.android.prefs.StateWorkflows
import com.orgzly.android.ui.NoteStates
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Reading a workflow out of a preface. Resolution against the app setting needs a Context and
 * is covered by the instrumented tests.
 */
class BookWorkflowTest {

    private fun todo(preface: String) =
        BookWorkflow.fromPreface(preface)!!.flatMap { it.todoKeywords }

    private fun done(preface: String) =
        BookWorkflow.fromPreface(preface)!!.flatMap { it.doneKeywords }

    @Test
    fun `no preface declares nothing`() {
        assertNull(BookWorkflow.fromPreface(null))
        assertNull(BookWorkflow.fromPreface(""))
    }

    @Test
    fun `a preface without a workflow declares nothing`() {
        assertNull(BookWorkflow.fromPreface("#+TITLE: Notes\n#+FILETAGS: :work:\n"))
    }

    @Test
    fun `keywords are split on the bar`() {
        val preface = "#+TODO: TODO NEXT | DONE CNCL\n"
        assertEquals(listOf("TODO", "NEXT"), todo(preface))
        assertEquals(listOf("DONE", "CNCL"), done(preface))
    }

    /** Org's rule when a workflow has no bar: the last keyword is the done state. */
    @Test
    fun `without a bar the last keyword is done`() {
        val preface = "#+TODO: TODO NEXT DONE\n"
        assertEquals(listOf("TODO", "NEXT"), todo(preface))
        assertEquals(listOf("DONE"), done(preface))
    }

    @Test
    fun `SEQ_TODO and TYP_TODO are workflows too`() {
        assertEquals(listOf("A"), todo("#+SEQ_TODO: A | B\n"))
        assertEquals(listOf("C"), todo("#+TYP_TODO: C | D\n"))
    }

    @Test
    fun `several workflow lines are all read`() {
        val preface = "#+TODO: TODO | DONE\n#+TODO: BUG | FIXED\n"
        assertEquals(listOf("TODO", "BUG"), todo(preface))
        assertEquals(listOf("DONE", "FIXED"), done(preface))
    }

    // --- a state moving into a notebook ---

    private val app = StateWorkflows("TODO NEXT | DONE")

    @Test
    fun `a state the notebook declares is kept`() {
        assertEquals("NEXT", BookWorkflow.stateIn(StateWorkflows("WAIT NEXT | DONE"), "NEXT", app))
    }

    @Test
    fun `a todo state the notebook lacks becomes its first todo state`() {
        assertEquals("WAIT", BookWorkflow.stateIn(StateWorkflows("WAIT NEXT | CNCL"), "TODO", app))
    }

    @Test
    fun `a done state the notebook lacks becomes its first done state`() {
        assertEquals("CNCL", BookWorkflow.stateIn(StateWorkflows("WAIT | CNCL FIN"), "DONE", app))
    }

    @Test
    fun `no state stays no state`() {
        val target = StateWorkflows("WAIT | CNCL")
        assertNull(BookWorkflow.stateIn(target, null, app))
        assertEquals("", BookWorkflow.stateIn(target, "", app))
        assertEquals(NoteStates.NO_STATE_KEYWORD,
            BookWorkflow.stateIn(target, NoteStates.NO_STATE_KEYWORD, app))
    }

    @Test
    fun `a notebook without a state of that kind leaves the note without one`() {
        assertNull(BookWorkflow.stateIn(StateWorkflows("| CNCL"), "TODO", app))
    }

    /** Whatever goes in, the result is no state or one the notebook declares, of the same kind. */
    @Test
    fun `the result is always a state of the notebook, of the same kind`() {
        val workflows = listOf("TODO NEXT | DONE", "WAIT | CNCL FIN", "A B C", "X | Y\nP | Q", "| Z")
            .map { StateWorkflows(it) }
        val states = workflows.flatMap { w -> w.flatMap { it.todoKeywords + it.doneKeywords } }

        for (source in workflows) for (target in workflows) for (state in states) {
            val result = BookWorkflow.stateIn(target, state, source) ?: continue

            val sourceDone = source.any { state in it.doneKeywords }
            val targetDone = target.flatMap { it.doneKeywords }
            val targetTodo = target.flatMap { it.todoKeywords }

            assertTrue("$state into $target gave $result", result in targetTodo + targetDone)
            if (state !in targetTodo + targetDone) {
                assertEquals("$state into $target", sourceDone, result in targetDone)
            }
        }
    }

    // --- states shared by several notebooks ---

    @Test
    fun `shared states keep the order of the first list`() {
        assertEquals(
            listOf("NEXT", "DONE"),
            BookWorkflow.shared(listOf(listOf("TODO", "NEXT", "DONE"), listOf("DONE", "NEXT"))))
    }

    @Test
    fun `no lists share nothing`() {
        assertEquals(emptyList<String>(), BookWorkflow.shared(emptyList()))
    }

    // --- writing the workflow back into a preface ---

    @Test
    fun `writing into an empty preface creates the line`() {
        assertEquals("#+TODO: A | B", BookWorkflow.withWorkflowInPreface(null, "A | B"))
        assertEquals("#+TODO: A | B", BookWorkflow.withWorkflowInPreface("", " A | B "))
    }

    @Test
    fun `writing keeps other content and puts the line first`() {
        assertEquals(
            "#+TODO: A | B\n#+TITLE: Notes",
            BookWorkflow.withWorkflowInPreface("#+TITLE: Notes", "A | B"))
    }

    @Test
    fun `writing replaces the existing line in place`() {
        assertEquals(
            "#+TITLE: Notes\n#+TODO: A | B",
            BookWorkflow.withWorkflowInPreface("#+TITLE: Notes\n#+TODO: X | Y", "A | B"))
    }

    @Test
    fun `clearing removes the line`() {
        assertEquals(
            "#+TITLE: Notes",
            BookWorkflow.withWorkflowInPreface("#+TODO: X | Y\n#+TITLE: Notes", null))
        assertEquals(
            "#+TITLE: Notes",
            BookWorkflow.withWorkflowInPreface("#+TODO: X | Y\n#+TITLE: Notes", "  "))
    }

    /** The dialog edits one value, so several lines cannot survive a write. */
    @Test
    fun `several lines collapse into one`() {
        assertEquals(
            "#+TODO: A | B\n#+TITLE: Notes",
            BookWorkflow.withWorkflowInPreface(
                "#+TODO: X | Y\n#+TITLE: Notes\n#+TODO: P | Q", "A | B"))
    }

    /** Nothing in the app writes these, so a file carrying one had it written elsewhere. */
    @Test
    fun `the other spellings are left alone`() {
        assertEquals(
            "#+TODO: A | B\n#+SEQ_TODO: S | T",
            BookWorkflow.withWorkflowInPreface("#+SEQ_TODO: S | T", "A | B"))
    }

    @Test
    fun `what is written is what is read back`() {
        val preface = BookWorkflow.withWorkflowInPreface("#+TITLE: Notes", "A NEXT | B")
        assertEquals("A NEXT | B", BookWorkflow.todoLineValue(preface))
        assertNull(BookWorkflow.todoLineValue(BookWorkflow.withWorkflowInPreface(preface, null)))
    }
}
