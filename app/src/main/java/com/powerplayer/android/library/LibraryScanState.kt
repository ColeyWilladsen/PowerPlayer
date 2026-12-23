package com.powerplayer.android.library

sealed interface LibraryScanState {
    data object Idle : LibraryScanState

    data class Scanning(val progress: LibraryScanProgress) : LibraryScanState

    data class Complete(
        val folderCount: Int,
        val audioFileCount: Int,
        val issues: List<String>,
    ) : LibraryScanState

    data class Failed(val message: String) : LibraryScanState
}
