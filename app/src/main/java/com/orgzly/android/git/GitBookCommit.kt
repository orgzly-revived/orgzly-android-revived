package com.orgzly.android.git

import org.eclipse.jgit.api.Git
import org.eclipse.jgit.api.errors.GitAPIException
import org.eclipse.jgit.dircache.DirCache
import org.eclipse.jgit.dircache.DirCacheCheckout
import org.eclipse.jgit.dircache.DirCacheEditor
import org.eclipse.jgit.dircache.DirCacheEntry
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.FileMode
import org.eclipse.jgit.lib.ObjectId
import org.eclipse.jgit.lib.ObjectInserter
import org.eclipse.jgit.merge.MergeStrategy
import org.eclipse.jgit.merge.ResolveMerger
import org.eclipse.jgit.revwalk.RevCommit
import org.eclipse.jgit.revwalk.RevWalk
import org.eclipse.jgit.revwalk.filter.RevFilter
import org.eclipse.jgit.treewalk.TreeWalk
import java.io.File
import java.io.IOException

/** Build the complete local tree before touching the index or the working copy. */
class GitBookCommit(private val git: Git) {
    private val repo = git.repository

    data class Edit(val file: File, val revision: String?, val remoteChanged: Boolean)

    data class Result(
        val conflicts: Set<String> = emptySet(),
        val updated: Set<String> = emptySet(),
        val commit: RevCommit? = null,
        val deferred: Set<String> = emptySet()
    )

    @Throws(IOException::class)
    fun commit(
        beforeFetch: RevCommit?,
        fetched: RevCommit?,
        edits: Map<String, Edit>,
        returnTarget: RevCommit?
    ): Result {
        if (edits.isEmpty()) return Result()
        try {
            val status = git.status().call()
            if (status.hasUncommittedChanges()) throw IOException("Uncommitted changes in Git repository")
            val current: ObjectId? = repo.resolve(Constants.HEAD) // null for an unborn branch
            if (current != fetched) throw IOException("Git HEAD changed during sync")

            val local = if (fetched == null) DirCache.newInCore() else
                repo.newObjectReader().use { DirCache.read(it, fetched.tree) }
            var tree = editTree(local, edits.keys) { path, inserter ->
                val file = edits.getValue(path).file
                file.inputStream().use { inserter.insert(Constants.OBJ_BLOB, file.length(), it) }
            }

            val concurrent = edits.filterValues { it.remoteChanged }
            var planned = local
            var unmerged = emptySet<String>()
            var forkPoint: RevCommit? = null
            if (concurrent.isNotEmpty()) {
                if (fetched == null) throw IOException("Missing Git HEAD for notebook merge")
                val revisions = RevWalk(repo).use { walk ->
                    concurrent.mapValues { (path, edit) ->
                        val revision = edit.revision ?: throw IOException("Missing Git revision for $path")
                        walk.parseCommit(ObjectId.fromString(revision))
                    }
                }
                val base = mergeBaseTree(fetched, revisions)
                planned = DirCache.newInCore()
                val merger = mergeTrees(base, fetched.tree, tree, planned)
                unmerged = merger.unmergedPaths.toSet()
                // JGit writes a result tree only for a clean merge.
                tree = merger.resultTreeId
                    ?: editTree(planned, unmerged) { path, _ -> local.getEntry(path).objectId }

                // A new branch needs a real parent shared by all conflicting notebooks.
                if (unmerged.isNotEmpty() && returnTarget == null) {
                    forkPoint = if (beforeFetch?.tree == base) beforeFetch else
                        unmerged.map { revisions.getValue(it) }.distinct().reduce(::commonAncestor)
                }
            }

            val deferred = mutableSetOf<String>()
            if (fetched != null && (forkPoint != null || returnTarget != null)) {
                val target = returnTarget ?: fetched
                val base = commonAncestor(forkPoint ?: fetched, target)
                val preview = DirCache.newInCore()
                val visible = mergeTrees(base.tree, target.tree, tree, preview).unmergedPaths.toSet()
                // A revert to the branch ancestor can disappear in a real merge.
                // Keep new conflicts pending while resolving an existing branch.
                edits.keys.filterTo(deferred) { path ->
                    when {
                        path in unmerged -> returnTarget != null || path !in visible
                        path in visible -> false
                        else -> preview.getEntry(path)?.objectId != planned.getEntry(path)?.objectId
                    }
                }
                if (deferred.size == edits.size) return Result(deferred = deferred)
                if (deferred.isNotEmpty()) {
                    val original = repo.newObjectReader().use { DirCache.read(it, fetched.tree) }
                    tree = editTree(planned, deferred) { path, _ -> original.getEntry(path)?.objectId }
                }
            }

            val conflicts = unmerged - deferred
            val branchBase = forkPoint?.takeIf { conflicts.isNotEmpty() }
            val parent = branchBase ?: fetched
            val parentTree = parent?.tree
            if (tree == parentTree) return Result(deferred = deferred)
            if (branchBase != null) {
                git.checkout().setCreateBranch(true).setStartPoint(branchBase)
                    .setName("merge-orgzly-${branchBase.name.take(7)}-${System.currentTimeMillis()}").call()
            }
            val updated = checkout(parentTree, tree)
            try {
                val paths = if (deferred.isEmpty()) edits.keys else edits.keys - deferred
                val commit = git.commit().setMessage("Orgzly update: " + paths.joinToString()).call()
                return Result(conflicts, updated, commit, deferred)
            } catch (e: Exception) {
                // Undo only the transition we just made, without resetting unrelated files.
                if (repo.resolve(Constants.HEAD) == parent?.id) {
                    checkout(tree, parentTree ?: emptyTree())
                }
                throw e
            }
        } catch (e: GitAPIException) {
            throw IOException(e)
        }
    }

    private fun mergeTrees(base: ObjectId, ours: ObjectId, theirs: ObjectId, index: DirCache): ResolveMerger {
        val merger = MergeStrategy.RESOLVE.newMerger(repo, true) as ResolveMerger
        merger.setDirCache(index)
        merger.setBase(base)
        if (!merger.merge(ours, theirs) && (merger.failed() || merger.unmergedPaths.isEmpty())) {
            throw IOException("Failed to merge notebooks")
        }
        return merger
    }

    private fun commonAncestor(a: RevCommit, b: RevCommit): RevCommit =
        RevWalk(repo).use { walk ->
            walk.revFilter = RevFilter.MERGE_BASE
            walk.markStart(walk.parseCommit(a))
            walk.markStart(walk.parseCommit(b))
            walk.next() ?: throw IOException("Unrelated Git histories for conflicting notebooks")
        }

    private fun checkout(from: ObjectId?, to: ObjectId): Set<String> {
        val checkout = DirCacheCheckout(repo, from, repo.lockDirCache(), to)
        checkout.setFailOnConflict(true)
        if (!checkout.checkout()) throw IOException("Failed to check out notebook changes")
        return checkout.updated.keys
    }

    private fun emptyTree(): ObjectId = repo.newObjectInserter().use {
        val tree = DirCache.newInCore().writeTree(it)
        it.flush()
        tree
    }

    // A partial import can leave the database with a combination of versions that
    // never existed in one commit. Only paths changed on both sides need a base
    // different from the fetched tree.
    private fun mergeBaseTree(head: RevCommit, revisions: Map<String, RevCommit>): ObjectId {
        repo.newObjectReader().use { reader ->
            val cache = DirCache.read(reader, head.tree)
            for ((path, revision) in revisions) {
                val entry = cache.getEntry(path) ?: throw IOException("Missing remote notebook: $path")
                val previous = TreeWalk.forPath(reader, path, revision.tree)
                    ?: throw IOException("Missing notebook in Git revision ${revision.name}: $path")
                previous.use { entry.setObjectId(it.getObjectId(0)) }
            }
            return repo.newObjectInserter().use { inserter ->
                val tree = cache.writeTree(inserter)
                inserter.flush()
                tree
            }
        }
    }

    private fun editTree(
        cache: DirCache, paths: Set<String>, blobAt: (String, ObjectInserter) -> ObjectId?
    ): ObjectId {
        val editor = cache.editor()
        repo.newObjectInserter().use { inserter ->
            for (path in paths) {
                val blob = blobAt(path, inserter)
                if (blob == null) {
                    editor.add(DirCacheEditor.DeletePath(path))
                    continue
                }
                editor.add(object : DirCacheEditor.PathEdit(path) {
                    override fun apply(entry: DirCacheEntry) {
                        if (entry.rawMode == 0) entry.fileMode = FileMode.REGULAR_FILE
                        if (entry.fileMode.objectType != Constants.OBJ_BLOB || entry.fileMode == FileMode.SYMLINK) {
                            throw IOException("Not a regular file: $path")
                        }
                        entry.stage = DirCacheEntry.STAGE_0
                        entry.setObjectId(blob)
                    }
                }.setReplace(false))
            }
            editor.finish()
            val tree = cache.writeTree(inserter)
            inserter.flush()
            return tree
        }
    }
}
