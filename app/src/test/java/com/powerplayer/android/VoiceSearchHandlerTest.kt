package com.powerplayer.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceSearchHandlerTest {
    private val handler = VoiceSearchHandler()
    private val tracks = listOf(
        track("1", "Here Comes the Sun", "The Beatles"),
        track("2", "Sunrise", "Norah Jones"),
        track("3", "Come Together", "The Beatles"),
    )

    @Test
    fun searchMatchesSpokenTitleAndArtistTerms() {
        val results = handler.search(tracks, "Play Here Comes the Sun by Beatles")

        assertEquals(listOf("1"), results.map { it.id })
    }

    @Test
    fun searchDoesNotReturnAllTracksForOnlyCommandWords() {
        assertEquals(emptyList<AudioTrack>(), handler.search(tracks, "play the song"))
    }

    @Test
    fun preservesFolderNamesAndProducesCommandFreeCandidates() {
        assertEquals("play the classic rock", handler.normalizeQuery("Play the Classic Rock"))
        val classicRockCandidates =
            handler.folderQueryCandidates("Okay Google, play the Classic-Rock on PowerPlayer")
        assertEquals("classic rock", classicRockCandidates.last())

        val theWhoCandidates = handler.folderQueryCandidates("Play The Who")
        assertTrue(theWhoCandidates.contains("the who"))
        assertEquals("who", theWhoCandidates.last())
        assertEquals(listOf("1"), handler.search(tracks, "Play Here Comes The Sun").map { it.id })
    }

    private fun track(id: String, title: String, artist: String) = AudioTrack(
        id = id,
        title = title,
        artist = artist,
        album = "",
        folderPath = "",
        contentUri = "",
        durationMs = 1_000L,
    )
}
