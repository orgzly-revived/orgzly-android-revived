package com.orgzly.android.ui

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import com.orgzly.BuildConfig
import com.orgzly.R
import com.orgzly.android.App
import com.orgzly.android.db.entity.Book
import com.orgzly.android.ui.books.BooksFragment
import com.orgzly.android.util.LogUtils

/** Selects a notebook for a launcher shortcut. */
open class BookChooserActivity : CommonActivity(), BooksFragment.Listener {
    override fun onCreate(savedInstanceState: Bundle?) {
        App.appComponent.inject(this)
        super.onCreate(savedInstanceState)
        if (BuildConfig.LOG_DEBUG) LogUtils.d(TAG, savedInstanceState)

        setContentView(R.layout.activity_bookchooser)
        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(R.id.activity_bookchooser_main, BooksFragment.getInstance(false), BooksFragment.FRAGMENT_TAG)
                .commit()
        }
    }

    final override fun onBookClicked(bookId: Long) {
        if (BuildConfig.LOG_DEBUG) LogUtils.d(TAG, bookId, intent.action)
        if (intent.action != Intent.ACTION_CREATE_SHORTCUT) return

        val book = dataRepository.getBook(bookId)
        if (book == null) {
            Toast.makeText(this, R.string.book_does_not_exist_anymore, Toast.LENGTH_SHORT).show()
            cancelShortcut()
            return
        }
        onBookSelected(book)
    }

    protected open fun onBookSelected(book: Book) {
        finishWithShortcut(BookShortcuts.openNotebook(this, book))
    }

    protected fun finishWithShortcut(shortcut: ShortcutInfoCompat) {
        setResult(RESULT_OK, ShortcutManagerCompat.createShortcutResultIntent(this, shortcut))
        finish()
    }

    protected fun cancelShortcut() {
        setResult(RESULT_CANCELED)
        finish()
    }

    companion object {
        private val TAG = BookChooserActivity::class.java.name
    }
}
