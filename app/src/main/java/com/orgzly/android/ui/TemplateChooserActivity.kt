package com.orgzly.android.ui

import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.orgzly.R
import com.orgzly.android.db.entity.Book
import com.orgzly.android.prefs.AppPreferences
import com.orgzly.android.ui.capture.getDisplayName

/** Creates a new-note shortcut with an optional capture template and a fallback notebook. */
class TemplateChooserActivity : BookChooserActivity() {
    override fun onBookSelected(book: Book) {
        val templates = AppPreferences.captureTemplates(this)
        if (templates.isEmpty()) {
            finishWithShortcut(BookShortcuts.newNote(this, book))
            return
        }

        val labels = arrayOf(getString(R.string.widget_capture_template_default_note)) +
            templates.mapIndexed { index, template ->
                template.getDisplayName(getString(R.string.capture_template_numbered, index + 1))
            }

        alertDialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.select_capture_template)
            .setItems(labels) { _, which ->
                val template = if (which == 0) null else templates[which - 1]
                finishWithShortcut(BookShortcuts.newNote(this, book, template))
            }
            .setNegativeButton(android.R.string.cancel) { _, _ -> cancelShortcut() }
            .setOnCancelListener { cancelShortcut() }
            .show()
    }
}
