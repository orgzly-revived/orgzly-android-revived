package com.orgzly.android

import com.orgzly.android.db.entity.Book

/** A declared #+TITLE takes precedence over the notebook name, even if it is empty. */
val Book.displayTitle: String
    get() = title ?: name
