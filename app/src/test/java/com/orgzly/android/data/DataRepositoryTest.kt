package com.orgzly.android.data

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.orgzly.R
import com.orgzly.android.BookFormat
import com.orgzly.android.LocalStorage
import com.orgzly.android.db.OrgzlyDatabase
import com.orgzly.android.db.entity.SavedSearch
import com.orgzly.android.repos.RepoFactory
import org.hamcrest.CoreMatchers.containsString
import org.hamcrest.CoreMatchers.`is`
import org.hamcrest.MatcherAssert.assertThat
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DataRepositoryTest {

    private lateinit var context: Context
    private lateinit var dataRepository: DataRepository
    private lateinit var database: OrgzlyDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()

        // Set up in-memory database for tests
        database = OrgzlyDatabase.forMemory(context)

        val dbRepoBookRepository = DbRepoBookRepository(database)
        val localStorage = LocalStorage(context)
        val repoFactory = RepoFactory(context, dbRepoBookRepository)

        dataRepository = DataRepository(
            context, database, repoFactory, context.resources, localStorage, DataRepositoryShims.forTest(context, database))
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun importBook(text: String): Long =
        dataRepository.loadBookFromStream("book", BookFormat.ORG, text.byteInputStream())!!.book.id

    private fun ancestorCount(): Int =
        database.openHelper.readableDatabase.query("SELECT COUNT(*) FROM note_ancestors").use {
            it.moveToFirst()
            it.getInt(0)
        }

    @Test
    fun importKeepsParentsAndNoteDetailsAcrossBatches() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val key = context.getString(R.string.pref_key_notebooks_start_folded)
        val previous = prefs.getBoolean(key, false)
        prefs.edit().putBoolean(key, true).apply()
        try {
            val bookId = importBook(buildString {
                append("* Project\n** Group\n")
                repeat(600) {
                    append("*** Task $it\n")
                    if (it == 255) {
                        append(":PROPERTIES:\n:ID: item-255\n:END:\nMeeting <2026-10-12 Mon>\n")
                    }
                    if (it == 256) append("SCHEDULED: <2026-10-12 Mon>\n")
                }
                append("* Tail\n")
            })

            val notes = database.note()
            val root = notes.getRootNodeId(bookId)
            val project = notes.getLast("Project")!!
            val group = notes.getLast("Group")!!
            assertEquals(603, notes.getCount(bookId))
            assertEquals(1 + 2 + 600 * 3 + 1, ancestorCount())
            assertEquals(root, project.position.parentId)
            assertEquals(0L, project.position.foldedUnderId)
            assertEquals(project.id, group.position.parentId)
            assertEquals(root, notes.getLast("Tail")!!.position.parentId)
            for (i in listOf(0, 255, 256, 599)) {
                val task = notes.getLast("Task $i")!!
                assertEquals(group.id, task.position.parentId)
                assertEquals(group.id, task.position.foldedUnderId)
            }

            val before = notes.getLast("Task 255")!!
            val after = notes.getLast("Task 256")!!
            assertEquals("item-255", dataRepository.getNoteProperties(before.id).single().value)
            assertEquals(after.scheduledRangeId, dataRepository.getNoteEvents(before.id).single().orgRangeId)
        } finally {
            prefs.edit().putBoolean(key, previous).apply()
        }
    }

    @Test
    fun failedFinalAncestorBatchRestoresPreviousNotebook() {
        val bookId = importBook("* Original\n** Child\n")
        val parent = database.note().getLast("Original")!!
        val child = database.note().getLast("Child")!!
        database.openHelper.writableDatabase.execSQL("""
            CREATE TRIGGER reject_tail BEFORE INSERT ON note_ancestors
            WHEN NEW.note_id = (SELECT id FROM notes WHERE title = 'Tail')
            BEGIN SELECT RAISE(ABORT, 'Rejected final ancestor'); END
        """.trimIndent())

        val failure = assertThrows(SQLiteConstraintException::class.java) {
            importBook("* New\n" + "** Item\n".repeat(600) + "* Tail\n")
        }
        assertThat(failure.message, containsString("Rejected final ancestor"))
        assertEquals(2, database.note().getCount(bookId))
        assertEquals(parent, database.note().get(parent.id))
        assertEquals(child, database.note().get(child.id))
        assertEquals(3, ancestorCount())
    }

    @Test
    fun testSavedSearchFacadeSharesStateWithRepository() {
        val savedSearchRepository = SavedSearchRepository(database)
        val id = dataRepository.createSavedSearch(SavedSearch(0, "Agenda", "s.today", 0))
        assertEquals(savedSearchRepository.get(id), dataRepository.getSavedSearch(id))

        savedSearchRepository.update(savedSearchRepository.get(id)!!.copy(name = "Today"))
        assertEquals("Today", dataRepository.getSavedSearchesByNameIgnoreCase("today").single().name)

        dataRepository.replaceSavedSearches(listOf(
            SavedSearch(10, "First", "i.todo", 1),
            SavedSearch(20, "Second", "i.done", 2)
        ))
        dataRepository.moveSavedSearchUp(20)
        assertEquals(listOf(20L, 10L), savedSearchRepository.getAll().map { it.id })
        dataRepository.moveSavedSearchDown(20)
        assertEquals(listOf(10L, 20L), savedSearchRepository.getAll().map { it.id })
        dataRepository.deleteSavedSearches(setOf(10))
        assertEquals(savedSearchRepository.getAll(), dataRepository.getSavedSearches())
    }

    // ===== Tests for createBook() path traversal validation =====

    @Test
    fun testCreateBookWithPathTraversalAtStartThrowsException() {
        val exception = assertThrows(IOException::class.java) {
            dataRepository.createBook("../malicious-name")
        }
        assertThat(exception.message, containsString("Book names cannot contain '../'"))
    }

    @Test
    fun testCreateBookWithPathTraversalInMiddleThrowsException() {
        val exception = assertThrows(IOException::class.java) {
            dataRepository.createBook("prefix/../malicious")
        }
        assertThat(exception.message, containsString("Book names cannot contain '../'"))
    }

    @Test
    fun testCreateBookWithPathTraversalAtEndThrowsException() {
        val exception = assertThrows(IOException::class.java) {
            dataRepository.createBook("malicious../")
        }
        assertThat(exception.message, containsString("Book names cannot contain '../'"))
    }

    @Test
    fun testCreateBookWithMultiplePathTraversalsThrowsException() {
        val exception = assertThrows(IOException::class.java) {
            dataRepository.createBook("../../very-malicious")
        }
        assertThat(exception.message, containsString("Book names cannot contain '../'"))
    }

    @Test
    fun testCreateBookWithValidNameSucceeds() {
        // Should not throw
        val book = dataRepository.createBook("valid-book-name")
        assertThat(book.book.name, `is`("valid-book-name"))
    }

    @Test
    fun testCreateBookWithDotsInNameSucceeds() {
        // Single dots and multiple consecutive dots (not "../") should be allowed
        val book = dataRepository.createBook("file.with.dots")
        assertThat(book.book.name, `is`("file.with.dots"))
    }

    @Test
    fun testCreateBookWithConsecutiveDotsSucceeds() {
        // ".." without "/" should be allowed (edge case)
        val book = dataRepository.createBook("file..name")
        assertThat(book.book.name, `is`("file..name"))
    }

    // ===== Tests for renameBook() path traversal validation =====

    @Test
    fun testRenameBookWithPathTraversalGivesError() {
        val book = dataRepository.createBook("valid-book")
        dataRepository.renameBook(book, "../malicious-name")
        assertThat(
            dataRepository.getBook(book.book.id)!!.lastAction!!.message,
            containsString("Book names cannot contain '../'")
        )
    }

    @Test
    fun testRenameBookWithPathTraversalInMiddleGivesError() {
        val book = dataRepository.createBook("valid-book")

        dataRepository.renameBook(book, "prefix/../malicious")
        assertThat(
            dataRepository.getBook(book.book.id)!!.lastAction!!.message,
            containsString("Book names cannot contain '../'")
        )
    }

    @Test
    fun testRenameBookWithPathTraversalAtEndGivesError() {
        val book = dataRepository.createBook("valid-book")

        dataRepository.renameBook(book, "malicious../")
        assertThat(
            dataRepository.getBook(book.book.id)!!.lastAction!!.message,
            containsString("Book names cannot contain '../'")
        )
    }

    @Test
    fun testRenameBookWithMultiplePathTraversalsGivesError() {
        val book = dataRepository.createBook("valid-book")

        dataRepository.renameBook(book, "../../../very-malicious")
        assertThat(
            dataRepository.getBook(book.book.id)!!.lastAction!!.message,
            containsString("Book names cannot contain '../'")
        )
    }

    @Test
    fun testRenameBookWithValidNameSucceeds() {
        val book = dataRepository.createBook("original-name")

        // Should not throw
        dataRepository.renameBook(book, "new-valid-name")
        assertEquals("new-valid-name", dataRepository.getBook(book.book.id)!!.name)
    }

    @Test
    fun testRenameBookWithDotsInNameSucceeds() {
        val book = dataRepository.createBook("original-name")

        dataRepository.renameBook(book, "renamed.with.dots")
        assertEquals("renamed.with.dots", dataRepository.getBook(book.book.id)!!.name)
    }

    @Test
    fun testRenameBookWithConsecutiveDotsSucceeds() {
        val book = dataRepository.createBook("original-name")

        // ".." without "/" should be allowed
        dataRepository.renameBook(book, "renamed..name")
        assertEquals("renamed..name", dataRepository.getBook(book.book.id)!!.name)
    }
}
