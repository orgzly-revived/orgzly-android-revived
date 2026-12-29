package com.orgzly.android.data

import android.content.Context
import android.text.TextUtils
import androidx.sqlite.db.SupportSQLiteQuery
import androidx.sqlite.db.SupportSQLiteQueryBuilder
import com.orgzly.BuildConfig
import com.orgzly.android.db.OrgzlyDatabase
import com.orgzly.android.db.dao.NoteDao
import com.orgzly.android.db.dao.NoteViewDao
import com.orgzly.android.db.entity.NoteView
import com.orgzly.android.prefs.StateWorkflows
import com.orgzly.android.query.Query
import com.orgzly.android.query.sql.SqliteQueryBuilder
import com.orgzly.android.query.user.InternalQueryParser
import com.orgzly.android.util.LogUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import javax.inject.Inject

class NoteQueryRepository @Inject constructor(
    private val context: Context,
    private val db: OrgzlyDatabase
) {
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observe(queryString: String): Flow<List<NoteView>> {
        val parser = InternalQueryParser()

        val query = parser.parse(queryString)

        // The SQL holds each notebook's workflow, so it is rebuilt whenever one changes.
        return db.book().getPrefacesFlow()
            .map { BookWorkflow.declaredBy(it) }
            .distinctUntilChangedBy { workflows -> workflows.mapValues { it.value.toString() } }
            .flowOn(Dispatchers.Default)
            .flatMapLatest { workflows -> db.noteView().runQueryFlow(buildSqlQuery(query, workflows)) }
    }

    fun search(query: Query): List<NoteView> {
        val sqlQuery = buildSqlQuery(query)

        return db.noteView().runQuery(sqlQuery)
    }

    private fun buildSqlQuery(
        query: Query,
        workflows: Map<Long, StateWorkflows> = BookWorkflow.declaredBy(db.book().getPrefaces())
    ): SupportSQLiteQuery {
        val queryBuilder = SqliteQueryBuilder(context, workflows)

        val (selection, selectionArgs, having, orderBy) = queryBuilder.build(query)

        val s = mutableListOf<String>()

        if (query.condition != null) {
            s.add(selection)
        }

        if (query.options.agendaDays > 0) {
            s.add("((scheduled_range_id IS NOT NULL AND scheduled_is_active = 1) OR (deadline_range_id IS NOT NULL AND deadline_is_active = 1) OR event_timestamp IS NOT NULL)")
        }

        if (!s.isEmpty() || !query.sortOrders.isEmpty()) {
            s.add(NoteDao.WHERE_EXISTING_NOTES)
        }

        val selection2 = if (s.isEmpty()) "0" else TextUtils.join(" AND ", s)

        // For agenda, group by event timestamp too
        val groupBy = if (query.isAgenda()) {
            "id, event_timestamp"
        } else {
            "id"
        }

        val supportQuery = SupportSQLiteQueryBuilder
                .builder("(${NoteViewDao.QUERY_WITH_NOTE_EVENTS})")
                .selection(selection2, selectionArgs.toTypedArray())
                .groupBy(groupBy)
                .having(having)
                .orderBy(orderBy)
                .create()

        if (BuildConfig.LOG_DEBUG)
            LogUtils.d(TAG, "Selecting notes using query $query "
                    + "with selection args $selectionArgs\n${supportQuery.sql}")

        return supportQuery
    }

    companion object {
        private val TAG = NoteQueryRepository::class.java.name
    }
}
