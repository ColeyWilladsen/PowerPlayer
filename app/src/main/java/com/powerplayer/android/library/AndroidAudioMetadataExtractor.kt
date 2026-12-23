package com.powerplayer.android.library

import android.content.ContentResolver
import android.media.MediaMetadataRetriever
import android.net.Uri

class AndroidAudioMetadataExtractor(
    private val contentResolver: ContentResolver,
) : AudioMetadataExtractor {
    override fun extract(documentUri: Uri): ExtractedAudioMetadata {
        val retriever = MediaMetadataRetriever()
        return try {
            val descriptor = contentResolver.openFileDescriptor(documentUri, "r")
                ?: return failedMetadata("The document provider could not open this file.")
            descriptor.use {
                retriever.setDataSource(it.fileDescriptor)
                val embeddedArtworkAvailable = retriever.embeddedPicture != null
                ExtractedAudioMetadata(
                    title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE),
                    artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST),
                    album = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM),
                    trackNumber = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER)
                        ?.substringBefore('/')
                        ?.toIntOrNull(),
                    durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                        ?.toLongOrNull()
                        ?.coerceAtLeast(0L)
                        ?: 0L,
                    hasEmbeddedArtwork = embeddedArtworkAvailable,
                    error = null,
                )
            }
        } catch (exception: Exception) {
            failedMetadata("Metadata unavailable: ${exception.javaClass.simpleName}.")
        } finally {
            retriever.release()
        }
    }

    private fun failedMetadata(error: String) = ExtractedAudioMetadata(
        title = null,
        artist = null,
        album = null,
        trackNumber = null,
        durationMs = 0L,
        hasEmbeddedArtwork = false,
        error = error,
    )
}
