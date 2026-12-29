package com.orgzly.android.widgets

import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.orgzly.R
import com.orgzly.android.AppDataRule
import com.orgzly.android.AppIntent
import com.orgzly.android.db.entity.SavedSearch
import com.orgzly.android.external.actionhandlers.ManageWidgets
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ListWidgetProviderTest {
    @get:Rule
    val data = AppDataRule()

    @Test
    fun `widget prompts for a new search when the selected search is deleted`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val manager = AppWidgetManager.getInstance(app)
        val widgets = shadowOf(manager)
        val widgetId = widgets.createWidget(ListWidgetProvider::class.java, R.layout.list_widget)
        val provider = widgets.getAppWidgetProviderFor(widgetId)
        val handler = ManageWidgets()
        val searches = handler.savedSearches
        val id = searches.create(SavedSearch(0, "Work", "b.work", 0))

        fun selection() = widgets.getViewFor(widgetId)
            .findViewById<TextView>(R.id.list_widget_header_selection).text.toString()

        fun listedWidgets() = handler.handle(Intent("com.orgzly.android.GET_WIDGETS"), app)?.result

        handler.handle(Intent("com.orgzly.android.SET_WIDGET").apply {
            putExtra("WIDGET_ID", widgetId)
            putExtra("SAVED_SEARCH_NAME", "Work")
        }, app)
        provider.onReceive(app, shadowOf(app).broadcastIntents.last {
            it.action == AppIntent.ACTION_SET_LIST_WIDGET_SELECTION
        })
        assertEquals("Work", selection())
        assertEquals(mapOf(widgetId to searches.get(id)), listedWidgets())

        searches.delete(setOf(id))
        provider.onUpdate(app, manager, intArrayOf(widgetId))

        val prompt = app.getString(R.string.list_widget_select_search)
        assertEquals(prompt, selection())
        assertEquals(mapOf(widgetId to SavedSearch(0, prompt, "", 0)), listedWidgets())
    }
}
