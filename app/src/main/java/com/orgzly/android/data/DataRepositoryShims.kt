package com.orgzly.android.data

import android.content.Context
import androidx.annotation.VisibleForTesting
import com.orgzly.android.db.OrgzlyDatabase
import javax.inject.Inject

/** Repositories used by the legacy [DataRepository] facade during incremental extraction. */
class DataRepositoryShims @Inject constructor(
    val savedSearches: SavedSearchRepository,
    val noteQueries: NoteQueryRepository,
    val notebookWorkflows: NotebookWorkflowRepository
) {
    companion object {
        /** Creates the facade's delegates using the test database. */
        @JvmStatic
        @VisibleForTesting
        fun forTest(context: Context, db: OrgzlyDatabase): DataRepositoryShims {
            val workflows = NotebookWorkflowRepository(db)
            return DataRepositoryShims(
                SavedSearchRepository(db),
                NoteQueryRepository(context, db, workflows),
                workflows
            )
        }
    }
}
