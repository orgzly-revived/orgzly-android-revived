package com.orgzly.android.ui.notes.query.search

import android.text.Spannable
import android.text.SpannableString
import android.text.style.BackgroundColorSpan
import com.orgzly.android.query.Condition

object SearchHighlighter {
    /** Free-text terms of a query, the ones matched against note titles and content. */
    fun terms(condition: Condition?): List<String> = when (condition) {
        is Condition.HasText -> listOf(condition.text).filter { it.isNotBlank() }
        is Condition.And -> condition.operands.flatMap { terms(it) }.distinct()
        is Condition.Or -> condition.operands.flatMap { terms(it) }.distinct()
        else -> emptyList()
    }

    /** Non-overlapping, case-insensitive matches of [terms] in [text], in order. */
    fun ranges(text: CharSequence, terms: List<String>): List<IntRange> {
        val str = text.toString()
        val all = terms.flatMap { term ->
            generateSequence(str.indexOf(term, ignoreCase = true).takeIf { it >= 0 }) { prev ->
                str.indexOf(term, prev + term.length, ignoreCase = true).takeIf { it >= 0 }
            }.map { it until it + term.length }.toList()
        }.sortedWith(compareBy({ it.first }, { -it.last }))

        val result = mutableListOf<IntRange>()
        for (range in all) {
            if (result.isEmpty() || range.first > result.last().last) {
                result.add(range)
            }
        }
        return result
    }

    /** Returns [text] with matches of [terms] highlighted, or [text] itself if there are none. */
    fun highlight(text: CharSequence, terms: List<String>, color: Int): CharSequence {
        if (terms.isEmpty()) return text

        val matches = ranges(text, terms)
        if (matches.isEmpty()) return text

        val spannable = text as? Spannable ?: SpannableString(text)
        for (range in matches) {
            spannable.setSpan(
                BackgroundColorSpan(color), range.first, range.last + 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return spannable
    }
}
