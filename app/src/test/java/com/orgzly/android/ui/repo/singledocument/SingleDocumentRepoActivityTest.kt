package com.orgzly.android.ui.repo.singledocument

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.provider.DocumentsContract
import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.orgzly.R
import com.orgzly.android.AppDataRule
import com.orgzly.android.db.entity.Repo
import com.orgzly.android.prefs.AppPreferences
import com.orgzly.android.repos.RepoType
import com.orgzly.android.repos.RepoWithProps
import com.orgzly.android.repos.SingleDocumentRepo
import com.orgzly.android.repos.SingleDocumentRepoTest.FakeDocumentProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SingleDocumentRepoActivityTest {
    @get:Rule
    val data = AppDataRule()

    private lateinit var context: Context

    private lateinit var documentFile: File

    private val documentUri: Uri = DocumentsContract.buildDocumentUri(AUTHORITY, "8F3A21C9!104")

    private val otherUri: Uri = DocumentsContract.buildDocumentUri(AUTHORITY, "8F3A21C9!105")

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AppPreferences.singleDocumentIsEnabled(context, true)

        documentFile = File.createTempFile("single-document", ".org")
        documentFile.writeText("* Remote note\n")

        FakeDocumentProvider.reset(documentFile, "todo.org")
        Robolectric.setupContentProvider(FakeDocumentProvider::class.java, AUTHORITY)
    }

    @After
    fun tearDown() {
        documentFile.delete()
    }

    @Test
    fun pickingTheSameFileAgainKeepsTheRepositoryAndItsLinks() {
        val repo = setupRepo(documentUri)
        val bookId = data.loadBook("todo", "* Remote note\n")
        data.dataRepository.setLink(bookId, repo)

        val controller = launch(repo.id)
        pick(controller.get(), documentUri)
        save(controller)

        assertEquals(repo.id, data.dataRepository.getRepo(documentUri.toString())!!.id)
        assertNotNull(data.dataRepository.getBookView(bookId)!!.linkRepo)
    }

    @Test
    fun pickingAnotherFileReleasesThePreviousOne() {
        val controller = launch()
        pick(controller.get(), otherUri)
        pick(controller.get(), documentUri)

        assertEquals(listOf(documentUri), heldUris())
    }

    @Test
    fun leavingWithoutSavingReleasesThePickedFile() {
        val controller = launch()
        pick(controller.get(), documentUri)

        leave(controller)

        assertEquals(emptyList<Uri>(), heldUris())
    }

    @Test
    fun savingKeepsThePickedFile() {
        val controller = launch()
        pick(controller.get(), documentUri)

        save(controller)

        assertNotNull(data.dataRepository.getRepo(documentUri.toString()))
        assertEquals(listOf(documentUri), heldUris())
    }

    @Test
    fun replacingTheFileReleasesTheOldOne() {
        val repo = setupRepo(documentUri)

        val controller = launch(repo.id)
        pick(controller.get(), otherUri)
        save(controller)

        assertEquals(listOf(otherUri), heldUris())
    }

    @Test
    fun leavingAnEditedRepositoryKeepsItsFile() {
        val repo = setupRepo(documentUri)

        val controller = launch(repo.id)
        pick(controller.get(), otherUri)
        leave(controller)

        assertEquals(listOf(documentUri), heldUris())
    }

    @Test
    fun fileOfAnotherRepositoryIsNotReleased() {
        setupRepo(documentUri)

        val controller = launch()
        pick(controller.get(), documentUri)
        leave(controller)

        assertEquals(listOf(documentUri), heldUris())
    }

    @Test
    fun pickedFilesSurviveRecreation() {
        val controller = launch()
        pick(controller.get(), otherUri)

        controller.recreate()
        idle()
        pick(controller.get(), documentUri)

        assertEquals(listOf(documentUri), heldUris())
    }

    private fun heldUris(): List<Uri> =
        context.contentResolver.persistedUriPermissions.map { it.uri }.sorted()

    private fun leave(controller: ActivityController<SingleDocumentRepoActivity>) {
        controller.get().finish()
        controller.pause().stop().destroy()
    }

    private fun setupRepo(uri: Uri): Repo {
        context.contentResolver.takePersistableUriPermission(uri, SingleDocumentRepo.PERMISSION_FLAGS)
        val id = data.dataRepository.createRepo(RepoWithProps(Repo(0, RepoType.SINGLE_DOCUMENT, uri.toString())))
        return data.dataRepository.getRepo(id)!!
    }

    private fun launch(repoId: Long = 0): ActivityController<SingleDocumentRepoActivity> {
        val intent = Intent(context, SingleDocumentRepoActivity::class.java).putExtra("repo_id", repoId)
        return Robolectric.buildActivity(SingleDocumentRepoActivity::class.java, intent).setup().also { idle() }
    }

    /** Picks [uri] in the system file picker the activity opens. */
    private fun pick(activity: Activity, uri: Uri) {
        activity.findViewById<View>(R.id.activity_repo_single_document_browse_button).performClick()
        val picker = shadowOf(activity).nextStartedActivityForResult
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, picker.intent.action)
        assertTrue(picker.intent.hasCategory(Intent.CATEGORY_OPENABLE))
        shadowOf(activity).receiveResult(picker.intent, Activity.RESULT_OK, Intent().setData(uri))
        idle()
    }

    /** Saves, then lets the activity finish as it asked to. */
    private fun save(controller: ActivityController<SingleDocumentRepoActivity>) {
        controller.get().findViewById<View>(R.id.fab).performClick()
        idle()
        assertTrue(controller.get().isFinishing)
        controller.pause().stop().destroy()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    companion object {
        private const val AUTHORITY = "com.example.documents"
    }
}
