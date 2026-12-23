package com.powerplayer.android

import android.content.Context

class SettingsRepository(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(
        PREFERENCES_NAME,
        Context.MODE_PRIVATE,
    )

    val lastPlayedTrackId: String?
        get() = preferences.getString(KEY_TRACK_ID, null)

    val lastPlayedPositionMs: Long
        get() = preferences.getLong(KEY_POSITION_MS, 0L)

    fun savePlaybackState(mediaId: String?, positionMs: Long) {
        if (mediaId?.startsWith(AudioTrack.TRACK_ID_PREFIX) != true) return
        preferences.edit()
            .putString(KEY_TRACK_ID, mediaId)
            .putLong(KEY_POSITION_MS, positionMs.coerceAtLeast(0L))
            .apply()
    }

    private companion object {
        const val PREFERENCES_NAME = "playback_settings"
        const val KEY_TRACK_ID = "last_played_track_id"
        const val KEY_POSITION_MS = "last_played_position_ms"
    }
}
