package com.orgzly.android

import com.orgzly.android.db.entity.Book
import org.junit.Assert.assertEquals
import org.junit.Test

class BookTitleTest {
    @Test
    fun usesTheFileNameOnlyWhenTheTitleIsAbsent() {
        val book = Book.forName("inbox")
        assertEquals("inbox", book.displayTitle)
        assertEquals("Notes", book.copy(title = "Notes").displayTitle)
        assertEquals("", book.copy(title = "").displayTitle)
    }
}
