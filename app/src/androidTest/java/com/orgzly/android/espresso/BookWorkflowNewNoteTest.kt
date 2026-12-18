package com.orgzly.android.espresso

import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import com.orgzly.R
import com.orgzly.android.OrgzlyTest
import com.orgzly.android.RetryTestRule
import com.orgzly.android.espresso.util.EspressoUtils.onBook
import com.orgzly.android.espresso.util.EspressoUtils.scroll
import com.orgzly.android.prefs.AppPreferences
import com.orgzly.android.ui.main.MainActivity
import com.orgzly.android.ui.share.ShareActivity
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** The editor offers a new note only a state its notebook declares, starting from the setting. */
class BookWorkflowNewNoteTest : OrgzlyTest() {
    @get:Rule
    val retryTestRule = RetryTestRule()

    @Before
    override fun setUp() {
        super.setUp()

        AppPreferences.states(context, "TODO | DONE")
        AppPreferences.newNoteState(context, "TODO")

        testUtils.setupBook("book-a", "#+TODO: WAIT | CNCL\n\n* Note\n")
        testUtils.setupBook("book-b", "* Note\n")
    }

    @Test
    fun testNewNoteStartsInTheNotebooksFirstState() {
        ActivityScenario.launch(MainActivity::class.java)
        onBook(0).perform(click())
        onView(withId(R.id.fab)).perform(click())

        onView(withId(R.id.state_button)).check(matches(withText("WAIT")))
    }

    /** Only sharing lets the editor move a new note to another notebook. */
    @Test
    fun testChangingTheNotebookChangesTheState() {
        ActivityScenario.launch<ShareActivity>(
            Intent(context, ShareActivity::class.java)
                .setAction(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, "Shared"))

        moveTo("book-b")
        onView(withId(R.id.state_button)).check(matches(withText("TODO")))

        moveTo("book-a")
        onView(withId(R.id.state_button)).check(matches(withText("WAIT")))
    }

    private fun moveTo(book: String) {
        onView(withId(R.id.location_button)).perform(scroll(), click())
        onView(withText(book)).perform(click())
    }
}
