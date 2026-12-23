package com.powerplayer.android

import java.util.Locale

class VoiceSearchHandler {
    fun normalizeQuery(query: String): String =
        query.lowercase(Locale.ROOT)
            .split(WORD_BOUNDARY)
            .filter { it.isNotBlank() && it !in VOICE_COMMAND_WORDS }
            .joinToString(" ")

    fun search(tracks: List<AudioTrack>, query: String): List<AudioTrack> {
        val normalizedQuery = normalizeQuery(query)
        if (normalizedQuery.isEmpty()) return emptyList()
        val terms = normalizedQuery.split(' ')
        return tracks
            .filter { track ->
                val searchableText = listOf(
                    track.title,
                    track.artist,
                    track.album,
                    track.folderPath,
                ).joinToString(" ").lowercase(Locale.ROOT)
                terms.all(searchableText::contains)
            }
            .sortedWith(
                compareBy<AudioTrack> {
                    val title = it.title.lowercase(Locale.ROOT)
                    when {
                        title == normalizedQuery -> 0
                        title.startsWith(normalizedQuery) -> 1
                        title.contains(normalizedQuery) -> 2
                        else -> 3
                    }
                }.thenBy { it.title.lowercase(Locale.ROOT) },
            )
    }

    private companion object {
        val WORD_BOUNDARY = Regex("[^\\p{L}\\p{N}]+")
        val VOICE_COMMAND_WORDS = setOf("play", "listen", "to", "the", "song", "track", "music", "by")
    }
}
