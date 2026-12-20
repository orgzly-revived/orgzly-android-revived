package com.orgzly.android.data

import com.orgzly.android.db.OrgzlyDatabase
import com.orgzly.android.db.dao.NoteDao.ImportedParent
import com.orgzly.android.db.entity.Note
import com.orgzly.android.db.entity.NoteAncestor
import java.util.BitSet

/** Writes one notebook in the parser's closing order, inside the caller's transaction. */
internal class NotebookImportWriter(private val db: OrgzlyDatabase) {
    private class Pending(val note: Note, val writeDetails: (Long) -> Unit)

    private val pending = ArrayList<Pending>()
    private var textChars = 0

    // The parser numbers openings and closings consecutively. Only openings have a row ID.
    // Grow as the reader advances, since the total number of notes is unknown.
    private var idAt = LongArray(1024)
    private val hasParent = BitSet()
    private val parents = ArrayList<ImportedParent>()
    private val ancestors = ArrayList<NoteAncestor>()

    fun add(note: Note, writeDetails: (Long) -> Unit) {
        val chars = note.title.length + (note.content?.length ?: 0)
        if (chars > MAX_TEXT_CHARS - textChars) flushNotes()
        pending.add(Pending(note, writeDetails))
        textChars += chars
        if (pending.size == MAX_NOTES || textChars >= MAX_TEXT_CHARS) flushNotes()
    }

    fun finish() {
        flushNotes()
        flushLinks()
    }

    private fun flushNotes() {
        if (pending.isEmpty()) return
        val ids = db.note().insertImportedNotes(pending.map { it.note })
        for (i in pending.indices) {
            val entry = pending[i]
            entry.writeDetails(ids[i])
            linkDescendants(ids[i], entry.note)
        }
        pending.clear()
        textChars = 0
    }

    private fun linkDescendants(id: Long, note: Note) {
        val position = note.position
        val left = position.lft.toInt()
        val right = position.rgt.toInt()
        if (right > idAt.size) idAt = idAt.copyOf(maxOf(right, idAt.size * 2))
        idAt[left] = id
        for (index in left + 1 until right) {
            val descendant = idAt[index]
            if (descendant == 0L) continue

            // The first enclosing note to close is the direct parent, even for skipped levels.
            if (!hasParent[index]) {
                parents.add(ImportedParent(descendant, id, if (position.isFolded) id else 0L))
                hasParent.set(index)
            }
            ancestors.add(NoteAncestor(descendant, position.bookId, id))
            if (ancestors.size == MAX_LINKS) flushLinks()
        }
    }

    private fun flushLinks() {
        if (parents.isNotEmpty()) db.note().updateImportedParents(parents)
        if (ancestors.isNotEmpty()) db.noteAncestor().insert(ancestors)
        parents.clear()
        ancestors.clear()
    }

    private companion object {
        const val MAX_NOTES = 256
        const val MAX_TEXT_CHARS = 256 * 1024
        const val MAX_LINKS = 512
    }
}
