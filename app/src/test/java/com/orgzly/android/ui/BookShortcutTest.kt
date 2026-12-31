package com.orgzly.android.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.core.content.IntentCompat
import androidx.test.core.app.ApplicationProvider
import com.orgzly.R
import com.orgzly.android.AppDataRule
import com.orgzly.android.AppIntent
import com.orgzly.android.db.entity.Book
import com.orgzly.android.prefs.AppPreferences
import com.orgzly.android.ui.capture.CaptureTemplate
import com.orgzly.android.ui.main.MainActivity
import com.orgzly.android.ui.share.ShareActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BookShortcutTest {
    @get:Rule val data = AppDataRule()

    @Test
    fun notebookShortcutOpensTheSelectedBookInANewTask() {
        val id = data.loadBook("inbox", "#+TITLE: Inbox title\n")
        withChooser(BookChooserActivity::class.java) { activity ->
            activity.onBookClicked(id)
            val intent = shortcutIntent(activity, "inbox")
            assertEquals(MainActivity::class.java.name, intent.component?.className)
            assertEquals(Intent.ACTION_MAIN, intent.action)
            assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK, intent.flags)
            assertEquals(id, intent.getLongExtra(AppIntent.EXTRA_BOOK_ID, -1))
        }
    }

    @Test
    fun withoutTemplatesTheShortcutStartsANewNoteDirectly() {
        val id = data.loadBook("inbox", "")
        withChooser(TemplateChooserActivity::class.java) { activity ->
            AppPreferences.setCaptureTemplates(activity, emptyList())
            activity.onBookClicked(id)
            val intent = shortcutIntent(activity, "inbox")
            assertEquals(ShareActivity::class.java.name, intent.component?.className)
            assertEquals(Intent.ACTION_SEND, intent.action)
            assertEquals("text/plain", intent.type)
            assertEquals("", intent.getStringExtra(Intent.EXTRA_TEXT))
            assertEquals(id, intent.getLongExtra(AppIntent.EXTRA_BOOK_ID, -1))
            assertFalse(intent.hasExtra(AppIntent.EXTRA_CAPTURE_TEMPLATE_ID))
        }
    }

    @Test
    fun templateShortcutKeepsBothTheTemplateIdAndTheFallbackBook() {
        val id = data.loadBook("inbox", "")
        withChooser(TemplateChooserActivity::class.java) { activity ->
            val template = CaptureTemplate(id = "meeting", name = "Minutes")
            AppPreferences.setCaptureTemplates(activity, listOf(template))
            activity.onBookClicked(id)
            activity.alertDialog!!.listView.performItemClick(null, 1, 1L)

            val intent = shortcutIntent(activity, "Minutes")
            assertEquals(id, intent.getLongExtra(AppIntent.EXTRA_BOOK_ID, -1))
            assertEquals("meeting", intent.getStringExtra(AppIntent.EXTRA_CAPTURE_TEMPLATE_ID))
        }
    }

    @Test
    fun keepsLauncherIdsAndUsesTheTitleOnlyForTheLongLabel() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val book = Book(42, "inbox", title = "Inbox title")
        val open = BookShortcuts.openNotebook(context, book)
        val newNote = BookShortcuts.newNote(context, book)
        val template = BookShortcuts.newNote(context, book, CaptureTemplate(id = "task", name = " "))

        assertEquals("notebook-42", open.id)
        assertEquals("template-42", newNote.id)
        assertEquals("template-42-task", template.id)
        for (shortcut in listOf(open, newNote)) {
            assertEquals("inbox", shortcut.shortLabel)
            assertEquals("Inbox title", shortcut.longLabel)
        }
        assertEquals(context.getString(R.string.capture_template), template.shortLabel)
        assertEquals(template.shortLabel, template.longLabel)
    }

    @Test
    fun cancelingTheTemplatePickerDoesNotCreateAShortcut() {
        val id = data.loadBook("inbox", "")
        withChooser(TemplateChooserActivity::class.java) { activity ->
            AppPreferences.setCaptureTemplates(activity, listOf(CaptureTemplate(name = "Task")))
            activity.onBookClicked(id)
            activity.alertDialog!!.cancel()
            shadowOf(android.os.Looper.getMainLooper()).idle()
            assertTrue(activity.isFinishing)
            assertEquals(Activity.RESULT_CANCELED, shadowOf(activity).resultCode)
            assertNull(shadowOf(activity).resultIntent)
        }
    }

    @Test
    fun aDeletedNotebookCancelsBothChoosers() {
        for (clazz in listOf(BookChooserActivity::class.java, TemplateChooserActivity::class.java)) {
            withChooser(clazz) { activity ->
                activity.onBookClicked(-1)
                assertTrue(activity.isFinishing)
                assertEquals(Activity.RESULT_CANCELED, shadowOf(activity).resultCode)
                assertNull(shadowOf(activity).resultIntent)
            }
        }
    }

    private fun withChooser(clazz: Class<out BookChooserActivity>, block: (BookChooserActivity) -> Unit) {
        Robolectric.buildActivity(clazz, Intent(Intent.ACTION_CREATE_SHORTCUT)).use { controller ->
            block(controller.setup().get())
        }
    }

    private fun shortcutIntent(activity: Activity, name: String): Intent {
        assertTrue(activity.isFinishing)
        assertEquals(Activity.RESULT_OK, shadowOf(activity).resultCode)
        val result = shadowOf(activity).resultIntent
        assertEquals(name, result.getStringExtra(Intent.EXTRA_SHORTCUT_NAME))
        return requireNotNull(IntentCompat.getParcelableExtra(result, Intent.EXTRA_SHORTCUT_INTENT, Intent::class.java))
    }
}
