package com.powerplayer.android

import android.content.Context
import androidx.media3.common.Player

class SettingsRepository(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(
        PREFERENCES_NAME,
        Context.MODE_PRIVATE,
    )
    private val playlistPreferences = context.applicationContext.getSharedPreferences(
        PLAYLIST_PREFERENCES_NAME,
        Context.MODE_PRIVATE,
    )

    val lastPlayedTrackId: String?
        get() = preferences.getString(KEY_TRACK_ID, null)

    val lastPlayedPositionMs: Long
        get() = preferences.getLong(KEY_POSITION_MS, 0L)

    val lastSelectedFolderId: String?
        get() = playlistPreferences.getString(KEY_SELECTED_FOLDER_ID, null)

    val lastPlaylistTrackIds: List<String>
        get() = playlistPreferences.getString(KEY_PLAYLIST_TRACK_IDS, null)
            ?.lineSequence()
            ?.filter(String::isNotBlank)
            ?.toList()
            .orEmpty()

    val hasSavedPlaylistDefinition: Boolean
        get() = playlistPreferences.contains(KEY_PLAYLIST_TRACK_IDS)

    val shuffleModeEnabled: Boolean
        get() = preferences.getBoolean(KEY_SHUFFLE_ENABLED, false)

    val repeatMode: Int
        get() = preferences.getInt(KEY_REPEAT_MODE, Player.REPEAT_MODE_OFF)
            .takeIf {
                it == Player.REPEAT_MODE_OFF ||
                    it == Player.REPEAT_MODE_ONE ||
                    it == Player.REPEAT_MODE_ALL
            }
            ?: Player.REPEAT_MODE_OFF

    val selectedMusicFolderUri: String?
        get() = preferences.getString(KEY_MUSIC_FOLDER_URI, null)

    fun saveSelectedMusicFolderUri(uri: String): Boolean =
        preferences.edit().putString(KEY_MUSIC_FOLDER_URI, uri).commit()

    fun savePlaylistDefinition(folderId: String, trackIds: List<String>): Boolean =
        playlistPreferences.edit()
            .putString(KEY_SELECTED_FOLDER_ID, folderId)
            .putString(KEY_PLAYLIST_TRACK_IDS, trackIds.joinToString("\n"))
            .commit()

    fun savePlaybackState(
        mediaId: String?,
        positionMs: Long,
        shuffleEnabled: Boolean,
        repeatMode: Int,
    ) {
        if (mediaId?.startsWith(AudioTrack.TRACK_ID_PREFIX) != true) return
        val editor = preferences.edit()
            .putString(KEY_TRACK_ID, mediaId)
            .putLong(KEY_POSITION_MS, positionMs.coerceAtLeast(0L))
            .putBoolean(KEY_SHUFFLE_ENABLED, shuffleEnabled)
            .putInt(KEY_REPEAT_MODE, repeatMode)
        editor
            .apply()
    }

    private companion object {
        const val PREFERENCES_NAME = "playback_settings"
        const val PLAYLIST_PREFERENCES_NAME = "playback_playlist"
        const val KEY_TRACK_ID = "last_played_track_id"
        const val KEY_POSITION_MS = "last_played_position_ms"
        const val KEY_SELECTED_FOLDER_ID = "last_selected_folder_id"
        const val KEY_PLAYLIST_TRACK_IDS = "last_playlist_track_ids"
        const val KEY_SHUFFLE_ENABLED = "shuffle_mode_enabled"
        const val KEY_REPEAT_MODE = "repeat_mode"
        const val KEY_MUSIC_FOLDER_URI = "selected_music_folder_uri"
    }
}
