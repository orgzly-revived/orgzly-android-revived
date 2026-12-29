package com.orgzly.android.calendar

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.database.MatrixCursor
import android.net.Uri
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.orgzly.R
import com.orgzly.android.LocalStorage
import com.orgzly.android.TestUtils
import com.orgzly.android.data.DataRepository
import com.orgzly.android.data.DataRepositoryShims
import com.orgzly.android.data.DbRepoBookRepository
import com.orgzly.android.data.SavedSearchRepository
import com.orgzly.android.db.OrgzlyDatabase
import com.orgzly.android.db.entity.SavedSearch
import com.orgzly.android.prefs.AppPreferences
import com.orgzly.android.repos.RepoFactory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Instant
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CalendarManagerTest {
    private lateinit var app: Application
    private lateinit var db: OrgzlyDatabase
    private lateinit var books: TestUtils
    private lateinit var savedSearches: SavedSearchRepository
    private lateinit var manager: CalendarManager
    private lateinit var provider: TestCalendarProvider
    private val originalTimeZone = TimeZone.getDefault()

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        db = OrgzlyDatabase.forMemory(app)
        val shims = DataRepositoryShims.forTest(app, db)
        val repoBooks = DbRepoBookRepository(db)
        val data = DataRepository(
            app, db, RepoFactory(app, repoBooks), app.resources, LocalStorage(app), shims)
        books = TestUtils(data, repoBooks)
        savedSearches = shims.savedSearches
        manager = CalendarManager(app, savedSearches, shims.noteQueries, shims.notebookWorkflows)

        AppPreferences.states(app, "TODO | DONE")
        PreferenceManager.getDefaultSharedPreferences(app).edit()
            .putBoolean(app.getString(R.string.pref_key_calendar_sync_enable), true)
            .apply()
        shadowOf(app).grantPermissions(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
        provider = Robolectric.setupContentProvider(TestCalendarProvider::class.java, CalendarContract.AUTHORITY)
    }

    @After
    fun tearDown() {
        TimeZone.setDefault(originalTimeZone)
        db.close()
    }

    private fun sync(): List<ContentValues> {
        manager.updateCalendar()
        return provider.events
    }

    private fun selectSearch(query: String): Long {
        val id = savedSearches.create(SavedSearch(0, "Calendar", query, 0))
        PreferenceManager.getDefaultSharedPreferences(app).edit()
            .putString(app.getString(R.string.pref_key_calendar_sync_search), id.toString())
            .apply()
        return id
    }

    @Test
    fun `default sync includes scheduled notes and deadlines unless done in their own notebook`() {
        books.setupBook("default", """
            * TODO Scheduled
            SCHEDULED: <2026-01-05 Mon>
            * No state
            DEADLINE: <2026-01-06 Tue>
            * DONE Finished
            SCHEDULED: <2026-01-07 Wed>
            * TODO Undated
        """.trimIndent())
        books.setupBook("custom", """
            #+TODO: DONE | SEEN

            * DONE Still open
            DEADLINE: <2026-01-08 Thu>
            * SEEN Read
            SCHEDULED: <2026-01-09 Fri>
        """.trimIndent())

        assertEquals(listOf("No state", "Scheduled", "Still open"),
            sync().map { it.getAsString(Events.TITLE) }.sorted())
    }

    @Test
    fun `a saved search can explicitly select completed notes`() {
        books.setupBook("reading", """
            #+TODO: UNREAD | SEEN

            * UNREAD Next
            SCHEDULED: <2026-01-05 Mon>
            * SEEN Finished
            DEADLINE: <2026-01-06 Tue>
        """.trimIndent())
        selectSearch("it.done")

        assertEquals("Finished", sync().single().getAsString(Events.TITLE))
    }

    @Test
    fun `a deleted saved search falls back to default sync`() {
        books.setupBook("work", """
            * TODO Pending
            SCHEDULED: <2026-01-05 Mon>
            * DONE Finished
            DEADLINE: <2026-01-06 Tue>
        """.trimIndent())
        val id = selectSearch("it.done")
        savedSearches.delete(setOf(id))

        assertEquals("Pending", sync().single().getAsString(Events.TITLE))
    }

    @Test
    fun `a date without a time spans the same calendar day in UTC`() {
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/Berlin"))
        books.setupBook("work", "* Planning\nSCHEDULED: <2026-01-05 Mon>\n")

        val event = sync().single()
        assertEquals(1, event.getAsInteger(Events.ALL_DAY))
        assertEquals("UTC", event.getAsString(Events.EVENT_TIMEZONE))
        assertEquals(Instant.parse("2026-01-05T00:00:00Z").toEpochMilli(), event.getAsLong(Events.DTSTART))
        assertEquals(Instant.parse("2026-01-06T00:00:00Z").toEpochMilli(), event.getAsLong(Events.DTEND))
    }

    @Test
    fun `a timed deadline keeps local time and the default one hour duration`() {
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/Berlin"))
        books.setupBook("work", "* Meeting\nDEADLINE: <2026-01-05 Mon 14:00>\n")

        val event = sync().single()
        assertEquals(0, event.getAsInteger(Events.ALL_DAY))
        assertEquals("Europe/Berlin", event.getAsString(Events.EVENT_TIMEZONE))
        assertEquals(Instant.parse("2026-01-05T13:00:00Z").toEpochMilli(), event.getAsLong(Events.DTSTART))
        assertEquals(Instant.parse("2026-01-05T14:00:00Z").toEpochMilli(), event.getAsLong(Events.DTEND))
    }

    @Test
    fun `a repeating event uses a recurrence rule and duration instead of an end time`() {
        books.setupBook("work", "* Weekly\nSCHEDULED: <2026-01-05 Mon 14:00 +1w>\n")

        val event = sync().single()
        assertEquals("FREQ=WEEKLY;INTERVAL=1", event.getAsString(Events.RRULE))
        assertEquals("P1H0M0S", event.getAsString(Events.DURATION))
        assertNull(event.get(Events.DTEND))
    }

    @Test
    fun `a newly created calendar uses the default color`() {
        sync()
        assertEquals(0xFFFF6B68.toInt(), provider.calendars.single().getAsInteger(Calendars.CALENDAR_COLOR))
    }

    /** Records the writes from a first sync with no existing calendars or events. */
    class TestCalendarProvider : ContentProvider() {
        val calendars = mutableListOf<ContentValues>()
        val events = mutableListOf<ContentValues>()

        override fun onCreate() = true

        override fun query(
            uri: Uri, projection: Array<out String>?, selection: String?,
            selectionArgs: Array<out String>?, sortOrder: String?
        ) = MatrixCursor(projection ?: emptyArray())

        override fun insert(uri: Uri, values: ContentValues?): Uri {
            val rows = when (uri.path) {
                Calendars.CONTENT_URI.path -> calendars
                Events.CONTENT_URI.path -> events
                else -> error("Unexpected calendar URI $uri")
            }
            rows.add(requireNotNull(values))
            return ContentUris.withAppendedId(uri, rows.size.toLong())
        }

        override fun getType(uri: Uri): String? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
    }
}
