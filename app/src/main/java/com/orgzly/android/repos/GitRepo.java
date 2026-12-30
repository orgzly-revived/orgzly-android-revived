package com.orgzly.android.repos;

import android.content.Context;
import android.net.Uri;

import com.orgzly.R;
import com.orgzly.android.App;
import com.orgzly.android.BookFormat;
import com.orgzly.android.BookName;
import com.orgzly.android.db.entity.Repo;
import com.orgzly.android.git.GitBookCommit;
import com.orgzly.android.git.GitFileSynchronizer;
import com.orgzly.android.git.GitPreferences;
import com.orgzly.android.git.GitPreferencesFromRepoPrefs;
import com.orgzly.android.git.GitTransportSetter;
import com.orgzly.android.prefs.AppPreferences;
import com.orgzly.android.prefs.RepoPreferences;

import org.eclipse.jgit.api.CloneCommand;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.api.errors.JGitInternalException;
import org.eclipse.jgit.ignore.IgnoreNode;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ProgressMonitor;
import org.eclipse.jgit.lib.StoredConfig;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.eclipse.jgit.treewalk.filter.TreeFilter;
import org.eclipse.jgit.util.FileUtils;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

public class GitRepo implements SyncRepo, AutoCloseable {
    private final long repoId;

    /**
     * Used as cause when we try to clone into a non-empty directory
     */
    public static class DirectoryNotEmpty extends Exception {
        public File dir;

        DirectoryNotEmpty(File dir) {
            this.dir = dir;
        }
    }

    public static GitRepo getInstance(RepoWithProps props, Context context) throws IOException {
        // TODO: This doesn't seem to be implemented in the same way as WebdavRepo.kt, do
        //  we want to store configuration data the same way they do?
        Repo repo = props.getRepo();
        Uri repoUri = Uri.parse(repo.getUrl());
        RepoPreferences repoPreferences = new RepoPreferences(context, repo.getId(), repoUri);
        GitPreferencesFromRepoPrefs prefs = new GitPreferencesFromRepoPrefs(repoPreferences);

        // TODO: Build from info

        return build(props.getRepo().getId(), prefs, false);
    }

    private static GitRepo build(long id, GitPreferences prefs, boolean clone) throws IOException {
        Git git = ensureRepositoryExists(prefs, clone, null);

        StoredConfig config = git.getRepository().getConfig();
        config.setString("remote", prefs.remoteName(), "url", prefs.remoteUri().toString());
        config.setString("user", null, "name", prefs.getAuthor());
        config.setString("user", null, "email", prefs.getEmail());
        config.setString("gc", null, "auto", "256");
        config.save();

        return new GitRepo(id, git, prefs);
    }

    static boolean isRepo(FileRepositoryBuilder frb, File f) {
        frb.addCeilingDirectory(f).findGitDir(f);
        return frb.getGitDir() != null && frb.getGitDir().exists();
    }

    public static Git ensureRepositoryExists(
            GitPreferences prefs, boolean clone, ProgressMonitor pm) throws IOException {
        File dir = new File(prefs.repositoryFilepath());
        return clone ? cloneRepo(prefs.remoteUri(), dir, prefs.createTransportSetter(), pm)
                     : verifyExistingRepo(dir);
    }

    public static Git ensureRepositoryExists(
            Uri repoUri, File directoryFile, GitTransportSetter transportSetter,
            boolean clone, ProgressMonitor pm)
            throws IOException {
        if (clone) {
            return cloneRepo(repoUri, directoryFile, transportSetter, pm);
        } else {
            return verifyExistingRepo(directoryFile);
        }
    }

    /**
     * Check that the given path contains a valid git repository
     * @param directoryFile the path to check
     * @return A Git repo instance
     * @throws IOException Thrown when either the directory doesnt exist or is not a git repository
     */
    private static Git verifyExistingRepo(File directoryFile) throws IOException {
        if (!directoryFile.exists()) {
            throw new IOException(String.format("The directory %s does not exist", directoryFile.toString()), new FileNotFoundException());
        }

        FileRepositoryBuilder frb = new FileRepositoryBuilder();
        if (!isRepo(frb, directoryFile)) {
            throw new IOException(
                    String.format("Directory %s is not a git repository.",
                            directoryFile.getAbsolutePath()));
        }
        return Git.open(directoryFile);
    }

    /**
     * Attempts to clone a git repository
     * @param repoUri Remote location of git repository
     * @param directoryFile Location to clone to
     * @param transportSetter Transport information
     * @param pm Progress reporting helper
     * @return A Git repo instance
     * @throws IOException Thrown when directoryFile doesn't exist or isn't empty. Also thrown
     * when the clone fails
     */
    private static Git cloneRepo(Uri repoUri, File directoryFile, GitTransportSetter transportSetter,
                      ProgressMonitor pm) throws IOException {
        if (!directoryFile.exists()) {
            throw new IOException(String.format("The directory %s does not exist", directoryFile.toString()), new FileNotFoundException());
        }

        // Using list() can be resource intensive if there's many files, but since we just call it
        // at the time of cloning once we should be fine for now
        if (directoryFile.list().length != 0) {
            throw new IOException(String.format("The directory must be empty"), new DirectoryNotEmpty(directoryFile));
        }

        try {
            CloneCommand cloneCommand = Git.cloneRepository().
                    setURI(repoUri.toString()).
                    setProgressMonitor(pm).
                    setDirectory(directoryFile);
            transportSetter.setTransport(cloneCommand);
            return cloneCommand.call();
        } catch (GitAPIException | JGitInternalException e) {
            try {
                FileUtils.delete(directoryFile, FileUtils.RECURSIVE);
                // This is done to show sensible error messages when trying to create a new git sync
                directoryFile.mkdirs();
            } catch (IOException ex) {
                ex.printStackTrace();
            }
            throw new IOException(e);
        }
    }

    private final Git git;
    private final GitFileSynchronizer synchronizer;
    private final GitPreferences preferences;
    private RevCommit beforeFetch;
    private RevCommit fetched;

    public GitRepo(long id, Git g, GitPreferences prefs) {
        repoId = id;
        git = g;
        preferences = prefs;
        synchronizer = new GitFileSynchronizer(git, prefs);
    }

    public boolean isConnectionRequired() {
        return true;
    }

    @Override
    public boolean isAutoSyncSupported() {
        return true;
    }

    public VersionedRook storeBook(File file, String repoRelativePath) throws IOException {
        File destination = synchronizer.workTreeFile(repoRelativePath);

        if (destination.exists()) {
            synchronizer.updateAndCommitExistingFile(file, repoRelativePath);
        } else {
            synchronizer.addAndCommitNewFile(file, repoRelativePath);
        }
        synchronizer.tryPush();
        return currentVersionedRook(Uri.EMPTY.buildUpon().appendPath(repoRelativePath).build());
    }

    @Override
    public VersionedRook retrieveBook(String repoRelativePath, File destination) throws IOException {

        Uri sourceUri = Uri.parse("/" + repoRelativePath);

        // Ensure our repo copy is up-to-date. This is necessary when force-loading a book.
        synchronizer.mergeWithRemote();

        synchronizer.retrieveLatestVersionOfFile(sourceUri.getPath(), destination);

        return currentVersionedRook(sourceUri);
    }

    @Override
    public InputStream openRepoFileInputStream(String repoRelativePath) throws IOException {
        Uri sourceUri = Uri.parse(repoRelativePath);
        return synchronizer.openRepoFileInputStream(sourceUri.getPath());
    }

    private VersionedRook currentVersionedRook(Uri uri) throws IOException {
        uri = Uri.parse(Uri.decode(uri.toString()));
        try {
            return versionAt(uri, synchronizer.getLastCommitOfFile(uri));
        } catch (GitAPIException e) {
            throw new IOException(e);
        }
    }

    private VersionedRook versionAt(Uri uri, RevCommit commit) {
        long mtime = (long) commit.getCommitTime() * 1000;
        return new VersionedRook(repoId, RepoType.GIT, getUri(), uri, commit.name(), mtime);
    }

    public void beginSync() {
        synchronizer.beginSync();
    }

    @Override
    public void close() {
        synchronizer.endSync();
        git.close();
    }

    public List<VersionedRook> fetchBooks(Map<String, VersionedRook> cached) throws IOException {
        beforeFetch = synchronizer.setBranchAndGetLatest();
        fetched = synchronizer.currentHead();
        return listBooks(fetched, cached);
    }

    public List<VersionedRook> getBooks() throws IOException {
        return listBooks(synchronizer.currentHead(), Collections.emptyMap());
    }

    private List<VersionedRook> listBooks(RevCommit head, Map<String, VersionedRook> cached) throws IOException {
        List<VersionedRook> result = new ArrayList<>();
        if (head == null) return result;

        try (TreeWalk walk = new TreeWalk(git.getRepository());
             RevWalk history = new RevWalk(git.getRepository())) {
            walk.setRecursive(true);
            walk.addTree(head.getTree());
            walk.setFilter(bookFilter());
            while (walk.next()) {
                String path = walk.getPathString();
                VersionedRook previous = cached.get(path);
                // Compare Git blobs against what actually made it into the DB. HEAD alone
                // cannot tell us whether the last import was interrupted or failed.
                if (previous != null && ObjectId.isId(previous.getRevision()) &&
                        history.getObjectReader().has(ObjectId.fromString(previous.getRevision()))) {
                    RevCommit synced = history.parseCommit(ObjectId.fromString(previous.getRevision()));
                    try (TreeWalk old = TreeWalk.forPath(history.getObjectReader(), path, synced.getTree())) {
                        if (old != null && old.getObjectId(0).equals(walk.getObjectId(0))) {
                            result.add(previous);
                            continue;
                        }
                    }
                }
                result.add(currentVersionedRook(Uri.withAppendedPath(Uri.EMPTY, path)));
            }
        }
        return result;
    }

    private TreeFilter bookFilter() {
        final RepoIgnoreNode ignores = new RepoIgnoreNode(this);
        boolean supportsSubFolders = AppPreferences.subfolderSupport(App.getAppContext());
        return new TreeFilter() {
            @Override
            public boolean include(TreeWalk walk) {
                final FileMode mode = walk.getFileMode();
                final boolean isDirectory = mode == FileMode.TREE;
                final String repoRelativePath = walk.getPathString();
                if (ignores.isIgnored(repoRelativePath, isDirectory) == IgnoreNode.MatchResult.IGNORED)
                    return false;
                if (isDirectory)
                    return supportsSubFolders;
                return (mode == FileMode.REGULAR_FILE || mode == FileMode.EXECUTABLE_FILE)
                        && BookName.isSupportedFormatFileName(repoRelativePath);
            }

            @Override
            public boolean shouldBeRecursive() {
                return true;
            }

            @Override
            public TreeFilter clone() {
                return this;
            }
        };
    }

    public Uri getUri() {
        return preferences.remoteUri();
    }

    public void delete(Uri uri) throws IOException {
        if (synchronizer.deleteFileFromRepo(uri)) synchronizer.tryPush();
    }

    public VersionedRook renameBook(Uri oldFullUri, String newName) throws IOException {
        Context context = App.getAppContext();
        if (newName.contains("/") && !AppPreferences.subfolderSupport(context)) {
            throw new IOException(context.getString(R.string.subfolder_support_disabled));
        }
        String oldPath = oldFullUri.toString().replaceFirst("^/", "");
        String newPath = BookName.repoRelativePath(newName, BookFormat.ORG);
        if (synchronizer.renameFileInRepo(oldPath, newPath)) {
            synchronizer.tryPush();
            return currentVersionedRook(Uri.EMPTY.buildUpon().appendPath(newPath).build());
        } else {
            return null;
        }
    }

    public GitBookCommit.Result commitBooks(Map<String, GitBookCommit.Edit> edits) throws IOException {
        RevCommit target = null;
        if (!edits.isEmpty() && !getCurrentBranch().equals(preferences.branchName())) {
            target = synchronizer.getCommit(preferences.remoteName() + "/" + preferences.branchName());
        }
        return new GitBookCommit(git).commit(beforeFetch, fetched, edits, target);
    }

    public File bookFile(String path) {
        return synchronizer.workTreeFile(path);
    }

    public VersionedRook bookVersion(String path, GitBookCommit.Result result) throws IOException {
        // Use the checkout diff to avoid a history walk per exported notebook. An export
        // identical to the existing blob keeps its own last-change revision.
        if (result.getUpdated().contains(path)) {
            return versionAt(Uri.parse("/" + path), result.getCommit());
        }
        return currentVersionedRook(Uri.EMPTY.buildUpon().appendPath(path).build());
    }

    public void pushIfNeeded() throws IOException {
        try {
            synchronizer.pushIfHeadDiffersFromRemote();
        } finally {
            synchronizer.endSync();
        }
    }

    public String getCurrentBranch() throws IOException {
        return git.getRepository().getBranch();
    }
}
