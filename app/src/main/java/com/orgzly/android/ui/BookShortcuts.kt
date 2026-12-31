package com.orgzly.android.ui

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.graphics.drawable.IconCompat
import com.orgzly.R
import com.orgzly.android.AppIntent
import com.orgzly.android.db.entity.Book
import com.orgzly.android.displayTitle
import com.orgzly.android.ui.capture.CaptureTemplate
import com.orgzly.android.ui.capture.getDisplayName
import com.orgzly.android.ui.main.MainActivity
import com.orgzly.android.ui.share.ShareActivity

/** Launcher IDs must stay stable when users recreate an existing shortcut. */
internal object BookShortcuts {
    fun openNotebook(context: Context, book: Book): ShortcutInfoCompat {
        val intent = Intent(context, MainActivity::class.java)
            .setAction(Intent.ACTION_MAIN)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            .putExtra(AppIntent.EXTRA_BOOK_ID, book.id)

        return ShortcutInfoCompat.Builder(context, "notebook-${book.id}")
            .setShortLabel(book.name)
            .setLongLabel(book.displayTitle)
            .setIcon(IconCompat.createWithResource(context, R.mipmap.cic_shortcut_notebook))
            .setIntent(intent)
            .build()
    }

    fun newNote(context: Context, book: Book, template: CaptureTemplate? = null): ShortcutInfoCompat {
        val intent = ShareActivity.createNewNoteIntent(context)
            .putExtra(AppIntent.EXTRA_BOOK_ID, book.id)

        val id = if (template == null) {
            "template-${book.id}"
        } else {
            intent.putExtra(AppIntent.EXTRA_CAPTURE_TEMPLATE_ID, template.id)
            "template-${book.id}-${template.id}"
        }
        val label = template?.getDisplayName(context.getString(R.string.capture_template))

        return ShortcutInfoCompat.Builder(context, id)
            .setShortLabel(label ?: book.name)
            .setLongLabel(label ?: book.displayTitle)
            .setIcon(IconCompat.createWithResource(context, R.mipmap.cic_shortcut_new_note))
            .setIntent(intent)
            .build()
    }
}
