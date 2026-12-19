package com.orgzly.android.ui.repo.singledocument

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Observer
import androidx.lifecycle.ViewModelProvider
import com.orgzly.R
import com.orgzly.android.App
import com.orgzly.android.repos.RepoType
import com.orgzly.android.repos.SingleDocumentRepo
import com.orgzly.android.ui.CommonActivity
import com.orgzly.android.ui.repo.RepoViewModel
import com.orgzly.android.ui.repo.RepoViewModelFactory
import com.orgzly.android.ui.showSnackbar
import com.orgzly.databinding.ActivityRepoSingleDocumentBinding

/**
 * Creates or edits a [SingleDocumentRepo]: the user picks one file and the activity keeps a
 * persistable read/write permission on it.
 */
class SingleDocumentRepoActivity : CommonActivity() {
    private lateinit var binding: ActivityRepoSingleDocumentBinding

    private lateinit var viewModel: RepoViewModel

    private var documentUri: Uri? = null

    /** The document of the repository being edited. */
    private var savedUri: Uri? = null

    /** Documents picked here, whose permissions are released unless a repository keeps them. */
    private val pickedUris = mutableSetOf<Uri>()

    override fun onCreate(savedInstanceState: Bundle?) {
        App.appComponent.inject(this)

        super.onCreate(savedInstanceState)

        binding = ActivityRepoSingleDocumentBinding.inflate(layoutInflater)

        setContentView(binding.root)

        binding.activityRepoSingleDocumentBrowseButton.setOnClickListener {
            openDocument.launch(arrayOf("*/*"))
        }

        val repoId = intent.getLongExtra(ARG_REPO_ID, 0)

        val factory = RepoViewModelFactory.getInstance(dataRepository, repoId)

        viewModel = ViewModelProvider(this, factory).get(RepoViewModel::class.java)

        if (viewModel.repoId != 0L) { // Editing existing
            savedUri = viewModel.loadRepoProperties()?.let { Uri.parse(it.repo.url) }
        }

        savedInstanceState?.getStringArrayList(STATE_PICKED_URIS)?.mapTo(pickedUris, Uri::parse)

        val restored = savedInstanceState?.getString(STATE_DOCUMENT_URI)

        if (restored != null) {
            showDocument(Uri.parse(restored))
        } else {
            savedUri?.let { showDocument(it) }
        }

        viewModel.finishEvent.observeSingle(this, Observer {
            finish()
        })

        viewModel.alreadyExistsEvent.observeSingle(this, Observer {
            showSnackbar(R.string.repository_url_already_exists)
        })

        viewModel.errorEvent.observeSingle(this, Observer { error ->
            if (error != null) {
                showSnackbar((error.cause ?: error).localizedMessage)
            }
        })

        binding.topToolbar.setNavigationOnClickListener {
            finish()
        }

        binding.fab.setOnClickListener {
            saveAndFinish()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        documentUri?.let { outState.putString(STATE_DOCUMENT_URI, it.toString()) }
        outState.putStringArrayList(STATE_PICKED_URIS, ArrayList(pickedUris.map(Uri::toString)))
    }

    override fun onDestroy() {
        super.onDestroy()

        if (isFinishing) {
            releaseUnusedPermissions()
        }
    }

    private val openDocument =
        registerForActivityResult(OpenOpenableDocument()) { uri ->
            if (uri != null) {
                pick(uri)
            }
        }

    private fun pick(uri: Uri) {
        try {
            contentResolver.takePersistableUriPermission(uri, SingleDocumentRepo.PERMISSION_FLAGS)
        } catch (e: SecurityException) {
            showSnackbar(getString(R.string.single_document_permission_not_granted))
            return
        }

        releaseUnusedPermissions(keep = uri)
        pickedUris.add(uri)

        if (showDocument(uri)) {
            binding.activityRepoSingleDocumentName.error = null
        }
    }

    /**
     * Releases the permissions of the documents picked here and of the document being
     * replaced, except [keep] and the documents of repositories.
     */
    private fun releaseUnusedPermissions(keep: Uri? = null) {
        val unused = (pickedUris + listOfNotNull(savedUri)).filter { uri ->
            uri != keep && dataRepository.getRepo(uri.toString()) == null
        }

        for (uri in unused) {
            try {
                contentResolver.releasePersistableUriPermission(uri, SingleDocumentRepo.PERMISSION_FLAGS)
            } catch (e: SecurityException) {
                // Not held
            }
        }

        pickedUris.removeAll(unused.toSet())
    }

    /**
     * Shows the document's name, or the reason it cannot be used.
     * @return whether the document can back the repository
     */
    private fun showDocument(uri: Uri): Boolean {
        documentUri = uri
        return try {
            binding.activityRepoSingleDocumentName.text = SingleDocumentRepo.fileName(this, uri)
            true
        } catch (e: Exception) {
            binding.activityRepoSingleDocumentName.text = null
            binding.activityRepoSingleDocumentName.error = e.message
            false
        }
    }

    private fun saveAndFinish() {
        val uri = documentUri

        if (uri == null) {
            showSnackbar(getString(R.string.single_document_no_file_selected))
            return
        }

        if (uri == savedUri) {
            /*
             * Picking the same file again only renews the permission. Saving would replace
             * the repository, and its notebooks would lose their links.
             */
            finish()
            return
        }

        try {
            SingleDocumentRepo.fileName(this, uri)
            viewModel.validate(RepoType.SINGLE_DOCUMENT, uri.toString())
        } catch (e: Exception) {
            showSnackbar(getString(R.string.repository_not_valid_with_reason, e.message))
            return
        }

        viewModel.saveRepo(RepoType.SINGLE_DOCUMENT, uri.toString())
    }

    /** Offers only files that can be opened as a stream, which virtual files cannot. */
    private class OpenOpenableDocument : ActivityResultContracts.OpenDocument() {
        override fun createIntent(context: Context, input: Array<String>): Intent =
            super.createIntent(context, input).addCategory(Intent.CATEGORY_OPENABLE)
    }

    companion object {
        private const val ARG_REPO_ID = "repo_id"

        private const val STATE_DOCUMENT_URI = "document_uri"

        private const val STATE_PICKED_URIS = "picked_uris"

        @JvmStatic
        @JvmOverloads
        fun start(activity: Activity, repoId: Long = 0) {
            val intent = Intent(Intent.ACTION_VIEW)
                .setClass(activity, SingleDocumentRepoActivity::class.java)
                .putExtra(ARG_REPO_ID, repoId)

            activity.startActivity(intent)
        }
    }
}
