package com.powerplayer.android

import com.powerplayer.android.library.FolderEntity
import com.powerplayer.android.library.MusicLibraryRepository
import java.util.Locale

data class VoiceFolderMatch(
    val folder: FolderEntity,
    val matchingFolderCount: Int,
    val matchedQuery: String,
)

class VoiceSearchHandler {
    fun normalizeQuery(query: String): String =
        query.lowercase(Locale.ROOT)
            .split(WORD_BOUNDARY)
            .filter(String::isNotBlank)
            .joinToString(" ")

    fun folderQueryCandidates(query: String): List<String> {
        val normalized = normalizeQuery(query)
        if (normalized.isEmpty()) return emptyList()

        val withoutAppName = normalized.removeSuffix(" on powerplayer").trim()
        val terms = withoutAppName.split(' ').toMutableList()
        if (terms.size >= 2 && terms[0] in ASSISTANT_PREFIXES && terms[1] == "google") {
            repeat(2) { terms.removeAt(0) }
        }

        var removedPlayCommand = false
        when {
            terms.firstOrNull() == "listen" -> {
                terms.removeAt(0)
                if (terms.firstOrNull() == "to") terms.removeAt(0)
                removedPlayCommand = true
            }
            terms.firstOrNull() in PLAY_COMMANDS -> {
                terms.removeAt(0)
                removedPlayCommand = true
            }
        }

        val commandless = terms.joinToString(" ")
        val candidates = mutableListOf(normalized, withoutAppName, commandless)
        if (removedPlayCommand && commandless.startsWith("the ")) {
            candidates += commandless.removePrefix("the ").trim()
        }
        if (removedPlayCommand && commandless.startsWith("folder ")) {
            candidates += commandless.removePrefix("folder ").trim()
        }
        if (removedPlayCommand && commandless.startsWith("folders ")) {
            candidates += commandless.removePrefix("folders ").trim()
        }
        return candidates.filter(String::isNotBlank).distinct()
    }

    suspend fun findFolder(
        query: String,
        musicLibrary: MusicLibraryRepository,
    ): VoiceFolderMatch? {
        val candidates = folderQueryCandidates(query)
        for (candidate in candidates) {
            val matches = musicLibrary.findFoldersByName(candidate)
            if (matches.isNotEmpty()) {
                val selected = matches.minWithOrNull(
                    compareBy<FolderEntity> { it.relativePath.lowercase(Locale.ROOT) }
                        .thenBy(FolderEntity::folderId),
                ) ?: continue
                return VoiceFolderMatch(selected, matches.size, candidate)
            }
        }

        for (candidate in candidates) {
            val folder = musicLibrary.findFolderByName(candidate) ?: continue
            return VoiceFolderMatch(folder, 1, candidate)
        }
        return null
    }

    fun search(tracks: List<AudioTrack>, query: String): List<AudioTrack> {
        val normalizedQuery = normalizeQuery(query)
        if (normalizedQuery.isEmpty()) return emptyList()
        val terms = normalizedQuery.split(' ')
            .filterNot { it in VOICE_COMMAND_WORDS }
        if (terms.isEmpty()) return emptyList()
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
        val ASSISTANT_PREFIXES = setOf("okay", "hey")
        val PLAY_COMMANDS = setOf("play", "start")
        val VOICE_COMMAND_WORDS = setOf(
            "okay",
            "hey",
            "google",
            "play",
            "start",
            "listen",
            "to",
            "the",
            "song",
            "track",
            "music",
            "by",
            "on",
            "powerplayer",
            "folder",
            "folders",
        )
    }
}
