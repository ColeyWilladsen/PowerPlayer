package com.powerplayer.android

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.util.TypedValue
import androidx.documentfile.provider.DocumentFile
import com.powerplayer.android.library.LibraryScanState
import com.powerplayer.android.library.LibrarySummary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

class MainActivity : Activity() {
    private val activityScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val musicLibrary by lazy {
        (application as PowerPlayerApplication).musicLibraryRepository
    }

    private lateinit var folderStatus: TextView
    private lateinit var scanStatus: TextView
    private lateinit var selectFolderButton: Button
    private lateinit var rescanButton: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(28), dp(28), dp(28), dp(28))
        }
        val title = TextView(this).apply {
            text = getString(R.string.welcome_title)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        val description = TextView(this).apply {
            text = getString(R.string.library_settings_description)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setPadding(0, dp(12), 0, dp(20))
        }
        folderStatus = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        }
        scanStatus = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(0, dp(8), 0, dp(8))
        }
        selectFolderButton = Button(this).apply {
            text = getString(R.string.select_music_folder)
            setOnClickListener { openMusicFolderPicker() }
        }
        rescanButton = Button(this).apply {
            text = getString(R.string.rescan_music_library)
            setOnClickListener { musicLibrary.startScan() }
        }

        content.addView(title, matchWidth())
        content.addView(description, matchWidth())
        content.addView(folderStatus, matchWidth())
        content.addView(selectFolderButton, matchWidth())
        content.addView(rescanButton, matchWidth())
        content.addView(scanStatus, matchWidth())
        setContentView(content)

        activityScope.launch {
            musicLibrary.scanState.collect(::renderScanState)
        }
        refreshLibrarySummary()
    }

    override fun onResume() {
        super.onResume()
        refreshLibrarySummary()
    }

    override fun onDestroy() {
        activityScope.cancel()
        super.onDestroy()
    }

    @Deprecated("Use the system folder picker result delivered by onActivityResult.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_MUSIC_FOLDER || resultCode != RESULT_OK) return

        val uri = data?.data
        if (uri == null) {
            showFolderError(getString(R.string.folder_selection_failed))
            return
        }
        persistSelectedFolder(uri, data.flags)
    }

    private fun openMusicFolderPicker() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION,
            )
            musicLibrary.selectedMusicFolderUri?.let { currentUri ->
                putExtra(DocumentsContract.EXTRA_INITIAL_URI, Uri.parse(currentUri))
            }
        }
        try {
            startActivityForResult(intent, REQUEST_MUSIC_FOLDER)
        } catch (exception: ActivityNotFoundException) {
            showFolderError(getString(R.string.folder_picker_unavailable))
        }
    }

    private fun persistSelectedFolder(uri: Uri, resultFlags: Int) {
        val readGranted = resultFlags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0
        val persistableGranted = resultFlags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION != 0
        if (!readGranted || !persistableGranted) {
            showFolderError(getString(R.string.folder_permission_not_persistable))
            return
        }

        try {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
            val selectedFolder = DocumentFile.fromTreeUri(this, uri)
            if (selectedFolder?.isDirectory != true || !selectedFolder.canRead()) {
                releaseReadPermission(uri)
                showFolderError(getString(R.string.folder_unavailable))
                return
            }

            musicLibrary.selectMusicFolder(uri)
            scanStatus.setText(R.string.library_scan_started)
            refreshLibrarySummary()
        } catch (exception: SecurityException) {
            showFolderError(getString(R.string.folder_access_revoked))
        } catch (exception: IllegalStateException) {
            showFolderError(exception.message ?: getString(R.string.folder_selection_failed))
        } catch (exception: IllegalArgumentException) {
            showFolderError(getString(R.string.folder_selection_failed))
        }
    }

    private fun releaseReadPermission(uri: Uri) {
        val isPersisted = contentResolver.persistedUriPermissions.any { permission ->
            permission.uri == uri && permission.isReadPermission
        }
        if (isPersisted) {
            contentResolver.releasePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
    }

    private fun refreshLibrarySummary() {
        activityScope.launch {
            val summary = musicLibrary.getLibrarySummary()
            val selectedUri = musicLibrary.selectedMusicFolderUri
            val hasPersistedAccess = selectedUri?.let {
                musicLibrary.isFolderAccessPersisted(Uri.parse(it))
            } ?: false
            renderLibrarySummary(summary, hasPersistedAccess)

            if (
                selectedUri != null &&
                hasPersistedAccess &&
                summary.rootFolder == null
            ) {
                musicLibrary.startScan()
            }
        }
    }

    private fun renderLibrarySummary(summary: LibrarySummary, hasPersistedAccess: Boolean) {
        when {
            musicLibrary.selectedMusicFolderUri == null -> {
                folderStatus.setText(R.string.music_folder_not_selected)
                rescanButton.isEnabled = false
            }
            !hasPersistedAccess -> {
                folderStatus.setText(R.string.folder_access_revoked)
                rescanButton.isEnabled = false
            }
            summary.rootFolder == null -> {
                folderStatus.setText(R.string.music_folder_index_not_ready)
                rescanButton.isEnabled = true
            }
            else -> {
                folderStatus.text = getString(
                    R.string.music_library_summary,
                    summary.rootFolder.folderName,
                    resources.getQuantityString(
                        R.plurals.audio_file_count,
                        summary.audioFileCount,
                        summary.audioFileCount,
                    ),
                    resources.getQuantityString(
                        R.plurals.folder_count,
                        summary.folderCount,
                        summary.folderCount,
                    ),
                )
                rescanButton.isEnabled = true
            }
        }
    }

    private fun renderScanState(state: LibraryScanState) {
        when (state) {
            LibraryScanState.Idle -> {
                selectFolderButton.isEnabled = true
                rescanButton.isEnabled = musicLibrary.selectedMusicFolderUri != null
            }
            is LibraryScanState.Scanning -> {
                scanStatus.text = getString(
                    R.string.library_scan_progress,
                    resources.getQuantityString(
                        R.plurals.folder_count,
                        state.progress.foldersVisited,
                        state.progress.foldersVisited,
                    ),
                    resources.getQuantityString(
                        R.plurals.audio_file_count,
                        state.progress.audioFilesFound,
                        state.progress.audioFilesFound,
                    ),
                    state.progress.currentPath.ifBlank { getString(R.string.music_folder_name) },
                )
                selectFolderButton.isEnabled = false
                rescanButton.isEnabled = false
            }
            is LibraryScanState.Complete -> {
                scanStatus.text = if (state.issues.isEmpty()) {
                    getString(
                        R.string.library_scan_complete,
                        resources.getQuantityString(
                            R.plurals.audio_file_count,
                            state.audioFileCount,
                            state.audioFileCount,
                        ),
                        resources.getQuantityString(
                            R.plurals.folder_count,
                            state.folderCount,
                            state.folderCount,
                        ),
                    )
                } else {
                    getString(
                        R.string.library_scan_complete_with_issues,
                        resources.getQuantityString(
                            R.plurals.audio_file_count,
                            state.audioFileCount,
                            state.audioFileCount,
                        ),
                        resources.getQuantityString(
                            R.plurals.folder_count,
                            state.folderCount,
                            state.folderCount,
                        ),
                        resources.getQuantityString(
                            R.plurals.file_issue_count,
                            state.issues.size,
                            state.issues.size,
                        ),
                        state.issues.first(),
                    )
                }
                selectFolderButton.isEnabled = true
                rescanButton.isEnabled = true
                refreshLibrarySummary()
            }
            is LibraryScanState.Failed -> {
                scanStatus.text = getString(R.string.library_scan_failed, state.message)
                selectFolderButton.isEnabled = true
                rescanButton.isEnabled = true
                refreshLibrarySummary()
            }
        }
    }

    private fun showFolderError(message: String) {
        scanStatus.text = message
        selectFolderButton.isEnabled = true
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private fun matchWidth(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )

    private companion object {
        const val REQUEST_MUSIC_FOLDER = 200
    }
}
