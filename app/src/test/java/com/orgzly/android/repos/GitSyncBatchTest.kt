package com.orgzly.android.repos

import android.content.Context
import androidx.core.net.toUri
import androidx.test.core.app.ApplicationProvider
import com.orgzly.R
import com.orgzly.android.LocalStorage
import com.orgzly.android.TestUtils
import com.orgzly.android.data.DataRepository
import com.orgzly.android.data.DataRepositoryShims
import com.orgzly.android.data.DbRepoBookRepository
import com.orgzly.android.db.OrgzlyDatabase
import com.orgzly.android.db.entity.BookAction
import com.orgzly.android.db.entity.Repo
import com.orgzly.android.git.GitPreferences
import com.orgzly.android.git.GitPreferencesFromRepoPrefs
import com.orgzly.android.git.GitTransportSetter
import com.orgzly.android.prefs.AppPreferences
import com.orgzly.android.prefs.RepoPreferences
import com.orgzly.android.sync.BookSyncStatus
import com.orgzly.android.sync.SyncBatch
import com.orgzly.android.sync.SyncUtils
import kotlinx.coroutines.runBlocking
import org.eclipse.jgit.api.FetchCommand
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.api.PushCommand
import org.eclipse.jgit.lib.Constants
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GitSyncBatchTest {
    @get:Rule val temp = TemporaryFolder()
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: OrgzlyDatabase
    private lateinit var data: DataRepository
    private lateinit var utils: TestUtils

    @Before
    fun setup() {
        AppPreferences.gitIsEnabled(context, true)
        db = OrgzlyDatabase.forMemory(context)
        val books = DbRepoBookRepository(db)
        data = DataRepository(context, db, RepoFactory(context, books), context.resources,
            LocalStorage(context), DataRepositoryShims.forTest(db))
        utils = TestUtils(data, books)
    }

    @After
    fun tearDown() = db.close()

    private inner class Fixture {
        val remote = temp.newFolder()
        val work = temp.newFolder()
        val entity: Repo
        private val prefs: GitPreferences
        var fetches = 0
        var pushes = 0
        var failPush = false
        var failFetch = false
        var onFileAccess: ((String) -> Unit)? = null

        init {
            Git.init().setBare(true).setInitialBranch("master").setDirectory(remote).call().close()
            entity = utils.setupRepo(RepoType.GIT, remote.toURI().toASCIIString())
            val settings = RepoPreferences(context, entity.id, entity.url.toUri())
            settings.repoPreferences.edit()
                .putString(context.getString(R.string.pref_key_git_repository_filepath), work.path)
                .commit()
            prefs = object : GitPreferences by GitPreferencesFromRepoPrefs(settings) {
                override fun createTransportSetter() = GitTransportSetter { command ->
                    when (command) {
                        is FetchCommand -> {
                            fetches++
                            if (failFetch) throw java.io.IOException("Fetch failed")
                        }
                        is PushCommand -> {
                            pushes++
                            if (failPush) throw java.io.IOException("Push failed")
                        }
                    }
                    command
                }
            }
            GitRepo.ensureRepositoryExists(prefs, true, null).close()
        }

        fun repo(): GitRepo = object : GitRepo(entity.id, Git.open(work), prefs) {
            override fun bookFile(path: String): File {
                onFileAccess?.invoke(path)
                return super.bookFile(path)
            }
        }

        fun commits() = Git.open(remote).use { it.log().call().toList() }

        fun commitReadme() {
            Git.open(work).use { git ->
                File(work, "README").writeText("Local commit without notebooks")
                git.add().addFilepattern("README").call()
                git.commit().setMessage("Add README").call()
            }
        }

        fun remoteEdit(vararg changes: Pair<String, String>) {
            Git.cloneRepository().setDirectory(temp.newFolder()).setURI(entity.url).call().use { other ->
                for ((path, text) in changes) {
                    File(other.repository.workTree, path).writeText(text)
                    other.add().addFilepattern(path).call()
                }
                other.commit().setMessage("Remote edit").call()
                other.push().call()
            }
        }
    }

    private fun sync(vararg fixtures: Fixture): Map<String, Exception> {
        val repos = fixtures.map { it.repo() }
        val failures = linkedMapOf<String, Exception>()
        try {
            val books = SyncUtils.groupAllNotebooksByName(data, repos, failures)
            val available = repos.filterNot { it.uri.toString() in failures }
            failures += runBlocking { SyncBatch(data, available).run(books.values) }
            return failures
        } finally {
            repos.forEach { it.close() }
        }
    }

    private fun book(name: String) = data.getBookView(name)!!

    @Test
    fun partialImportMergesOlderNotebookWithoutBlockingOtherEdits() {
        val repo = Fixture()
        utils.setupBook("a", "initial\n* One\n* Two\n* Three")
        utils.setupBook("b", "initial\n* Before")
        utils.setupBook("c", "initial\n* Independent")
        sync(repo)
        val old = book("a").syncedTo!!.revision

        // Both files change in the same commit, but only b is imported into the database.
        val remoteA = File(repo.work, "a.org").readText().replace("* Three", "* Remote")
        repo.remoteEdit("a.org" to remoteA, "b.org" to "initial\n* After\n")
        data.forceLoadBook(book("b").book.id)
        assertEquals(old, book("a").syncedTo!!.revision)
        assertEquals(repo.commits().first().name, book("b").syncedTo!!.revision)

        // The edit in a is far from the remote change. b and c only have local edits.
        for (name in listOf("a", "b", "c")) {
            data.setBookPreface(book(name).book.id, "local $name")
        }
        sync(repo)

        for (name in listOf("a", "b", "c")) {
            val result = book(name)
            val action = checkNotNull(result.book.lastAction)
            assertEquals(action.message, BookAction.Type.INFO, action.type)
            assertFalse(result.isModified())
            assertTrue(File(repo.work, "$name.org").readText().startsWith("local $name"))
        }
        assertTrue(File(repo.work, "a.org").readText().contains("* Remote"))
        assertTrue(File(repo.work, "b.org").readText().contains("* After"))
        assertNotNull(data.getLastNote("Remote"))
        assertNotNull(data.getLastNote("After"))
        assertEquals(3, repo.commits().size)
        assertEquals(2, repo.pushes)
    }

    @Test
    fun mergesTwoConcurrentEditsFromDifferentImportedRevisions() {
        val repo = Fixture()
        for (name in listOf("a", "b")) utils.setupBook(name, "initial\n* One\n* Two\n* Three")
        sync(repo)
        val original = File(repo.work, "a.org").readText()
        val importedB = original.replace("initial", "imported b")
        repo.remoteEdit("a.org" to original.replace("* Three", "* Remote A"), "b.org" to importedB)
        data.forceLoadBook(book("b").book.id)
        assertNotEquals(book("a").syncedTo!!.revision, book("b").syncedTo!!.revision)

        // Using b's revision for a loses Remote A. Using a's revision for b
        // makes the already imported preface look like a conflicting edit.
        repo.remoteEdit("b.org" to importedB.replace("* Three", "* Remote B"))
        for (name in listOf("a", "b")) data.setBookPreface(book(name).book.id, "local $name")
        sync(repo)

        for (name in listOf("a", "b")) {
            val text = File(repo.work, "$name.org").readText()
            assertTrue(text, text.startsWith("local $name"))
            assertTrue(text, text.contains("* Remote ${name.uppercase()}"))
            assertNotNull(data.getLastNote("Remote ${name.uppercase()}"))
            assertFalse(book(name).isModified())
        }
        assertEquals(4, repo.commits().size)
        assertEquals(2, repo.pushes)
    }

    @Test
    fun partialImportKeepsCleanMergeAlongsideARealConflictOnRetry() {
        val repo = Fixture()
        utils.setupBook("a", "initial\n* One\n* Two\n* Three")
        utils.setupBook("b", "initial\n* Before")
        sync(repo)
        val remoteA = File(repo.work, "a.org").readText().replace("* Three", "* Remote A")
        repo.remoteEdit("a.org" to remoteA, "b.org" to "imported b\n* Before\n")
        data.forceLoadBook(book("b").book.id)
        repo.remoteEdit("b.org" to "remote b\n* Before\n", "c.org" to "* Only on remote\n")
        val main = repo.commits().first()
        // The clone may already be up to date after an interrupted import.
        Git.open(repo.work).use { it.pull().call() }
        for (name in listOf("a", "b")) data.setBookPreface(book(name).book.id, "local $name")
        sync(repo)

        assertEquals(BookAction.Type.INFO, book("a").book.lastAction!!.type)
        assertEquals(BookAction.Type.ERROR, book("b").book.lastAction!!.type)
        assertNotNull(data.getLastNote("Remote A"))
        assertNotNull(data.getLastNote("Only on remote"))
        val branch = Git.open(repo.work).use { it.repository.branch }
        assertTrue(branch, branch.startsWith("merge-orgzly-"))
        sync(repo)

        Git.open(repo.work).use {
            assertEquals(branch, it.repository.branch)
            assertTrue(it.status().call().isClean)
        }
        assertEquals(main, repo.commits().first())
        val merged = File(repo.work, "a.org").readText()
        assertTrue(merged, merged.startsWith("local a"))
        assertTrue(merged, merged.contains("* Remote A"))
        assertTrue(File(repo.work, "b.org").readText().startsWith("local b"))
        assertEquals(2, repo.pushes)
    }

    @Test
    fun conflictBranchExposesBothConflictsEvenWhenFirstPathHasTheNewerRevision() {
        val repo = Fixture()
        for (name in listOf("a", "z")) utils.setupBook(name, "initial\n* Note")
        sync(repo)
        repo.remoteEdit("a.org" to "imported a\n* Note\n", "z.org" to "remote z\n* Note\n")
        data.forceLoadBook(book("a").book.id)
        repo.remoteEdit("a.org" to "remote a\n* Note\n")
        val main = repo.commits().first()
        for (name in listOf("a", "z")) data.setBookPreface(book(name).book.id, "local $name")
        sync(repo)

        assertEquals(main, repo.commits().first())
        val branch = Git.open(repo.work).use { it.repository.branch }
        assertTrue(branch, branch.startsWith("merge-orgzly-"))
        // A user resolving the branch must see both conflicts, regardless of path order.
        Git.cloneRepository().setDirectory(temp.newFolder()).setURI(repo.entity.url).call().use { other ->
            val merge = other.merge().include(other.repository.findRef("origin/$branch")).call()
            assertEquals(setOf("a.org", "z.org"), merge.conflicts.keys)
        }
    }

    @Test
    fun defersRevertWhenTheBranchWouldHideItsConflict() {
        checkRevertAfterPartialImport(remoteAlsoEdited = true)
    }

    @Test
    fun defersLocalRevertWhenOnlyAnotherNotebookConflicts() {
        checkRevertAfterPartialImport(remoteAlsoEdited = false)
    }

    private fun checkRevertAfterPartialImport(remoteAlsoEdited: Boolean) {
        val repo = Fixture()
        for (name in listOf("a", "z", "other")) utils.setupBook(name, "initial\n* Note")
        sync(repo)
        val initial = File(repo.work, "a.org").readText()
        repo.remoteEdit(
            "a.org" to initial.replace("initial", "imported a"),
            "z.org" to initial.replace("initial", "remote z")
        )
        data.forceLoadBook(book("a").book.id)
        val imported = book("a").syncedTo!!.revision
        assertNotEquals(imported, book("z").syncedTo!!.revision)
        if (remoteAlsoEdited) repo.remoteEdit("a.org" to initial.replace("initial", "remote a"))
        val main = repo.commits().first()
        data.setBookPreface(book("a").book.id, "initial")
        data.setBookPreface(book("z").book.id, "local z")
        data.setBookPreface(book("other").book.id, "independent")

        // The real branch parent already contains "initial". Git would discard this
        // edit when merging z, even though a was edited relative to "imported a".
        repeat(2) {
            assertTrue(sync(repo).isEmpty())
            assertEquals(main, repo.commits().first())
            assertEquals(2, repo.pushes)
            assertTrue(book("a").isModified())
            assertEquals("initial", book("a").book.preface?.trim())
            assertEquals(imported, book("a").syncedTo!!.revision)
            assertEquals(BookAction.Type.ERROR, book("a").book.lastAction!!.type)
            assertFalse(book("other").isModified())
            assertTrue(File(repo.work, "other.org").readText().startsWith("independent"))
        }

        data.setBookPreface(book("other").book.id, "edited during resolution")
        assertTrue(sync(repo).isEmpty())
        assertTrue(book("a").isModified())
        assertEquals(imported, book("a").syncedTo!!.revision)
        assertEquals(3, repo.pushes)
        assertFalse(book("other").isModified())

        fun resolveOnDesktop(path: String) {
            val branch = Git.open(repo.work).use { it.repository.branch }
            assertTrue(branch, branch.startsWith("merge-orgzly-"))
            Git.cloneRepository().setDirectory(temp.newFolder()).setURI(repo.entity.url).call().use { other ->
                val merge = other.merge().include(other.repository.findRef("origin/$branch")).call()
                assertEquals(setOf(path), merge.conflicts.keys)
                File(repo.work, path).copyTo(File(other.repository.workTree, path), overwrite = true)
                other.add().addFilepattern(path).call()
                other.commit().setMessage("Keep phone edit of $path").call()
                other.push().call()
            }
        }

        resolveOnDesktop("z.org")
        assertTrue(sync(repo).isEmpty())
        if (remoteAlsoEdited) {
            assertEquals(BookAction.Type.ERROR, book("a").book.lastAction!!.type)
            resolveOnDesktop("a.org")
            assertTrue(sync(repo).isEmpty())
        }
        Git.open(repo.work).use {
            assertEquals("master", it.repository.branch)
            assertEquals(repo.commits().first().name, it.repository.resolve(Constants.HEAD).name)
        }
        assertEquals("initial", book("a").book.preface?.trim())
        assertEquals("local z", book("z").book.preface?.trim())
        assertEquals("edited during resolution", book("other").book.preface?.trim())
        assertTrue(File(repo.work, "other.org").readText().startsWith("edited during resolution"))
        assertFalse(book("a").isModified())
        assertEquals(initial.lines(), File(repo.work, "a.org").readText().lines())
    }

    @Test
    fun initialAndLocalUpdatesUseOneCommitAndPushPerRepo() {
        val a = Fixture()
        val b = Fixture()
        utils.setupBook("one", "* One", a.entity)
        utils.setupBook("two", "* Two", a.entity)
        utils.setupBook("three", "* Three", b.entity)
        sync(a, b)
        assertEquals(1, a.commits().size)
        assertEquals(1, b.commits().size)
        assertEquals(book("one").syncedTo!!.revision, book("two").syncedTo!!.revision)
        assertFalse(File(b.work, "one.org").exists())
        assertFalse(File(a.work, "three.org").exists())

        data.setBookPreface(book("one").book.id, "new one")
        data.setBookPreface(book("two").book.id, "new two")
        sync(a, b)
        assertEquals(2, a.commits().size)
        assertEquals(1, b.commits().size)
        assertFalse(book("one").isModified())
        assertTrue(File(a.work, "two.org").readText().contains("new two"))

        sync(a, b)
        assertEquals(3, a.fetches)
        assertEquals(3, b.fetches)
        assertEquals(2, a.pushes)
        assertEquals(1, b.pushes)
        assertEquals(BookSyncStatus.NO_CHANGE.name, book("one").book.syncStatus)
    }

    @Test
    fun failedFetchKeepsLinksAndPendingChangesWhileOtherRepoSyncs() {
        val bad = Fixture()
        val good = Fixture()
        utils.setupBook("pending", "* One", bad.entity)
        utils.setupBook("ready", "* Two", good.entity)
        assertTrue(sync(bad, good).isEmpty())
        val revision = book("pending").syncedTo!!.revision
        data.setBookPreface(book("pending").book.id, "pending edit")
        data.setBookPreface(book("ready").book.id, "ready edit")
        good.remoteEdit("new.org" to "* New\n")
        bad.failFetch = true
        assertEquals(setOf(bad.entity.url), sync(bad, good).keys)
        assertEquals(1, bad.pushes)
        assertEquals(2, good.pushes)
        assertTrue(File(good.work, "ready.org").readText().startsWith("ready edit"))
        assertFalse(book("ready").isModified())
        assertEquals(BookAction.Type.ERROR, book("pending").book.lastAction!!.type)
        assertEquals(bad.entity.id, book("pending").linkRepo?.id)
        assertEquals(revision, book("pending").syncedTo?.revision)
        assertTrue(book("pending").isModified())
        assertNull(data.getBook("new")) // the missing repo could have a namesake

        bad.failFetch = false
        assertTrue(sync(good, bad).isEmpty())
        assertEquals(2, bad.pushes)
        assertFalse(book("pending").isModified())
        assertTrue(File(bad.work, "pending.org").readText().startsWith("pending edit"))
        assertEquals(good.entity.id, book("new").linkRepo?.id)
    }

    @Test
    fun missingCloneDoesNotUnlinkBooksOrRedirectNewBooksToAnotherRepo() {
        val bad = Fixture()
        val good = Fixture()
        utils.setupBook("linked", "* One", bad.entity)
        sync(good, bad)
        utils.setupBook("unlinked", "* Private")
        RepoPreferences(context, bad.entity.id, bad.entity.url.toUri()).repoPreferences.edit()
            .putString(context.getString(R.string.pref_key_git_repository_filepath),
                File(bad.work, "missing").path).commit()
        val failures = linkedMapOf<String, Exception>()
        val repos = data.getSyncRepos(failures)
        try {
            assertEquals(setOf(bad.entity.url), failures.keys)
            val books = SyncUtils.groupAllNotebooksByName(data, repos, failures)
            assertTrue(books.isEmpty())
            assertEquals(bad.entity.id, book("linked").linkRepo?.id)
            assertEquals(BookAction.Type.ERROR, book("linked").book.lastAction!!.type)
            assertNull(book("unlinked").linkRepo)
        } finally {
            repos.filterIsInstance<GitRepo>().forEach { it.close() }
        }
    }

    @Test
    fun discoversBooksInSecondCloneAndRespectsLinksWithDuplicateNames() {
        val a = Fixture()
        val b = Fixture()
        utils.setupBook("one", "* First", a.entity)
        sync(a, b)
        b.remoteEdit("other.org" to "* Second\n", "one.org" to "* Different\n")
        // The second clone already has these files, but the database hasn't seen them.
        Git.open(b.work).use { it.pull().call() }
        sync(a, b)
        assertEquals(b.entity.id, book("other").linkRepo?.id)
        assertEquals(a.entity.id, book("one").linkRepo?.id)
        data.setBookPreface(book("one").book.id, "edited")
        sync(b, a)
        assertEquals(listOf("* Different"), File(b.work, "one.org").readLines())
        assertTrue(File(a.work, "one.org").readText().startsWith("edited"))
        assertEquals(0, b.pushes)
    }

    @Test
    fun editJustBeforeImportStaysPending() {
        val repo = Fixture()
        utils.setupBook("a", "initial\n* Note", repo.entity)
        sync(repo)
        val before = book("a")
        repo.remoteEdit("a.org" to "remote\n* Note\n")
        repo.onFileAccess = { path ->
            if (path == "a.org") {
                repo.onFileAccess = null
                data.setBookPreface(before.book.id, "local edit")
            }
        }

        sync(repo)
        val after = book("a")
        assertEquals("local edit", after.book.preface?.trim())
        assertTrue(after.isModified())
        assertEquals(before.syncedTo!!.revision, after.syncedTo!!.revision)
        assertEquals(BookAction.Type.ERROR, after.book.lastAction!!.type)
    }

    @Test
    fun importDoesNotOverwriteAReplacementWithTheSameNameAndMtime() {
        val repo = Fixture()
        utils.setupBook("a", "initial\n* Note", repo.entity)
        sync(repo)
        val before = book("a").book
        repo.remoteEdit("a.org" to "remote\n* Note\n")
        repo.onFileAccess = { path ->
            if (path == "a.org") {
                repo.onFileAccess = null
                db.book().updateName(before.id, "moved")
                db.book().insert(before.copy(id = 0, preface = "replacement"))
            }
        }

        sync(repo)
        assertEquals("replacement", book("a").book.preface)
        assertFalse(book("a").hasSync())
        assertEquals(BookAction.Type.ERROR, book("moved").book.lastAction!!.type)
    }

    @Test
    fun remoteOnlyEditPreservesSpacingWithoutCreatingAConflictBranch() {
        val repo = Fixture()
        val properties = ":PROPERTIES:\n:CREATED:    [2025-03-10 Mon 10:50]\n:END:\n"
        repo.remoteEdit("inbox.org" to "* TODO First            :tag:\n$properties")
        Git.open(repo.work).use { it.pull().call() }
        sync(repo)
        assertEquals("TODO", data.getLastNote("First")!!.state)

        // Only the desktop edited the heading. Re-exporting the old note would change its spacing.
        val edited = "* DONE First    :tag:\n$properties"
        repo.remoteEdit("inbox.org" to edited)
        val revision = repo.commits().first().name

        repeat(2) {
            assertTrue(sync(repo).isEmpty())
            assertEquals("DONE", data.getLastNote("First")!!.state)
            assertEquals(revision, book("inbox").syncedTo!!.revision)
            assertEquals(edited.lines(), File(repo.work, "inbox.org").readText().lines())
            Git.open(repo.work).use { git ->
                assertEquals("master", git.repository.branch)
                assertEquals(revision, git.repository.resolve(Constants.HEAD).name)
            }
            assertEquals(0, repo.pushes)
        }
    }

    @Test
    fun mergesNonOverlappingEditsInOneCommitAndLoadsRemoteOnlyChanges() {
        val repo = Fixture()
        utils.setupBook("a", "initial\n* One\n* Two\n* Three")
        utils.setupBook("b", "* Unchanged")
        utils.setupBook("c", "* Before")
        sync(repo)
        val unchanged = book("b").syncedTo!!.revision
        val untouchedNote = data.getLastNote("Unchanged")!!.id
        data.setBookPreface(book("a").book.id, "local")
        val remote = File(repo.work, "a.org").readText().replace("* Three", "* Remote")
        repo.remoteEdit("a.org" to remote, "c.org" to "* After\n")
        sync(repo)
        val text = File(repo.work, "a.org").readText()
        assertTrue(text, text.contains("local"))
        assertTrue(text, text.contains("* Remote"))
        assertNotNull(data.getLastNote("After"))
        assertNotNull(data.getLastNote("Remote"))
        assertEquals(unchanged, book("b").syncedTo!!.revision)
        assertEquals(untouchedNote, data.getLastNote("Unchanged")!!.id)
        assertEquals(3, repo.commits().size)
        assertEquals(2, repo.fetches)
        assertEquals(2, repo.pushes)
        assertFalse(book("a").isModified())
    }

    @Test
    fun overlappingEditsShareOneConflictBranchAndLeaveMainIntact() {
        val repo = Fixture()
        for (name in listOf("a", "b", "c")) utils.setupBook(name, "initial\n* Note")
        sync(repo)
        for (name in listOf("a", "b", "c")) data.setBookPreface(book(name).book.id, "local")
        repo.remoteEdit("a.org" to "remote\n* Note\n", "b.org" to "remote\n* Note\n")
        val main = repo.commits().first()
        sync(repo)
        assertEquals(main, repo.commits().first())
        Git.open(repo.work).use { local ->
            val branch = local.repository.branch
            assertTrue(branch, branch.startsWith("merge-"))
            assertTrue(local.status().call().isClean)
            assertEquals(2, local.log().call().count())
            Git.open(repo.remote).use { remote ->
                assertEquals(local.repository.resolve(Constants.HEAD), remote.repository.resolve(branch))
            }
        }
        for (name in listOf("a", "b", "c")) {
            assertTrue(File(repo.work, "$name.org").readText().startsWith("local"))
        }
        assertEquals(BookAction.Type.ERROR, book("a").book.lastAction!!.type)
        assertEquals(BookAction.Type.ERROR, book("b").book.lastAction!!.type)
        assertEquals(BookAction.Type.INFO, book("c").book.lastAction!!.type)
        assertEquals(2, repo.pushes)

        // Stay on the conflict branch until the remote incorporates the resolution.
        sync(repo)
        assertEquals(2, repo.pushes)
        val conflict = Git.open(repo.work).use { it.repository.branch }
        data.setBookPreface(book("a").book.id, "local while conflicted")
        data.setBookPreface(book("c").book.id, "another local edit")
        assertTrue(sync(repo).isEmpty())
        assertEquals(main, repo.commits().first())
        assertEquals(3, repo.pushes)
        Git.open(repo.work).use { local ->
            assertEquals(conflict, local.repository.branch)
            assertTrue(local.status().call().isClean)
            Git.open(repo.remote).use { remote ->
                assertEquals(local.repository.resolve(Constants.HEAD), remote.repository.resolve(conflict))
            }
        }
        assertFalse(book("a").isModified())
        assertTrue(File(repo.work, "a.org").readText().startsWith("local while conflicted"))
        Git.cloneRepository().setDirectory(temp.newFolder()).setURI(repo.entity.url).call().use { other ->
            other.merge().include(other.repository.findRef("origin/$conflict")).call()
            for (file in listOf("a.org", "b.org")) {
                File(other.repository.workTree, file).writeText("resolved\n* Note\n")
                other.add().addFilepattern(file).call()
            }
            other.commit().setMessage("Resolve conflict").call()
            other.push().call()
        }
        sync(repo)
        Git.open(repo.work).use { assertEquals("master", it.repository.branch) }
        assertEquals("resolved", book("a").book.preface?.trim())
        assertEquals("resolved", book("b").book.preface?.trim())
        assertEquals("another local edit", book("c").book.preface?.trim())
        assertTrue(File(repo.work, "c.org").readText().startsWith("another local edit"))
    }

    @Test
    fun failedCommitIsReportedAndKeepsLocalChanges() {
        val repo = Fixture()
        val local = utils.setupBook("a", "* One", repo.entity)
        data.setBookPreface(local.book.id, "local edit")
        repo.onFileAccess = { path ->
            if (path == "a.org") {
                repo.onFileAccess = null
                repo.commitReadme() // Move HEAD after the fetch, before the batch commit.
            }
        }

        val failures = sync(repo)
        assertEquals("Git HEAD changed during sync", failures[repo.entity.url]?.message)
        assertEquals(BookAction.Type.ERROR, book("a").book.lastAction!!.type)
        assertTrue(book("a").isModified())
        assertEquals(0, repo.pushes)
    }

    @Test
    fun failedPushIsRetriedWithoutAnotherCommit() {
        val repo = Fixture()
        utils.setupBook("a", "* One")
        repo.failPush = true
        val failures = sync(repo)
        assertEquals("Push failed", failures[repo.entity.url]?.message)
        assertEquals(BookAction.Type.ERROR, book("a").book.lastAction!!.type)
        repo.failPush = false
        assertTrue(sync(repo).isEmpty())
        assertEquals(1, repo.commits().size)
        assertEquals(2, repo.pushes)
        assertEquals(BookAction.Type.INFO, book("a").book.lastAction!!.type)
    }

    @Test
    fun failedPushWithoutNotebooksDoesNotBlockAnotherRepo() {
        val repo = Fixture()
        val other = Fixture()
        repo.commitReadme()
        repo.failPush = true
        utils.setupBook("independent", "* Other", other.entity)

        val failures = sync(repo, other)
        assertEquals("Push failed", failures[repo.entity.url]?.message)
        assertEquals(1, repo.pushes)
        assertEquals(1, other.pushes)
        assertTrue(book("independent").hasSync())

        repo.failPush = false
        assertTrue(sync(repo, other).isEmpty())
        assertEquals(1, repo.commits().size)
        assertEquals(2, repo.pushes)
        assertEquals(1, other.pushes)
    }

    @Test
    fun canceledPreparationDoesNotStageOrPublishFiles() {
        val fixture = Fixture()
        utils.setupBook("one", "* One")
        utils.setupBook("two", "* Two")
        fixture.repo().use { repo ->
            val repos = listOf(repo)
            val books = SyncUtils.groupAllNotebooksByName(data, repos)
            var stop = false
            assertThrows(java.util.concurrent.CancellationException::class.java) {
                runBlocking {
                    SyncBatch(data, repos).run(books.values, { stop }) { _, _, _ -> stop = true }
                }
            }
        }
        assertEquals(0, fixture.pushes)
        assertNull(book("one").syncedTo)
        Git.open(fixture.work).use { assertTrue(it.status().call().isClean) }
    }

    @Test
    fun standaloneSaveAndLoadDoNotNeedASyncBatch() {
        val repo = Fixture()
        val id = utils.setupBook("book", "* One", repo.entity).book.id
        data.forceSaveBook(id)
        assertEquals(1, repo.commits().size)
        repo.remoteEdit("book.org" to "* Other\n")
        data.forceLoadBook(id)
        assertNotNull(data.getLastNote("Other"))
        assertFalse(book("book").isModified())
    }

    @Test
    fun keepsOrgTxtOnlyWhileTheNotebookIsLinked() {
        val repo = Fixture()
        repo.remoteEdit("notes.org.txt" to "* Notes\n")
        sync(repo)
        data.setBookPreface(book("notes").book.id, "still linked")
        sync(repo)
        assertTrue(File(repo.work, "notes.org.txt").readText().startsWith("still linked"))
        assertFalse(File(repo.work, "notes.org").exists())

        val previous = book("notes")
        data.setLink(previous.book.id, null)
        repo.repo().use { it.delete(previous.syncedTo!!.uri) }
        sync(repo)

        assertFalse(File(repo.work, "notes.org.txt").exists())
        assertTrue(File(repo.work, "notes.org").readText().startsWith("still linked"))
        assertEquals(repo.commits().first().name, book("notes").syncedTo!!.revision)
    }

    @Test
    fun autoLinkRespectsGitIgnoreEvenWhenAnOldSyncRevisionRemains() {
        val repo = Fixture()
        repo.remoteEdit("private.org" to "* Private\n", "other.org.txt" to "* Other\n")
        sync(repo)
        val names = listOf("private", "other")
        for (name in names) {
            data.setLink(book(name).book.id, null)
            assertTrue(book(name).hasSync())
        }
        Git.cloneRepository().setDirectory(temp.newFolder()).setURI(repo.entity.url).call().use { other ->
            other.rm().addFilepattern("private.org").addFilepattern("other.org.txt").call()
            File(other.repository.workTree, ".gitignore").writeText("private.org\nother.org\n")
            other.add().addFilepattern(".gitignore").call()
            other.commit().setMessage("Remove private notebooks").call()
            other.push().call()
        }
        val head = repo.commits().first()
        sync(repo)

        assertEquals(head, repo.commits().first())
        assertEquals(0, repo.pushes)
        for (name in names) {
            assertNull(book(name).linkRepo)
            assertEquals(BookAction.Type.ERROR, book(name).book.lastAction!!.type)
            assertFalse(File(repo.work, "$name.org").exists())
            assertFalse(File(repo.work, "$name.org.txt").exists())
        }
    }

    @Test
    fun ignoredNewBookDoesNotPreventOtherUploads() {
        val repo = Fixture()
        repo.remoteEdit(RepoIgnoreNode.ignore_file() to "ignore.org\n", ".gitignore" to "private.org\n")
        utils.setupBook("ignore", "* Private")
        utils.setupBook("private", "* Also private")
        utils.setupBook("save", "* Public")
        sync(repo)
        assertFalse(File(repo.work, "ignore.org").exists())
        assertFalse(File(repo.work, "private.org").exists())
        assertNull(book("private").linkRepo)
        assertNull(book("ignore").linkRepo)
        assertEquals(BookAction.Type.ERROR, book("ignore").book.lastAction!!.type)
        assertTrue(File(repo.work, "save.org").exists())
        assertEquals(1, repo.pushes)
    }

    @Test
    fun identicalExportKeepsItsOwnRevisionAlongsideAnActualChange() {
        val repo = Fixture()
        utils.setupBook("a", "initial\n* One")
        utils.setupBook("b", "* Two")
        sync(repo)
        val old = book("a").syncedTo!!.revision
        db.book().setIsModified(setOf(book("a").book.id), System.currentTimeMillis())
        data.setBookPreface(book("b").book.id, "updated")
        sync(repo)
        assertEquals(old, book("a").syncedTo!!.revision)
        assertFalse(book("a").isModified())
        assertEquals(repo.commits().first().name, book("b").syncedTo!!.revision)
        assertEquals(2, repo.commits().size)
    }

    @Test
    fun mixedReposKeepUnlinkedBooksAmbiguous() {
        val fixture = Fixture()
        val other = utils.setupRepo(RepoType.MOCK, "mock://other")
        utils.setupBook("unlinked", "* Unlinked")
        utils.setupBook("git", "* Git", fixture.entity)
        utils.setupRook(other, "mock://other/other.org", "* Other", "123", 123)
        fixture.repo().use { repo ->
            val repos = listOf(repo, data.getRepoInstance(other.id, other.type, other.url))
            val books = SyncUtils.groupAllNotebooksByName(data, repos)
            runBlocking { SyncBatch(data, repos).run(books.values) }
        }
        assertNull(book("unlinked").linkRepo)
        assertEquals(BookAction.Type.ERROR, book("unlinked").book.lastAction!!.type)
        assertEquals(other.id, book("other").linkRepo?.id)
        assertTrue(File(fixture.work, "git.org").exists())
        assertFalse(File(fixture.work, "unlinked.org").exists())
        assertFalse(File(fixture.work, "other.org").exists())
    }
}
