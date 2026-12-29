package com.orgzly.android.data

import com.orgzly.android.db.OrgzlyDatabase
import com.orgzly.android.prefs.StateWorkflows
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import javax.inject.Inject

/** Reads the workflows declared by notebooks. Other notebooks use the app's settings. */
class NotebookWorkflowRepository @Inject constructor(db: OrgzlyDatabase) {
    private val books = db.book()

    fun getWorkflows(): Map<Long, StateWorkflows> =
        BookWorkflow.declaredBy(books.getPrefaces())

    fun observeWorkflows(): Flow<Map<Long, StateWorkflows>> =
        books.getPrefacesFlow()
            .map { BookWorkflow.declaredBy(it) }
            .distinctUntilChangedBy { workflows -> workflows.mapValues { it.value.toString() } }
            .flowOn(Dispatchers.Default)

    fun getDoneStates(): NotebookDoneStates =
        NotebookDoneStates.declaredBy(books.getPrefaces())

    // A change to just the TODO keywords affects searches but does not require redrawing notes.
    fun observeDoneStates(): Flow<NotebookDoneStates> =
        books.getPrefacesFlow()
            .map { NotebookDoneStates.declaredBy(it) }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)
}
