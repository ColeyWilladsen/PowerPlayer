package com.powerplayer.android

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.os.Build
import android.provider.MediaStore
import java.io.File

class FolderScanner(context: Context) {
    private val appContext = context.applicationContext
    private val resolver = appContext.contentResolver

    fun hasAudioPermission(): Boolean {
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        return appContext.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    }

    fun getAllTracks(): List<AudioTrack> {
        if (!hasAudioPermission()) return emptyList()

        val pathColumn = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Audio.Media.RELATIVE_PATH
        } else {
            MediaStore.Audio.Media.DATA
        }
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.DISPLAY_NAME,
            pathColumn,
        )
        val cursor = resolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            projection,
            "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.DURATION} > 0",
            null,
            "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC",
        ) ?: error("MediaStore returned no cursor for the audio library.")

        return cursor.use(::readTracks)
    }

    fun getTracksInFolder(
        folderPath: String,
        tracks: List<AudioTrack> = getAllTracks(),
    ): List<AudioTrack> = tracks.filter { it.folderPath == folderPath }

    fun getChildFolderPaths(
        folderPath: String,
        tracks: List<AudioTrack> = getAllTracks(),
    ): List<String> {
        val prefix = if (folderPath.isEmpty()) "" else "$folderPath/"
        return tracks
            .asSequence()
            .map { it.folderPath }
            .filter { it.startsWith(prefix) && it != folderPath }
            .mapNotNull { childPath ->
                val remainder = childPath.removePrefix(prefix)
                val childName = remainder.substringBefore('/')
                if (childName.isEmpty()) null else prefix + childName
            }
            .distinct()
            .sortedWith(String.CASE_INSENSITIVE_ORDER)
            .toList()
    }

    fun findTrack(id: String): AudioTrack? = getAllTracks().firstOrNull { it.id == id }

    private fun readTracks(cursor: Cursor): List<AudioTrack> {
        val idIndex = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
        val titleIndex = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
        val artistIndex = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
        val albumIndex = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
        val durationIndex = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
        val displayNameIndex = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
        val pathColumn = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Audio.Media.RELATIVE_PATH
        } else {
            MediaStore.Audio.Media.DATA
        }
        val pathIndex = cursor.getColumnIndexOrThrow(pathColumn)
        val tracks = ArrayList<AudioTrack>(cursor.count)

        while (cursor.moveToNext()) {
            val id = cursor.getLong(idIndex)
            val displayName = cursor.getString(displayNameIndex).orEmpty()
            val title = cursor.getString(titleIndex)
                .takeUnless { it.isNullOrBlank() || it == MediaStore.UNKNOWN_STRING }
                ?: displayName.substringBeforeLast('.', displayName)
            val rawPath = cursor.getString(pathIndex).orEmpty()
            val folderPath = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                rawPath.trimEnd('/')
            } else {
                File(rawPath).parent.orEmpty()
            }

            tracks += AudioTrack(
                id = id.toString(),
                title = title,
                artist = cursor.getString(artistIndex)
                    .takeUnless { it.isNullOrBlank() || it == MediaStore.UNKNOWN_STRING }
                    .orEmpty(),
                album = cursor.getString(albumIndex)
                    .takeUnless { it.isNullOrBlank() || it == MediaStore.UNKNOWN_STRING }
                    .orEmpty(),
                folderPath = folderPath,
                contentUri = ContentUris.withAppendedId(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    id,
                ).toString(),
                durationMs = cursor.getLong(durationIndex),
            )
        }
        return tracks
    }

}
