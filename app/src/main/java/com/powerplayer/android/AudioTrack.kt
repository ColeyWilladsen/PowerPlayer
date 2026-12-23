package com.powerplayer.android

data class AudioTrack(
    val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val folderPath: String,
    val contentUri: String,
    val durationMs: Long,
) {
    val mediaId: String
        get() = "$TRACK_ID_PREFIX$id"

    companion object {
        const val TRACK_ID_PREFIX = "track:"
    }
}
