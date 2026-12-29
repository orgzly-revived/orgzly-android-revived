package com.orgzly.android.ui.settings

import androidx.preference.ListPreference
import com.orgzly.R
import com.orgzly.android.AppDataRule
import com.orgzly.android.db.entity.SavedSearch
import com.orgzly.android.prefs.AppPreferences
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CalendarSettingsTest {
    @get:Rule
    val data = AppDataRule()

    @Test
    fun `calendar options show saved searches and store the selected id`() {
        val controller = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        try {
            val activity = controller.get()
            val fragments = activity.supportFragmentManager
            fun currentScreen(): SettingsFragment {
                fragments.executePendingTransactions()
                return fragments.findFragmentById(R.id.activity_settings_container) as SettingsFragment
            }

            val id = currentScreen().savedSearches.create(SavedSearch(0, "Work calendar", "b.work", 0))
            activity.onPreferenceScreen("prefs_screen_sync")
            val key = activity.getString(R.string.pref_key_calendar_sync_search)
            val options = checkNotNull(currentScreen().findPreference<ListPreference>(key))

            assertEquals("-1", options.entryValues.first())
            assertEquals("Work calendar", options.entries.last())
            options.setValueIndex(options.entries.lastIndex)
            assertEquals(id, AppPreferences.calendarSyncSearchId(activity))
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
