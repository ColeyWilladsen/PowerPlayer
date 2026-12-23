package com.powerplayer.android

import android.content.Context
import androidx.media3.common.Player
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SettingsRepositoryTest {
    private val context = RuntimeEnvironment.getApplication()
    private val preferences = context.getSharedPreferences("playback_settings", Context.MODE_PRIVATE)
    private val playlistPreferences =
        context.getSharedPreferences("playback_playlist", Context.MODE_PRIVATE)
    private lateinit var settings: SettingsRepository

    @Before
    fun setUp() {
        preferences.edit().clear().commit()
        playlistPreferences.edit().clear().commit()
        settings = SettingsRepository(context)
    }

    @After
    fun tearDown() {
        preferences.edit().clear().commit()
        playlistPreferences.edit().clear().commit()
    }

    @Test
    fun persistsPlaybackAndPlaylistRecoveryState() {
        val trackIds = listOf("first-track", "second-track")
        assertTrue(settings.savePlaylistDefinition("folder-42", trackIds))
        settings.savePlaybackState(
            mediaId = PlaylistManager.trackMediaId("second-track"),
            positionMs = 42_000L,
            shuffleEnabled = true,
            repeatMode = Player.REPEAT_MODE_ALL,
        )

        val restored = SettingsRepository(context)
        assertEquals("folder-42", restored.lastSelectedFolderId)
        assertEquals(trackIds, restored.lastPlaylistTrackIds)
        assertTrue(restored.hasSavedPlaylistDefinition)
        assertEquals(PlaylistManager.trackMediaId("second-track"), restored.lastPlayedTrackId)
        assertEquals(42_000L, restored.lastPlayedPositionMs)
        assertTrue(restored.shuffleModeEnabled)
        assertEquals(Player.REPEAT_MODE_ALL, restored.repeatMode)
    }

    @Test
    fun playbackSettingsHaveSafeDefaults() {
        assertEquals(null, settings.lastSelectedFolderId)
        assertEquals(emptyList<String>(), settings.lastPlaylistTrackIds)
        assertEquals(Player.REPEAT_MODE_OFF, settings.repeatMode)
        assertEquals(false, settings.shuffleModeEnabled)
    }
}
