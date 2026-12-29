package com.orgzly.android.widgets

import android.content.Intent
import android.view.View
import android.widget.FrameLayout
import com.orgzly.R
import com.orgzly.android.AppDataRule
import com.orgzly.android.AppIntent
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ListWidgetServiceTest {
    @get:Rule
    val data = AppDataRule()

    @Test
    fun `widget filters and marks notes using the current notebook workflow`() {
        val bookId = data.loadBook("reading", "#+TODO: UNREAD | SEEN\n\n* SEEN Article\n")
        val controller = Robolectric.buildService(ListWidgetService::class.java).create()
        val service = controller.get()
        val factory = service.onGetViewFactory(Intent().putExtra(AppIntent.EXTRA_QUERY_STRING, "it.done"))
        try {
            factory.onDataSetChanged()
            assertEquals(1, factory.count)
            val row = factory.getViewAt(0)!!.apply(service, FrameLayout(service))
            assertEquals(View.GONE, row.findViewById<View>(R.id.item_list_widget_done).visibility)

            data.dataRepository.setBookPreface(bookId, "#+TODO: SEEN | UNREAD\n")
            factory.onDataSetChanged()
            assertEquals(0, factory.count)
        } finally {
            factory.onDestroy()
            controller.destroy()
        }
    }
}
