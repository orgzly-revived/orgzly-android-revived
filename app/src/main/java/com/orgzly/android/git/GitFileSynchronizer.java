package com.orgzly.android.git;

import static com.orgzly.android.ui.AppSnackbarUtils.showSnackbar;

import android.app.Activity;
import android.net.Uri;

import com.orgzly.BuildConfig;
import com.orgzly.android.App;
import com.orgzly.android.util.LogUtils;
import com.orgzly.android.util.MiscUtils;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.MergeResult;
import org.eclipse.jgit.api.ResetCommand;
import org.eclipse.jgit.api.Status;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.transport.PushResult;
import org.eclipse.jgit.transport.RemoteRefUpdate;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;

public class GitFileSynchronizer {
    private final static String TAG = GitFileSynchronizer.class.getName();

    private final Git git;
    private final GitPreferences preferences;
    private GitTransportSetter syncTransport;

    public GitFileSynchronizer(Git g, GitPreferences prefs) {
        git = g;
        preferences = prefs;
    }

    private GitTransportSetter transportSetter() {
        return syncTransport != null ? syncTransport : preferences.createTransportSetter();
    }

    public void beginSync() {
        syncTransport = preferences.createTransportSetter();
        syncTransport.beginSync();
    }

    public void endSync() {
        if (syncTransport != null) {
            syncTransport.close();
            syncTransport = null;
        }
    }

    public void retrieveLatestVersionOfFile(
            String repositoryPath, File destination) throws IOException {
        MiscUtils.copyFile(workTreeFile(repositoryPath), destination);
    }

    public InputStream openRepoFileInputStream(String repositoryPath) throws FileNotFoundException {
        return new FileInputStream(workTreeFile(repositoryPath));
    }

    private void fetch() throws IOException {
        try {
            if (BuildConfig.LOG_DEBUG) {
                LogUtils.d(TAG, String.format("Fetching Git repo from %s", preferences.remoteUri()));
            }
            transportSetter()
                    .setTransport(git.fetch()
                            .setRemote(preferences.remoteName())
                            .setRemoveDeletedRefs(true))
                    .call();
        } catch (GitAPIException e) {
            e.printStackTrace();
            throw new IOException(e.getMessage(), e);
        }
    }

    public void checkoutSelected() throws GitAPIException {
        git.checkout().setName(preferences.branchName()).call();
    }

    public boolean mergeWithRemote() throws IOException {
        ensureRepoIsClean();
        try {
            fetch();
            RevCommit mergeTarget = getCommit(
                    String.format("%s/%s", preferences.remoteName(),
                            git.getRepository().getBranch()));
            return doMerge(mergeTarget);
        } catch (GitAPIException e) {
            e.printStackTrace();
        }
        return false;
    }

    private boolean doMerge(RevCommit mergeTarget) throws IOException, GitAPIException {
        MergeResult result = git.merge().include(mergeTarget).call();
        if (result.getMergeStatus().equals(MergeResult.MergeStatus.CONFLICTING)) {
            gitResetMerge();
            return false;
        }
        if (!result.getMergeStatus().isSuccessful()) {
            throw new IOException("Failed to merge: " + result.getMergeStatus());
        }
        return true;
    }

    public void pushIfHeadDiffersFromRemote() throws IOException {
        RevCommit head = currentHead();
        if (head != null && !head.equals(getCommit(
                preferences.remoteName() + "/" + git.getRepository().getBranch()))) {
            push();
        }
    }

    public void tryPush() {
        try {
            push();
        } catch (IOException e) {
            Activity activity = App.getCurrentActivity();
            if (activity != null) {
                showSnackbar(activity, "Failed to push to remote: " + e.getMessage());
            }
        }
    }

    // The sync worker already runs off the UI thread. Wait for the result before closing SSH.
    private void push() throws IOException {
        var command = git.push().setRemote(preferences.remoteName())
                .add(git.getRepository().getFullBranch());
        transportSetter().setTransport(command);
        try {
            for (PushResult result : command.call()) {
                for (RemoteRefUpdate update : result.getRemoteUpdates()) {
                    if (update.getStatus() != RemoteRefUpdate.Status.OK &&
                            update.getStatus() != RemoteRefUpdate.Status.UP_TO_DATE) {
                        throw new IOException("Failed to push " + update.getRemoteName() +
                                ": " + update.getStatus() + " " + result.getMessages());
                    }
                }
            }
        } catch (GitAPIException e) {
            throw new IOException(e.getMessage(), e);
        }
    }

    private void gitResetMerge() throws IOException, GitAPIException {
        git.getRepository().writeMergeCommitMsg(null);
        git.getRepository().writeMergeHeads(null);
        git.reset().setMode(ResetCommand.ResetType.HARD).call();
    }

    /** Return the pre-fetch tip, a possible common base for locally edited notebooks. */
    public RevCommit setBranchAndGetLatest() throws IOException {
        ensureRepoIsClean();
        RevCommit before = currentHead();
        fetch();
        try {
            String branch = git.getRepository().getBranch();
            RevCommit remote = getCommit(preferences.remoteName() + "/" + branch);
            if (remote != null && !remote.equals(before) && !doMerge(remote)) {
                throw new IOException("Failed to merge " + remote.getName());
            }
            if (currentHead() != null && !branch.equals(preferences.branchName()) &&
                    getCommit(preferences.remoteName() + "/" + preferences.branchName()) != null) {
                attemptReturnToMainBranch();
            }
            return before;
        } catch (GitAPIException e) {
            throw new IOException(e.getMessage(), e);
        }
    }

    public boolean attemptReturnToMainBranch() throws IOException {
        ensureRepoIsClean();
        String originalBranch = git.getRepository().getBranch();
        RevCommit mergeTarget = getCommit(
                String.format("%s/%s", preferences.remoteName(), preferences.branchName()));
        boolean backOnMainBranch = false;
        try {
            if (doMerge(mergeTarget)) {
                RevCommit merged = currentHead();
                checkoutSelected();
                if (doMerge(merged)) {
                    backOnMainBranch = true;
                    if (originalBranch.startsWith("merge-orgzly-")) {
                        git.branchDelete().setBranchNames(originalBranch).call();
                    }
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        if (!backOnMainBranch) {
            try {
                git.checkout().setName(originalBranch).call();
            } catch (GitAPIException ge) {
                ge.printStackTrace();
                throw new IOException("Error during checkout after failed merge attempt.");
            }
        }
        return backOnMainBranch;
    }

    public void updateAndCommitExistingFile(File sourceFile, String repositoryPath) throws IOException {
        ensureRepoIsClean();
        File destinationFile = workTreeFile(repositoryPath);
        if (!destinationFile.exists()) {
            throw new FileNotFoundException("File " + destinationFile + " does not exist");
        }
        updateAndCommitFile(sourceFile, repositoryPath);
    }

    /**
     * Add a new file to the repository, while ensuring that it didn't already exist.
     * @param sourceFile This will become the contents of the added file
     * @param repositoryPath Path inside the repo where the file should be added
     * @throws IOException If the file already exists
     */
    public void addAndCommitNewFile(File sourceFile, String repositoryPath) throws IOException {
        ensureRepoIsClean();
        File destinationFile = workTreeFile(repositoryPath);
        if (destinationFile.exists()) {
            throw new IOException("Can't add new file " + repositoryPath + " that already exists.");
        }
        ensureDirectoryHierarchy(repositoryPath);
        updateAndCommitFile(sourceFile, repositoryPath);
    }

    private void ensureDirectoryHierarchy(String repositoryPath) throws IOException {
        if (repositoryPath.contains("/")) {
            File targetDir = workTreeFile(repositoryPath).getParentFile();
            if (!(targetDir.exists() || targetDir.mkdirs())) {
                throw new IOException("The directory " + targetDir.getAbsolutePath() + " could " +
                        "not be created");
            }
        }
    }

    private void updateAndCommitFile(
            File sourceFile, String repoRelativePath) throws IOException {
        File destinationFile = workTreeFile(repoRelativePath);
        MiscUtils.copyFile(sourceFile, destinationFile);
        try {
            git.add().addFilepattern(repoRelativePath).call();
            if (!gitRepoIsClean())
                commit(String.format("Orgzly update: %s", repoRelativePath));
        } catch (GitAPIException e) {
            throw new IOException("Failed to commit changes.");
        }
    }

    private void commit(String message) throws GitAPIException {
        git.commit().setMessage(message).call();
    }

    public RevCommit currentHead() throws IOException {
        return getCommit(Constants.HEAD);
    }

    public RevCommit getCommit(String identifier) throws IOException {
        Ref target = git.getRepository().findRef(identifier);
        if (target == null || target.getObjectId() == null) {
            return null;
        }
        try (RevWalk walk = new RevWalk(git.getRepository())) {
            return walk.parseCommit(target.getObjectId());
        }
    }

    public RevCommit getLastCommitOfFile(Uri uri) throws GitAPIException {
        String repoRelativePath = uri.toString().replaceFirst("^/", "");
        return git.log().setMaxCount(1).addPath(repoRelativePath).call().iterator().next();
    }

    public String workTreePath() {
        return git.getRepository().getWorkTree().getAbsolutePath();
    }

    private boolean gitRepoIsClean() {
        try {
            Status status = git.status().call();
            return !status.hasUncommittedChanges();
        } catch (GitAPIException e) {
            return false;
        }
    }

    private void ensureRepoIsClean() throws IOException {
        if (!gitRepoIsClean())
            throw new IOException("Refusing to update because there are uncommitted changes.");
    }

    public File workTreeFile(String filePath) {
        return new File(workTreePath(), filePath);
    }

    public boolean deleteFileFromRepo(Uri uri) throws IOException {
        if (mergeWithRemote()) {
            String repoRelativePath = uri.toString().replaceFirst("^/", "");
            try {
                git.rm().addFilepattern(repoRelativePath).call();
                if (!gitRepoIsClean())
                    commit(String.format("Orgzly deletion: %s", repoRelativePath));
                return true;
            } catch (GitAPIException e) {
                throw new IOException(String.format("Failed to commit deletion of %s, %s", repoRelativePath, e.getMessage()));
            }
        } else {
            return false;
        }
    }

    public boolean renameFileInRepo(String oldPath, String newPath) throws IOException {
        ensureRepoIsClean();
        if (mergeWithRemote()) {
            File oldFile = workTreeFile(oldPath);
            File newFile = workTreeFile(newPath);
            // Abort if destination file exists
            if (newFile.exists()) {
                throw new IOException("Repository file " + newPath + " already exists.");
            }
            ensureDirectoryHierarchy(newPath);
            // Copy the file contents and add it to the index
            MiscUtils.copyFile(oldFile, newFile);
            try {
                git.add().addFilepattern(newPath).call();
                if (!gitRepoIsClean()) {
                    // Remove the old file from the Git index
                    git.rm().addFilepattern(oldPath).call();
                    commit(String.format("Orgzly: rename %s to %s", oldPath, newPath));
                    return true;
                }
            } catch (GitAPIException e) {
                throw new IOException("Failed to rename file in repo, " + e.getMessage());
            }
        }
        return false;
    }
}
