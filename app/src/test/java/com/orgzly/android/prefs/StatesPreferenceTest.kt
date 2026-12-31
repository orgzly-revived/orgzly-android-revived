package com.orgzly.android.prefs

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.orgzly.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StatesPreferenceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun showsCurrentSettingsAndTheEmptyStateSummary() {
        val preference = StatesPreference(context)
        assertEquals(R.layout.pref_dialog_states, preference.dialogLayoutResource)
        AppPreferences.states(context, "  NEXT WAIT | FIN  ")
        assertEquals("NEXT WAIT | FIN", preference.summary)

        AppPreferences.states(context, " | ")
        assertEquals(context.getString(R.string.no_states_defined), preference.summary)
    }

    @Test
    fun mergesKeywordsInFirstSeenOrderAndReplacesThemOnEdit() {
        AppPreferences.states(context, "WAIT NEXT | CLOSED\nNEXT BUG | FIXED CLOSED")
        assertEquals(listOf("WAIT", "NEXT", "BUG"), AppPreferences.todoKeywordsSet(context).toList())
        assertEquals(listOf("CLOSED", "FIXED"), AppPreferences.doneKeywordsSet(context).toList())
        assertEquals("WAIT", AppPreferences.getFirstTodoState(context))
        assertEquals("CLOSED", AppPreferences.getFirstDoneState(context))

        AppPreferences.states(context, "|")
        assertNull(AppPreferences.getFirstTodoState(context))
        assertNull(AppPreferences.getFirstDoneState(context))
    }
}
