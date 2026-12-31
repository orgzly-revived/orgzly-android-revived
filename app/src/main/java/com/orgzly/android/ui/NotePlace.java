package com.orgzly.android.ui;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

/**
 * Selected target note.
 * Used when pasting or creating new notes.
 */
public class NotePlace {
    private long bookId;
    private long noteId;
    private Place place;
    private final String datetreeParent;

    public NotePlace(long bookId) {
        this.bookId = bookId;
        place = Place.UNSPECIFIED;
        this.datetreeParent = null;
    }

    public NotePlace(long bookId, long noteId, Place place) {
        this(bookId, noteId, place, null);
    }

    public NotePlace(long bookId, long noteId, Place place, @Nullable String datetreeParent) {
           this.bookId = bookId;
           this.noteId = noteId;
           this.place = place;
           this.datetreeParent = datetreeParent;
    }

    public long getBookId() {
        return bookId;
    }

    public long getNoteId() {
        return noteId;
    }

    @NotNull
    public Place getPlace() {
        return place;
    }

    public void setPlace(Place _place) { place = _place; }

   @Nullable
   public String getDatetreeParent() { return datetreeParent; }

    public String toString() {
        String showDTParent = Objects.requireNonNullElse(datetreeParent, "null");
        return "Book#" + bookId + " Note#" + noteId + " Place#" + place + " dateTreeParent#" + showDTParent;
    }
}

