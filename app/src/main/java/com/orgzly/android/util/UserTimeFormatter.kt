package com.orgzly.android.util

import android.content.Context
import android.text.SpannableStringBuilder
import android.text.format.DateUtils
import com.orgzly.org.datetime.OrgDateTime
import com.orgzly.org.datetime.OrgRange
import org.joda.time.DateTime
import java.util.Calendar
import java.util.Formatter
import java.util.Locale

/** Formats Org timestamps and calendar fields using the device's date and time settings. */
class UserTimeFormatter(private val context: Context) {
    // Reuse the formatter and its buffer when binding a list of notes.
    private val buffer = StringBuilder(50)
    private val formatter by lazy(LazyThreadSafetyMode.NONE) { Formatter(buffer, Locale.getDefault()) }

    fun formatAll(range: OrgRange): CharSequence = SpannableStringBuilder().apply {
        append(formatAll(range.startTime))
        range.endTime?.let { append(" — ").append(formatAll(it)) }
    }

    fun formatAll(time: OrgDateTime): String = buildString {
        append(formatDate(time))
        if (time.hasTime()) {
            val start = time.calendar.timeInMillis
            val end = if (time.hasEndTime()) time.endCalendar.timeInMillis else start
            append(' ').append(format(start, end, DateUtils.FORMAT_SHOW_TIME))
        }
        if (time.hasRepeater()) append(' ').append(time.repeater)
        if (time.hasDelay()) append(' ').append(time.delay)
    }

    fun formatDate(date: DateTime): String = formatDate(date.millis)

    fun formatDate(time: OrgDateTime): String = formatDate(time.calendar.timeInMillis)

    /** [month] is zero-based, as in [Calendar]. */
    fun formatDate(year: Int, month: Int, day: Int): String =
        formatDate(Calendar.getInstance().apply { set(year, month, day) }.timeInMillis)

    fun formatDate(timestamp: Long): String {
        val flags = DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH or
            DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_WEEKDAY
        return format(timestamp, timestamp, flags)
    }

    fun formatTime(hour: Int, minute: Int): String {
        val time = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
        }.timeInMillis
        return format(time, time, DateUtils.FORMAT_SHOW_TIME)
    }

    private fun format(start: Long, end: Long, flags: Int): String {
        buffer.setLength(0)
        return DateUtils.formatDateRange(context, formatter, start, end, flags).toString()
    }
}
