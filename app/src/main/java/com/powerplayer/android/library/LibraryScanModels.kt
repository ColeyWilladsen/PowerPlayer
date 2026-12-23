package com.powerplayer.android.library

import android.net.Uri

data class LibrarySnapshot(
    val rootUri: String,
    val folders: List<FolderEntity>,
    val audioFiles: List<AudioFileEntity>,
    val issues: List<String>,
)

data class LibraryScanProgress(
    val foldersVisited: Int,
    val audioFilesFound: Int,
    val currentPath: String,
)

data class ExtractedAudioMetadata(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val trackNumber: Int? = null,
    val durationMs: Long = 0L,
    val hasEmbeddedArtwork: Boolean = false,
    val error: String? = null,
)

interface MusicDocument {
    val uri: Uri
    val name: String
    val mimeType: String?
    val isDirectory: Boolean
    val canRead: Boolean
    val size: Long
    val lastModified: Long

    fun listChildren(): List<MusicDocument>
}

fun interface MusicDocumentTree {
    fun root(treeUri: Uri): MusicDocument
}

fun interface AudioMetadataExtractor {
    fun extract(documentUri: Uri): ExtractedAudioMetadata
}

class IncompleteLibraryScanException(message: String, cause: Throwable? = null) :
    IllegalStateException(message, cause)
