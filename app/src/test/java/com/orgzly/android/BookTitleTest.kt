package com.orgzly.android

import com.orgzly.android.db.entity.Book
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BookTitleTest {
    @Test
    fun usesTheFileNameOnlyWhenTheTitleIsAbsent() {
        val book = Book.forName("inbox")
        assertEquals("inbox", BookUtils.getFragmentTitleForBook(book))
        assertEquals("Notes", BookUtils.getFragmentTitleForBook(book.copy(title = "Notes")))
        assertEquals("", BookUtils.getFragmentTitleForBook(book.copy(title = "")))
        assertNull(BookUtils.getFragmentTitleForBook(null))
    }
}
