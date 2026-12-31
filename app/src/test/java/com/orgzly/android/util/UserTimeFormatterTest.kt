package com.orgzly.android.util

import android.content.Context
import android.provider.Settings
import android.text.format.DateUtils
import androidx.test.core.app.ApplicationProvider
import com.orgzly.android.ui.dialogs.TimestampDialogViewModel
import com.orgzly.org.datetime.OrgDateTime
import com.orgzly.org.datetime.OrgRange
import org.joda.time.DateTime
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Calendar

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class UserTimeFormatterTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val formatter = UserTimeFormatter(context)
    private val dateFlags = DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH or
        DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_WEEKDAY

    @Test
    fun dateOnlyUsesTheAgendaLabelWithoutAMidnightTime() {
        val date = OrgDateTime.parse("<2025-02-13 Thu>")
        val millis = date.calendar.timeInMillis
        val expected = DateUtils.formatDateRange(context, millis, millis, dateFlags)

        assertEquals(expected, formatter.formatAll(date))
        assertEquals(expected, formatter.formatDate(date))
        assertEquals(expected, formatter.formatDate(DateTime(millis)))
        assertEquals(expected, formatter.formatAll(OrgRange.parse("[2025-02-13 Thu]")).toString())
    }

    @Test
    fun showsOneTimeRangeFollowedByTheRepeaterAndDelay() {
        val date = OrgDateTime.parse("<2025-02-13 Thu 13:15-14:30 ++1w -2d>")
        val start = date.calendar.timeInMillis
        val end = date.endCalendar.timeInMillis
        val label = DateUtils.formatDateRange(context, start, start, dateFlags)
        val time = DateUtils.formatDateRange(context, start, end, DateUtils.FORMAT_SHOW_TIME)

        assertEquals("$label $time ++1w -2d", formatter.formatAll(date))
    }

    @Test
    fun separatesTwoFullTimestampsAndClearsTheBufferBetweenCalls() {
        val range = OrgRange.parse("<2025-02-13 Thu 09:00>--<2025-02-14 Fri 12:30>")
        val first = formatter.formatAll(range.startTime)
        val last = formatter.formatAll(requireNotNull(range.endTime))

        assertEquals("$first — $last", formatter.formatAll(range).toString())
        assertEquals(first, formatter.formatAll(range.startTime))
    }

    @Test
    fun usesTheDeviceTimeFormatForSingleTimes() {
        val date = OrgDateTime.parse("<2025-02-13 Thu 13:15>")
        val millis = date.calendar.timeInMillis
        val label = DateUtils.formatDateRange(context, millis, millis, dateFlags)
        for (mode in listOf("12", "24")) {
            Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, mode)
            val time = DateUtils.formatDateRange(context, millis, millis, DateUtils.FORMAT_SHOW_TIME)
            assertEquals("$label $time", formatter.formatAll(date))
        }
    }

    @Test
    fun pickerLabelsShowTheSelectedValuesEvenWhenTheirCheckboxesAreOff() {
        val selection = TimestampDialogViewModel.DateTime
            .getInstance("<2025-02-13 Thu 09:05-14:30 ++1w -2d>")
            .copy(isTimeUsed = false, isEndTimeUsed = false, isRepeaterUsed = false, isDelayUsed = false)
        val date = Calendar.getInstance().apply { set(2025, Calendar.FEBRUARY, 13) }
        fun time(hour: Int, minute: Int): String {
            val millis = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, hour)
                set(Calendar.MINUTE, minute)
            }.timeInMillis
            return DateUtils.formatDateRange(context, millis, millis, DateUtils.FORMAT_SHOW_TIME)
        }

        assertEquals(
            formatter.formatDate(date.timeInMillis),
            formatter.formatDate(selection.year, selection.month, selection.day)
        )
        assertEquals(time(9, 5), formatter.formatTime(selection.hour, selection.minute))
        assertEquals(time(14, 30), formatter.formatTime(selection.endHour, selection.endMinute))
    }
}
