package com.powerplayer.android

import android.net.Uri
import com.powerplayer.android.library.ExtractedAudioMetadata
import com.powerplayer.android.library.FakeAudioMetadataExtractor
import com.powerplayer.android.library.FakeMusicDocument
import com.powerplayer.android.library.FakeMusicDocumentTree
import com.powerplayer.android.library.IncompleteLibraryScanException
import com.powerplayer.android.library.StableIds
import com.powerplayer.android.library.fakeMusicRoot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FolderScannerTest {
    private val treeUri = Uri.parse("content://fake.music/tree/music")

    @Test
    fun recursivelyIndexesMp3FlacFoldersEmptyFoldersAndArtwork() = runBlocking {
        val metadata = FakeAudioMetadataExtractor()
        val root = exampleTree(metadata)
        val scanner = FolderScanner(FakeMusicDocumentTree(root), metadata)

        val snapshot = scanner.scan(treeUri)

        assertEquals(8, snapshot.folders.size)
        assertEquals(5, snapshot.audioFiles.size)
        assertTrue(snapshot.audioFiles.all { it.format == "MP3" || it.format == "FLAC" })
        assertTrue(snapshot.audioFiles.none { it.filename.endsWith(".txt") })

        val rootFolder = snapshot.folders.single { it.parentFolderId == null }
        val classicRock = snapshot.folders.single { it.folderName == "Classic Rock" }
        val aerosmith = snapshot.folders.single { it.folderName == "Aerosmith" }
        val empty = snapshot.folders.single { it.folderName == "Empty" }
        assertEquals(5, rootFolder.recursiveTrackCount)
        assertEquals(3, classicRock.recursiveTrackCount)
        assertEquals("Classic Rock/Aerosmith", aerosmith.relativePath)
        assertEquals(2, aerosmith.directTrackCount)
        assertEquals(0, empty.recursiveTrackCount)
        assertTrue(classicRock.artworkReferences.any { it.endsWith("folder.jpg") })

        val dreamOn = snapshot.audioFiles.single { it.filename == "Dream On.mp3" }
        val missingTags = snapshot.audioFiles.single { it.filename == "More Than a Feeling.flac" }
        assertEquals("Dream On", dreamOn.title)
        assertEquals(1, dreamOn.trackNumber)
        assertEquals(259_000L, dreamOn.duration)
        assertEquals(dreamOn.documentUri, dreamOn.artworkReference)
        assertEquals("More Than a Feeling", missingTags.title)
        assertEquals("", missingTags.artist)
        assertEquals("", missingTags.album)
        assertEquals("audio/flac", missingTags.mimeType)
        assertTrue(snapshot.issues.isEmpty())
    }

    @Test
    fun keepsCorruptedAudioIndexedAndReportsTheMetadataFailure() = runBlocking {
        val root = fakeMusicRoot(treeUri)
        val broken = root.file("broken.mp3")
        val unreadable = root.file("unreadable.flac").apply { canRead = false }
        val metadata = FakeAudioMetadataExtractor().apply {
            values[broken.uri.toString()] = ExtractedAudioMetadata(error = "decoder failure")
        }

        val result = FolderScanner(FakeMusicDocumentTree(root), metadata).scan(treeUri)

        assertEquals(2, result.audioFiles.size)
        val brokenAudio = result.audioFiles.single { it.fileId == StableIds.fromDocumentUri(broken.uri.toString()) }
        val unreadableAudio = result.audioFiles.single {
            it.fileId == StableIds.fromDocumentUri(unreadable.uri.toString())
        }
        assertEquals("broken", brokenAudio.title)
        assertEquals("decoder failure", brokenAudio.scanError)
        assertEquals("unreadable.flac", unreadableAudio.filename)
        assertTrue(unreadableAudio.scanError.orEmpty().contains("not readable"))
        assertEquals(2, result.issues.size)
    }

    @Test
    fun rescansReuseStableIdsAndSkipUnchangedMetadata() = runBlocking {
        val root = fakeMusicRoot(treeUri)
        val file = root.file("stable.mp3", size = 10L, lastModified = 500L)
        val metadata = FakeAudioMetadataExtractor().apply {
            values[file.uri.toString()] = ExtractedAudioMetadata(title = "Stable", durationMs = 12L)
        }
        val scanner = FolderScanner(FakeMusicDocumentTree(root), metadata)
        val first = scanner.scan(treeUri)
        val existing = first.audioFiles.associateBy { it.fileId }

        val second = scanner.scan(treeUri, existing)

        assertEquals(first.audioFiles.single().fileId, second.audioFiles.single().fileId)
        assertEquals(1, metadata.calls[file.uri.toString()])
        assertEquals("Stable", second.audioFiles.single().title)
    }

    @Test
    fun changedFilesAreReReadAndUnreadableTreesDoNotProduceSnapshots() = runBlocking {
        val root = fakeMusicRoot(treeUri)
        val file = root.file("changed.flac", size = 10L, lastModified = 500L)
        val metadata = FakeAudioMetadataExtractor().apply {
            values[file.uri.toString()] = ExtractedAudioMetadata(title = "Before")
        }
        val scanner = FolderScanner(FakeMusicDocumentTree(root), metadata)
        val first = scanner.scan(treeUri)
        file.lastModified = 600L
        metadata.values[file.uri.toString()] = ExtractedAudioMetadata(title = "After")

        val second = scanner.scan(treeUri, first.audioFiles.associateBy { it.fileId })

        assertEquals(first.audioFiles.single().fileId, second.audioFiles.single().fileId)
        assertEquals("After", second.audioFiles.single().title)
        assertEquals(2, metadata.calls[file.uri.toString()])

        root.folder("Private").apply { canRead = false }
        val failure = runCatching {
            scanner.scan(treeUri, second.audioFiles.associateBy { it.fileId })
        }
            .exceptionOrNull()
        assertTrue(failure is IncompleteLibraryScanException)
    }

    @Test
    fun reportsCancellationAndRejectsRevokedRootAccess() = runBlocking {
        val root = fakeMusicRoot(treeUri).apply { file("one.mp3") }
        val scanner = FolderScanner(FakeMusicDocumentTree(root), FakeAudioMetadataExtractor())

        val cancellation = runCatching {
            scanner.scan(treeUri) { throw CancellationException("cancel test") }
        }
            .exceptionOrNull()
        assertTrue(cancellation is CancellationException)

        root.canRead = false
        val failure = runCatching { scanner.scan(treeUri) }.exceptionOrNull()
        assertTrue(failure is IncompleteLibraryScanException)
    }

    private fun exampleTree(metadata: FakeAudioMetadataExtractor): FakeMusicDocument {
        val root = fakeMusicRoot(treeUri)
        val aerosmith = root.folder("Classic Rock").folder("Aerosmith")
        val dreamOn = aerosmith.file("Dream On.mp3")
        metadata.values[dreamOn.uri.toString()] = ExtractedAudioMetadata(
            title = "Dream On",
            artist = "Aerosmith",
            album = "Aerosmith",
            trackNumber = 1,
            durationMs = 259_000L,
            hasEmbeddedArtwork = true,
        )
        aerosmith.file("Walk This Way.flac", mimeType = "audio/x-flac")
        val boston = root.children.single { it.name == "Classic Rock" }.folder("Boston")
        boston.file("More Than a Feeling.flac")
        boston.file("notes.txt")
        root.children.single { it.name == "Classic Rock" }.file("folder.jpg")
        val jazz = root.folder("Jazz")
        jazz.folder("Miles Davis").file("So What.flac")
        jazz.folder("John Coltrane").file("Giant Steps.mp3")
        root.folder("Empty")
        return root
    }
}
