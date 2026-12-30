package com.orgzly.android.sync

import android.os.Build
import com.orgzly.android.BookFormat
import com.orgzly.android.BookName
import com.orgzly.android.NotesOrgExporter
import com.orgzly.android.data.DataRepository
import com.orgzly.android.db.entity.BookAction
import com.orgzly.android.git.GitBookCommit
import com.orgzly.android.repos.GitRepo
import com.orgzly.android.repos.RepoIgnoreNode
import com.orgzly.android.repos.SyncRepo
import com.orgzly.android.repos.VersionedRook
import kotlinx.coroutines.CancellationException
import org.eclipse.jgit.ignore.IgnoreNode
import java.io.File
import java.io.IOException

/** Resolve same-name ambiguities globally, then finish one repository at a time. */
internal class SyncBatch(
    private val data: DataRepository,
    private val repos: List<SyncRepo>
) {
    private fun destination(book: BookNamesake): String? = when {
        book.book.hasLink() -> book.book.linkRepo!!.url
        book.status == BookSyncStatus.ONLY_BOOK_WITHOUT_LINK_AND_ONE_REPO -> repos.single().uri.toString()
        else -> book.rooks.singleOrNull()?.repoUri?.toString()
    }

    suspend fun run(
        books: Collection<BookNamesake>,
        stopped: () -> Boolean = { false },
        progress: suspend (SyncState.Type, BookNamesake, Int) -> Unit = { _, _, _ -> }
    ): Map<String, Exception> {
        val failures = linkedMapOf<String, Exception>()
        val groups = books.groupBy(::destination).toMutableMap()
        var count = 0

        fun checkStopped() {
            if (stopped()) throw CancellationException()
        }

        suspend fun record(book: BookNamesake, action: BookAction) {
            data.setBookLastActionAndSyncStatus(book.book.book.id, action, book.status.toString())
            progress(SyncState.Type.BOOK_ENDED, book, ++count)
        }

        suspend fun syncGroup(group: List<BookNamesake>, git: GitRepo?) {
            if (git == null) {
                for (book in group) {
                    checkStopped()
                    progress(SyncState.Type.BOOK_STARTED, book, count)
                    val action = try {
                        SyncUtils.syncNamesake(data, book)
                    } catch (e: Exception) {
                        errorAction(e)
                    }
                    record(book, action)
                }
                return
            }

            val actions = mutableMapOf<BookNamesake, BookAction>()
            GitBatch(data, git).use { batch ->
                for (book in group) {
                    checkStopped()
                    progress(SyncState.Type.BOOK_STARTED, book, count)
                    try {
                        batch.prepare(book)
                    } catch (e: Exception) {
                        actions[book] = errorAction(e)
                    }
                }
                checkStopped()
                try {
                    batch.commit()
                    for (book in group) {
                        if (book in actions) continue
                        actions[book] = try {
                            batch.finish(book)
                        } catch (e: Exception) {
                            errorAction(e)
                        }
                    }
                    // Also retry a previously failed push when there are no new edits.
                    checkStopped()
                    git.pushIfNeeded()
                } catch (e: Exception) {
                    val failure = errorAction(e)
                    failures[git.uri.toString()] = e
                    for (book in group) {
                        if (actions[book]?.type != BookAction.Type.ERROR) actions[book] = failure
                    }
                }
            }
            for (book in group) record(book, actions.getValue(book))
        }

        for (repo in repos) {
            checkStopped()
            syncGroup(groups.remove(repo.uri.toString()).orEmpty(), repo as? GitRepo)
        }
        // Unlinked notebooks and ambiguous or unavailable repositories.
        for (group in groups.values) syncGroup(group, null)
        return failures
    }

    private fun errorAction(e: Exception): BookAction {
        if (e is CancellationException) throw e
        return BookAction.forNow(BookAction.Type.ERROR, e.localizedMessage.orEmpty())
    }
}

private class GitBatch(private val data: DataRepository, private val repo: GitRepo) : AutoCloseable {
    private val edits = linkedMapOf<String, GitBookCommit.Edit>()
    private val ignores by lazy { RepoIgnoreNode(repo) }
    private val gitIgnores = mutableMapOf<File, IgnoreNode>()
    private lateinit var result: GitBookCommit.Result
    private val conflicts get() = result.conflicts
    private val branch by lazy { "branch '${repo.currentBranch}'" }

    // Unlinking can leave a previous sync revision behind. Only reuse a currently linked path.
    private val BookNamesake.savePath: String
        get() = latestLinkedRook?.let { BookName.getRepoRelativePath(it.repoUri, it.uri) }
            ?: BookName.repoRelativePath(name, BookFormat.ORG)

    fun prepare(book: BookNamesake) {
        when (book.status) {
            BookSyncStatus.ONLY_BOOK_WITH_LINK,
            BookSyncStatus.ONLY_BOOK_WITHOUT_LINK_AND_ONE_REPO,
            BookSyncStatus.BOOK_WITH_LINK_LOCAL_MODIFIED,
            BookSyncStatus.CONFLICT_BOTH_BOOK_AND_ROOK_MODIFIED -> {
                val path = book.savePath
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ignores.ensurePathIsNotIgnored(path)
                if (book.latestLinkedRook == null) checkNewPath(path)
                val file = data.getTempBookFile()
                try {
                    NotesOrgExporter(data).exportBook(book.book.book, file)
                    edits[path] = GitBookCommit.Edit(file, book.book.syncedTo?.revision,
                        book.status == BookSyncStatus.CONFLICT_BOTH_BOOK_AND_ROOK_MODIFIED)
                } catch (e: Exception) {
                    file.delete()
                    throw e
                }
            }
            else -> Unit
        }
    }

    // Building an in-memory index bypasses "git add". Respect Git's ignore files for new
    // paths, including ignored parent directories, and never replace an untracked file.
    private fun checkNewPath(path: String) {
        fun rules(file: File) = gitIgnores.getOrPut(file) {
            IgnoreNode().apply { if (file.isFile) file.inputStream().use { parse(it) } }
        }

        val parts = path.split('/')
        if (parts.any { it.isEmpty() || it == "." || it == ".." || it.equals(".git", true) }) {
            throw IOException("Invalid Git path: $path")
        }
        val nodes = mutableListOf(0 to rules(repo.bookFile(".git/info/exclude")))
        for (i in parts.indices) {
            val directory = parts.take(i).joinToString("/")
            val file = repo.bookFile(parts.take(i + 1).joinToString("/"))
            val isDirectory = i < parts.lastIndex
            if (file.exists() && (!isDirectory || !file.isDirectory)) {
                throw IOException("Path already exists: $file")
            }
            nodes.add(i to rules(File(repo.bookFile(directory), ".gitignore")))
            val ignored = nodes.asReversed().firstNotNullOfOrNull { (start, node) ->
                node.checkIgnored(parts.subList(start, i + 1).joinToString("/"), isDirectory)
            }
            if (ignored == true) throw IOException("Path ignored by Git: $path")
        }
    }

    fun commit() {
        result = repo.commitBooks(edits)
    }

    fun finish(book: BookNamesake): BookAction {
        if (book.status == BookSyncStatus.NO_CHANGE) return SyncUtils.syncNamesake(data, book)
        val path = book.savePath
        if (path in result.deferred) {
            return BookAction.forNow(BookAction.Type.ERROR,
                "Local changes pending. Resolve the Git conflicts on $branch and sync again.")
        }
        if (path in edits) {
            val version = repo.bookVersion(path, result)
            if (edits.getValue(path).remoteChanged && path !in conflicts) {
                load(book, version)
            } else {
                data.markBookSaved(book.book.book, version)
            }
            if (path in conflicts) {
                return BookAction.forNow(BookAction.Type.ERROR, "Merge conflict. Saved to $branch.")
            }
            return BookAction.forNow(BookAction.Type.INFO, BookSyncStatus.BOOK_WITH_LINK_LOCAL_MODIFIED.msg(branch))
        }

        when (book.status) {
            BookSyncStatus.NO_BOOK_ONE_ROOK,
            BookSyncStatus.DUMMY_WITHOUT_LINK_AND_ONE_ROOK,
            BookSyncStatus.DUMMY_WITH_LINK,
            BookSyncStatus.BOOK_WITH_LINK_AND_ROOK_MODIFIED -> {
                load(book, book.latestLinkedRook ?: book.rooks.single())
                return BookAction.forNow(BookAction.Type.INFO, book.status.msg(branch))
            }
            else -> Unit
        }
        return SyncUtils.syncNamesake(data, book)
    }

    private fun load(book: BookNamesake, version: VersionedRook) {
        val name = BookName.fromRook(version)
        data.loadBookFromFile(name.name, name.format, repo.bookFile(name.repoRelativePath),
            version, expectedBook = book.book.book)
    }

    override fun close() {
        edits.values.forEach { it.file.delete() }
    }
}
