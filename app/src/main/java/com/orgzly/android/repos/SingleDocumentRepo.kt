package com.orgzly.android.repos

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.orgzly.R
import com.orgzly.android.BookName
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

/**
 * Repository holding exactly one notebook: a single document picked with the system file
 * picker (ACTION_OPEN_DOCUMENT) and kept with a persistable read/write permission.
 *
 * Meant for storage providers that let other apps open and save single files but not pick
 * folders, so they cannot back a [DocumentRepo].
 *
 * The repository URL is the document URI. The notebook's URI is that URI followed by the
 * document's display name, so [BookName.getRepoRelativePath] yields the file name.
 *
 * The revision is a hash of the content rather than the modification time, so change
 * detection does not depend on the provider reporting that time.
 */
class SingleDocumentRepo(repoWithProps: RepoWithProps, private val context: Context) : SyncRepo {

    private val repoId: Long = repoWithProps.repo.id

    private val repoUri: Uri = Uri.parse(repoWithProps.repo.url)

    override fun isConnectionRequired(): Boolean = false

    override fun isAutoSyncSupported(): Boolean = true

    override fun getUri(): Uri = repoUri

    override fun getBooks(): List<VersionedRook> {
        val fileName = fileName(context, repoUri)
        val content = readDocument()
        return listOf(versionedRook(fileName, content))
    }

    override fun retrieveBook(repoRelativePath: String, destination: File): VersionedRook {
        val fileName = ensureHolds(repoRelativePath)
        val content = readDocument()
        destination.writeBytes(content)
        return versionedRook(fileName, content)
    }

    /** The repository has no files besides the notebook, such as an .orgzlyignore. */
    override fun openRepoFileInputStream(repoRelativePath: String): InputStream {
        throw FileNotFoundException("$repoRelativePath does not exist in $repoUri")
    }

    /**
     * Overwrites the document in place, then reads it back and fails unless the provider
     * returns exactly what was written.
     */
    override fun storeBook(file: File, repoRelativePath: String): VersionedRook {
        if (!file.exists()) {
            throw FileNotFoundException("File $file does not exist")
        }
        val fileName = ensureHolds(repoRelativePath)
        val content = file.readBytes()

        checkPermissions()

        openForOverwriting(fileName).use { it.write(content) }

        val written = readDocument()
        if (!written.contentEquals(content)) {
            throw IOException(context.getString(R.string.single_document_read_back_differs, fileName))
        }

        // The provider may not have updated the modification time yet
        return versionedRook(fileName, written, System.currentTimeMillis())
    }

    override fun renameBook(oldFullUri: Uri, newName: String): VersionedRook {
        throw IOException(context.getString(R.string.single_document_cannot_rename))
    }

    override fun delete(uri: Uri) {
        throw IOException(context.getString(R.string.single_document_cannot_delete))
    }

    override fun toString(): String = repoUri.toString()

    /**
     * Opens the document truncated. Plain "w" is never used, because some providers do not
     * truncate with it and would leave the end of the previous, longer content behind.
     * Some providers reject "wt" but accept "rwt", which truncates too.
     */
    private fun openForOverwriting(fileName: String): OutputStream {
        var rejection: Exception? = null
        for (mode in arrayOf("wt", "rwt")) {
            try {
                return context.contentResolver.openOutputStream(repoUri, mode)
                    ?: throw IOException("Failed opening $repoUri for writing")
            } catch (e: Exception) {
                // How a provider rejects a mode depends on the provider
                if (e !is FileNotFoundException && e !is IllegalArgumentException && e !is UnsupportedOperationException) {
                    throw e
                }
                rejection = e
            }
        }
        throw IOException(context.getString(R.string.single_document_cannot_overwrite, fileName, rejection?.message), rejection)
    }

    /**
     * @return the file name, which is [repoRelativePath]
     * @throws IOException if [repoRelativePath] is not the file this repository holds
     */
    fun ensureHolds(repoRelativePath: String): String {
        val fileName = fileName(context, repoUri)
        if (repoRelativePath != fileName) {
            throw IOException(context.getString(R.string.single_document_holds_only, fileName, repoRelativePath))
        }
        return fileName
    }

    private fun readDocument(): ByteArray {
        checkPermissions()
        val input = context.contentResolver.openInputStream(repoUri)
            ?: throw IOException("Failed opening $repoUri for reading")
        return input.use { it.readBytes() }
    }

    private fun checkPermissions() {
        val granted = context.contentResolver.persistedUriPermissions.any {
            it.uri == repoUri && it.isReadPermission && it.isWritePermission
        }
        if (!granted) {
            throw IOException(context.getString(R.string.single_document_access_lost))
        }
    }

    /** @param mtime defaults to the modification time the provider reports, or now if it reports none */
    private fun versionedRook(
        fileName: String,
        content: ByteArray,
        mtime: Long = DocumentFile.fromSingleUri(context, repoUri)?.lastModified()?.takeIf { it > 0 }
            ?: System.currentTimeMillis()
    ): VersionedRook {
        return VersionedRook(repoId, RepoType.SINGLE_DOCUMENT, repoUri, bookUri(repoUri, fileName), revision(content), mtime)
    }

    companion object {
        /** Flags of the persistable permission the repository needs on its document. */
        const val PERMISSION_FLAGS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

        /**
         * The document's display name, which names the notebook.
         * @throws IOException if the document has no name or is not a supported notebook file
         */
        @JvmStatic
        fun fileName(context: Context, documentUri: Uri): String {
            val name = DocumentFile.fromSingleUri(context, documentUri)?.name
                ?: throw IOException(context.getString(R.string.single_document_unreadable_name))
            if (!BookName.isSupportedFormatFileName(name)) {
                throw IOException(context.getString(R.string.single_document_not_org_file, name))
            }
            return name
        }

        @JvmStatic
        fun bookUri(repoUri: Uri, fileName: String): Uri =
            Uri.parse(repoUri.toString() + "/" + Uri.encode(fileName))

        @JvmStatic
        fun revision(content: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(content).joinToString("") { "%02x".format(it) }
    }
}
