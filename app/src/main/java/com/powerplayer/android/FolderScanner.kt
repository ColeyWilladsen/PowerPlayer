package com.powerplayer.android

import android.net.Uri
import com.powerplayer.android.library.AudioFileEntity
import com.powerplayer.android.library.AudioMetadataExtractor
import com.powerplayer.android.library.FolderEntity
import com.powerplayer.android.library.IncompleteLibraryScanException
import com.powerplayer.android.library.LibraryScanProgress
import com.powerplayer.android.library.LibrarySnapshot
import com.powerplayer.android.library.MusicDocument
import com.powerplayer.android.library.MusicDocumentTree
import com.powerplayer.android.library.StableIds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.ArrayDeque
import java.util.Locale

class FolderScanner(
    private val documentTree: MusicDocumentTree,
    private val metadataExtractor: AudioMetadataExtractor,
) {
    suspend fun scan(
        rootTreeUri: Uri,
        existingFiles: Map<String, AudioFileEntity> = emptyMap(),
        onProgress: (LibraryScanProgress) -> Unit = {},
    ): LibrarySnapshot = withContext(Dispatchers.IO) {
        val root = documentTree.root(rootTreeUri)
        if (!root.isDirectory || !root.canRead) {
            throw IncompleteLibraryScanException(
                "The selected Music folder is unavailable or its access permission was revoked.",
            )
        }

        val indexedAt = System.currentTimeMillis()
        val rootDocumentUri = rootTreeUri.toString()
        val rootId = StableIds.fromDocumentUri(rootDocumentUri)
        val folders = LinkedHashMap<String, FolderEntity>()
        val audioFiles = ArrayList<AudioFileEntity>()
        val issues = ArrayList<String>()
        val directTrackCounts = HashMap<String, Int>()
        val recursiveTrackCounts = HashMap<String, Int>()
        val scheduledDirectories = HashSet<String>().apply { add(root.uri.toString()) }
        val pending = ArrayDeque<FolderVisit>()
        pending.addLast(FolderVisit(root, rootId, null, ""))
        var foldersVisited = 0
        var audioFilesFound = 0
        var processedEntries = 0

        while (pending.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            val visit = pending.removeLast()
            if (!visit.document.canRead) {
                throw IncompleteLibraryScanException(
                    "Cannot read folder '${visit.relativePath.ifEmpty { root.name }}'; the scan was not committed.",
                )
            }

            val artwork = ArrayList<String>()
            val children = try {
                visit.document.listChildren()
                    .sortedWith(
                        compareBy<MusicDocument> { it.name.lowercase(Locale.ROOT) }
                            .thenBy { it.uri.toString() },
                    )
            } catch (exception: Exception) {
                currentCoroutineContext().ensureActive()
                throw IncompleteLibraryScanException(
                    "Cannot list folder '${visit.relativePath.ifEmpty { root.name }}'; the scan was not committed.",
                    exception,
                )
            }

            for (child in children) {
                currentCoroutineContext().ensureActive()
                processedEntries++
                val childName = child.name.ifBlank { child.uri.lastPathSegment.orEmpty() }
                val relativePath = if (visit.relativePath.isEmpty()) {
                    childName
                } else {
                    "${visit.relativePath}/$childName"
                }

                if (child.isDirectory) {
                    val childUri = child.uri.toString()
                    if (!scheduledDirectories.add(childUri)) {
                        issues += "$relativePath: repeated directory URI skipped."
                        continue
                    }
                    val childId = StableIds.fromDocumentUri(childUri)
                    pending.addLast(FolderVisit(child, childId, visit.folderId, relativePath))
                    folders[childId] = FolderEntity(
                        folderId = childId,
                        folderName = childName,
                        parentFolderId = visit.folderId,
                        documentUri = childUri,
                        relativePath = relativePath,
                        directTrackCount = 0,
                        recursiveTrackCount = 0,
                        lastIndexed = indexedAt,
                        normalizedName = StableIds.normalizeFolderName(childName),
                        artworkReferences = emptyList(),
                    )
                } else if (isArtworkFile(childName)) {
                    artwork += child.uri.toString()
                } else {
                    val format = audioFormat(childName, child.mimeType) ?: continue
                    val fileUri = child.uri.toString()
                    val fileId = StableIds.fromDocumentUri(fileUri)
                    val size = child.size.coerceAtLeast(0L)
                    val lastModified = child.lastModified.coerceAtLeast(0L)
                    val previous = existingFiles[fileId]
                    val unchanged = child.canRead &&
                        previous?.documentUri == fileUri &&
                        previous.fileSize == size &&
                        lastModified > 0L &&
                        previous.lastModified == lastModified &&
                        previous.scanError == null
                    val metadata = if (unchanged || !child.canRead) {
                        null
                    } else {
                        try {
                            metadataExtractor.extract(child.uri)
                        } catch (exception: Exception) {
                            currentCoroutineContext().ensureActive()
                            null
                        }
                    }
                    val scanError = when {
                        unchanged -> null
                        !child.canRead -> "File is not readable with the selected folder permission."
                        metadata == null -> "Metadata could not be read from this file."
                        else -> metadata.error
                    }
                    if (scanError != null) issues += "$relativePath: $scanError"

                    audioFiles += if (unchanged) {
                        previous.copy(
                            folderId = visit.folderId,
                            filename = childName,
                            fileSize = size,
                            lastModified = lastModified,
                            format = format,
                            mimeType = normalizedMimeType(child.mimeType, format),
                            scanError = null,
                        )
                    } else {
                        AudioFileEntity(
                            fileId = fileId,
                            folderId = visit.folderId,
                            documentUri = fileUri,
                            filename = childName,
                            title = metadata?.title?.takeIf(String::isNotBlank)
                                ?: childName.substringBeforeLast('.', childName).ifBlank { childName },
                            artist = metadata?.artist?.takeUnless(::isUnknownMetadata).orEmpty(),
                            album = metadata?.album?.takeUnless(::isUnknownMetadata).orEmpty(),
                            trackNumber = metadata?.trackNumber,
                            duration = metadata?.durationMs ?: 0L,
                            format = format,
                            mimeType = normalizedMimeType(child.mimeType, format),
                            fileSize = size,
                            lastModified = lastModified,
                            artworkReference = if (metadata?.hasEmbeddedArtwork == true) fileUri else null,
                            scanError = scanError,
                        )
                    }
                    directTrackCounts[visit.folderId] = directTrackCounts.getOrDefault(visit.folderId, 0) + 1
                    recursiveTrackCounts[visit.folderId] = recursiveTrackCounts.getOrDefault(visit.folderId, 0) + 1
                    audioFilesFound++
                }

                if (processedEntries % PROGRESS_INTERVAL == 0) {
                    onProgress(
                        LibraryScanProgress(foldersVisited, audioFilesFound, relativePath),
                    )
                }
            }

            val folderName = if (visit.parentFolderId == null) {
                root.name.ifBlank { "Music" }
            } else {
                visit.relativePath.substringAfterLast('/')
            }
            val entity = FolderEntity(
                folderId = visit.folderId,
                folderName = folderName,
                parentFolderId = visit.parentFolderId,
                documentUri = if (visit.parentFolderId == null) rootDocumentUri else visit.document.uri.toString(),
                relativePath = visit.relativePath,
                directTrackCount = directTrackCounts.getOrDefault(visit.folderId, 0),
                recursiveTrackCount = recursiveTrackCounts.getOrDefault(visit.folderId, 0),
                lastIndexed = indexedAt,
                normalizedName = StableIds.normalizeFolderName(folderName),
                artworkReferences = artwork.distinct().sorted(),
            )
            folders[visit.folderId] = entity
            foldersVisited++
            onProgress(LibraryScanProgress(foldersVisited, audioFilesFound, visit.relativePath))
        }

        currentCoroutineContext().ensureActive()
        folders.values
            .asSequence()
            .filter { it.parentFolderId != null }
            .sortedByDescending { it.relativePath.length }
            .forEach { folder ->
                folder.parentFolderId?.let { parentId ->
                    recursiveTrackCounts[parentId] =
                        recursiveTrackCounts.getOrDefault(parentId, 0) +
                            recursiveTrackCounts.getOrDefault(folder.folderId, 0)
                }
            }
        LibrarySnapshot(
            rootUri = rootDocumentUri,
            folders = folders.values.map { folder ->
                folder.copy(
                    directTrackCount = directTrackCounts.getOrDefault(folder.folderId, 0),
                    recursiveTrackCount = recursiveTrackCounts.getOrDefault(folder.folderId, 0),
                )
            },
            audioFiles = audioFiles,
            issues = issues,
        )
    }

    private fun audioFormat(filename: String, mimeType: String?): String? {
        val extension = filename.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when {
            extension == "mp3" || mimeType.equals("audio/mpeg", ignoreCase = true) -> "MP3"
            extension == "flac" ||
                mimeType.equals("audio/flac", ignoreCase = true) ||
                mimeType.equals("audio/x-flac", ignoreCase = true) -> "FLAC"
            else -> null
        }
    }

    private fun normalizedMimeType(mimeType: String?, format: String): String =
        mimeType?.takeIf { it.startsWith("audio/", ignoreCase = true) }
            ?: when (format) {
                "MP3" -> "audio/mpeg"
                else -> "audio/flac"
            }

    private fun isArtworkFile(filename: String): Boolean =
        filename.lowercase(Locale.ROOT) in ARTWORK_FILENAMES

    private fun isUnknownMetadata(value: String): Boolean =
        value.isBlank() || value.equals("<unknown>", ignoreCase = true)

    private data class FolderVisit(
        val document: MusicDocument,
        val folderId: String,
        val parentFolderId: String?,
        val relativePath: String,
    )

    private companion object {
        const val PROGRESS_INTERVAL = 32
        val ARTWORK_FILENAMES = setOf(
            "folder.jpg",
            "cover.jpg",
            "album.jpg",
            "front.jpg",
            "cover.png",
            "folder.png",
        )
    }
}
