package com.orgzly.android.repos

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.test.core.app.ApplicationProvider
import com.orgzly.android.BookName
import com.orgzly.android.LocalStorage
import com.orgzly.android.TestUtils
import com.orgzly.android.data.DataRepository
import com.orgzly.android.data.DataRepositoryShims
import com.orgzly.android.data.DbRepoBookRepository
import com.orgzly.android.db.OrgzlyDatabase
import com.orgzly.android.db.entity.Repo
import com.orgzly.android.prefs.AppPreferences
import com.orgzly.android.db.entity.BookAction
import com.orgzly.android.sync.BookNamesake
import com.orgzly.android.sync.BookSyncStatus
import com.orgzly.android.sync.SyncUtils
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SingleDocumentRepoTest {

    private lateinit var context: Context
    private lateinit var database: OrgzlyDatabase
    private lateinit var dbRepoBookRepository: DbRepoBookRepository
    private lateinit var dataRepository: DataRepository
    private lateinit var testUtils: TestUtils

    private lateinit var documentFile: File

    /** Shaped like a cloud provider's URI: an opaque id that does not contain the file name. */
    private val documentUri: Uri =
        DocumentsContract.buildDocumentUri(AUTHORITY, "8F3A21C9!104")

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = OrgzlyDatabase.forMemory(context)
        dbRepoBookRepository = DbRepoBookRepository(database)
        dataRepository = DataRepository(
            context, database, RepoFactory(context, dbRepoBookRepository), context.resources,
            LocalStorage(context), DataRepositoryShims.forTest(context, database)
        )
        testUtils = TestUtils(dataRepository, dbRepoBookRepository)

        AppPreferences.singleDocumentIsEnabled(context, true)

        documentFile = File.createTempFile("single-document", ".org")
        documentFile.writeText("* Remote note\n")

        FakeDocumentProvider.reset(documentFile, "todo.org")
        Robolectric.setupContentProvider(FakeDocumentProvider::class.java, AUTHORITY)

        context.contentResolver.takePersistableUriPermission(documentUri, SingleDocumentRepo.PERMISSION_FLAGS)
    }

    @After
    fun tearDown() {
        database.close()
        documentFile.delete()
    }

    private fun setupRepo(): Repo = testUtils.setupRepo(RepoType.SINGLE_DOCUMENT, documentUri.toString())

    /** Syncs like the sync worker, which records a failure per notebook and goes on. */
    private fun syncEachNotebook(): Map<String, BookNamesake> {
        val namesakes = SyncUtils.groupAllNotebooksByName(dataRepository)
        for (namesake in namesakes.values) {
            val action = try {
                SyncUtils.syncNamesake(dataRepository, namesake)
            } catch (e: Exception) {
                BookAction.forNow(BookAction.Type.ERROR, e.message.orEmpty())
            }
            dataRepository.setBookLastActionAndSyncStatus(namesake.book.book.id, action, namesake.status.toString())
        }
        return namesakes
    }

    private fun repoInstance(repo: Repo): SyncRepo = testUtils.repoInstance(RepoType.SINGLE_DOCUMENT, repo.url, repo.id)

    @Test
    fun syncLoadsTheFileAsANotebookNamedAfterIt() {
        setupRepo()

        testUtils.sync()

        testUtils.assertBook("todo", "* Remote note\n")
    }

    @Test
    fun localChangeIsWrittenToTheFile() {
        setupRepo()
        testUtils.sync()
        val book = dataRepository.getBook("todo")!!

        dataRepository.setBookPreface(book.id, "#+TITLE: Edited on the phone")
        testUtils.sync()

        val saved = documentFile.readText()
        assertTrue(saved, saved.contains("#+TITLE: Edited on the phone"))
        assertTrue(saved, saved.contains("* Remote note"))
    }

    @Test
    fun remoteChangeIsLoadedOnNextSync() {
        setupRepo()
        testUtils.sync()

        documentFile.writeText("* Edited on the PC\n")
        val namesakes = testUtils.sync()

        assertEquals(BookSyncStatus.BOOK_WITH_LINK_AND_ROOK_MODIFIED, namesakes["todo"]?.status)
        testUtils.assertBook("todo", "* Edited on the PC\n")
    }

    @Test
    fun revisionIgnoresTheModificationTime() {
        val repo = repoInstance(setupRepo())
        val before = repo.books.single().revision

        FakeDocumentProvider.lastModified += 60_000
        val after = repo.books.single().revision

        assertEquals(before, after)
    }

    @Test
    fun modificationTimeIsTheProvidersWhenItReportsOne() {
        val repo = repoInstance(setupRepo())

        assertEquals(FakeDocumentProvider.lastModified, repo.books.single().mtime)
    }

    @Test
    fun modificationTimeIsNowWhenTheProviderReportsNone() {
        FakeDocumentProvider.lastModified = 0
        val repo = repoInstance(setupRepo())
        val before = System.currentTimeMillis()

        assertTrue(repo.books.single().mtime >= before)
    }

    @Test
    fun modificationTimeOfAStoredFileIsNow() {
        val repo = repoInstance(setupRepo())
        val file = File.createTempFile("local", ".org").apply { writeText("* Local note\n") }
        val before = System.currentTimeMillis()

        try {
            assertTrue(repo.storeBook(file, "todo.org").mtime >= before)
        } finally {
            file.delete()
        }
    }

    @Test
    fun revisionChangesWithTheContent() {
        val repo = repoInstance(setupRepo())
        val before = repo.books.single().revision

        documentFile.writeText("* Other content\n")

        assertNotEquals(before, repo.books.single().revision)
    }

    @Test
    fun storeOverwritesLongerContentCompletely() {
        val repo = repoInstance(setupRepo())
        documentFile.writeText("* A long note that is longer than the new content\n")
        val local = File.createTempFile("local", ".org").apply { writeText("* Short\n") }

        repo.storeBook(local, "todo.org")

        assertEquals("* Short\n", documentFile.readText())
    }

    @Test
    fun storeFailsWithoutWritingWhenTheProviderCannotTruncate() {
        val repo = repoInstance(setupRepo())
        FakeDocumentProvider.supportsTruncate = false
        val local = File.createTempFile("local", ".org").apply { writeText("* New\n") }

        val e = assertThrows(IOException::class.java) { repo.storeBook(local, "todo.org") }

        assertTrue(e.message, e.message!!.contains("Could not open todo.org for overwriting"))
        assertEquals("* Remote note\n", documentFile.readText())
    }

    @Test
    fun storeFallsBackToRwtWhenTheProviderRejectsWt() {
        val repo = repoInstance(setupRepo())
        FakeDocumentProvider.rejectsWt = true
        documentFile.writeText("* A much longer remote note than the local one\n")
        val local = File.createTempFile("local", ".org").apply { writeText("* New\n") }

        repo.storeBook(local, "todo.org")

        assertEquals("* New\n", documentFile.readText())
    }

    @Test
    fun storeFailsWhenTheFileReadsBackDifferently() {
        val repo = repoInstance(setupRepo())
        FakeDocumentProvider.staleReadContent = "* Remote note\n"
        val local = File.createTempFile("local", ".org").apply { writeText("* New\n") }

        val e = assertThrows(IOException::class.java) { repo.storeBook(local, "todo.org") }

        assertTrue(e.message!!.contains("reading it back returned different content"))
    }

    @Test
    fun storeRejectsAnyOtherNotebook() {
        val repo = repoInstance(setupRepo())
        val local = File.createTempFile("local", ".org").apply { writeText("* Other\n") }

        val e = assertThrows(IOException::class.java) { repo.storeBook(local, "other.org") }

        assertTrue(e.message!!.contains("only holds todo.org"))
        assertEquals("* Remote note\n", documentFile.readText())
    }

    @Test
    fun renameAndDeleteLeaveTheFileAlone() {
        val repo = repoInstance(setupRepo())
        val rook = repo.books.single()

        assertThrows(IOException::class.java) { repo.renameBook(rook.uri, "renamed") }
        assertThrows(IOException::class.java) { repo.delete(rook.uri) }

        assertTrue(documentFile.exists())
        assertEquals("* Remote note\n", documentFile.readText())
    }

    @Test
    fun lostPermissionIsReported() {
        val repo = repoInstance(setupRepo())
        context.contentResolver.releasePersistableUriPermission(documentUri, SingleDocumentRepo.PERMISSION_FLAGS)

        val e = assertThrows(IOException::class.java) { repo.books }

        assertTrue(e.message!!.contains("Access to the file was lost"))
    }

    @Test
    fun nonOrgFileIsRejected() {
        FakeDocumentProvider.displayName = "notes.txt"

        val e = assertThrows(IOException::class.java) { SingleDocumentRepo.fileName(context, documentUri) }

        assertTrue(e.message!!.contains("is not an Org file"))
    }

    @Test
    fun ignoreFileDoesNotExist() {
        val repo = repoInstance(setupRepo())

        assertThrows(java.io.FileNotFoundException::class.java) { repo.openRepoFileInputStream(".orgzlyignore") }
    }

    @Test
    fun repoRelativePathOfTheNotebookIsTheFileName() {
        val bookUri = SingleDocumentRepo.bookUri(documentUri, "my todo.org")

        assertEquals("my todo.org", BookName.getRepoRelativePath(documentUri, bookUri))
    }

    @Test
    fun repoRelativePathInADirectoryTreeIsUnchanged() {
        val treeUri = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3AOrg")
        val fileUri = Uri.parse(
            "content://com.android.externalstorage.documents/tree/primary%3AOrg/document/primary%3AOrg%2Fsub%2Ftodo.org")

        assertEquals("sub/todo.org", BookName.getRepoRelativePath(treeUri, fileUri))
    }

    @Test
    fun otherNotebooksAreNotLinkedToTheRepository() {
        setupRepo()
        testUtils.setupBook("other", "* Local note\n")

        syncEachNotebook()
        val namesakes = syncEachNotebook()

        assertNull(dataRepository.getBookView("other")!!.linkRepo)
        assertEquals(BookSyncStatus.BOOK_WITH_PREVIOUS_ERROR_AND_NO_LINK, namesakes["other"]?.status)
        assertEquals(BookSyncStatus.NO_CHANGE, namesakes["todo"]?.status)
        assertEquals("* Remote note\n", documentFile.readText())
    }

    @Test
    fun otherNotebookCannotBeLinkedByHand() {
        val repo = setupRepo()
        val book = testUtils.setupBook("other", "* Local note\n")

        assertThrows(IOException::class.java) { dataRepository.setLink(book.book.id, repo) }
        assertNull(dataRepository.getBookView("other")!!.linkRepo)
    }

    @Test
    fun repositoryTypeIsRefusedWhileDisabled() {
        val repo = setupRepo()
        AppPreferences.singleDocumentIsEnabled(context, false)

        assertThrows(IllegalArgumentException::class.java) { repoInstance(repo) }
    }

    @Test
    fun noBookIsCreatedForAnUnreadableName() {
        FakeDocumentProvider.displayName = null
        setupRepo()

        testUtils.sync()

        assertNull(dataRepository.getBook("todo"))
    }

    /**
     * One document, backed by a local file. Its knobs reproduce provider behaviours the
     * repository must cope with.
     */
    class FakeDocumentProvider : ContentProvider() {
        override fun onCreate() = true

        override fun query(
            uri: Uri, projection: Array<out String>?, selection: String?,
            selectionArgs: Array<out String>?, sortOrder: String?
        ): Cursor {
            val columns = projection ?: arrayOf(
                OpenableColumns.DISPLAY_NAME, DocumentsContract.Document.COLUMN_LAST_MODIFIED)
            return MatrixCursor(columns).apply {
                addRow(columns.map { column ->
                    when (column) {
                        OpenableColumns.DISPLAY_NAME -> displayName
                        DocumentsContract.Document.COLUMN_LAST_MODIFIED -> lastModified
                        DocumentsContract.Document.COLUMN_MIME_TYPE -> "application/octet-stream"
                        DocumentsContract.Document.COLUMN_FLAGS -> DocumentsContract.Document.FLAG_SUPPORTS_WRITE
                        else -> null
                    }
                })
            }
        }

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            if (mode.contains('t') && !supportsTruncate) {
                throw IllegalArgumentException("Unsupported mode: $mode")
            }
            // As Google Drive did
            if (mode == "wt" && rejectsWt) {
                throw FileNotFoundException("Unsupported mode: $mode")
            }
            val stale = staleReadContent
            if (mode == "r" && stale != null) {
                val copy = File.createTempFile("stale", ".org").apply { writeText(stale) }
                return ParcelFileDescriptor.open(copy, ParcelFileDescriptor.MODE_READ_ONLY)
            }
            // Like providers that do not truncate on "w", leaving the end of longer content.
            val flags = if (mode == "w") {
                ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_CREATE
            } else {
                ParcelFileDescriptor.parseMode(mode)
            }
            return ParcelFileDescriptor.open(file, flags)
        }

        override fun getType(uri: Uri) = "application/octet-stream"
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0

        companion object {
            lateinit var file: File
            var displayName: String? = null
            var lastModified: Long = 0
            var supportsTruncate = true
            var rejectsWt = false
            var staleReadContent: String? = null

            fun reset(file: File, displayName: String) {
                this.file = file
                this.displayName = displayName
                lastModified = 1_700_000_000_000
                supportsTruncate = true
                rejectsWt = false
                staleReadContent = null
            }
        }
    }

    companion object {
        private const val AUTHORITY = "com.example.documents"
    }
}
