package com.powerplayer.android.library

import android.content.Context
import android.net.Uri
import androidx.room.Room
import com.powerplayer.android.PlaylistManager
import com.powerplayer.android.SettingsRepository
import com.powerplayer.android.VoiceSearchHandler
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MusicLibraryRepositoryTest {
    private lateinit var context: Context
    private lateinit var database: MusicLibraryDatabase
    private lateinit var root: FakeMusicDocument
    private lateinit var tree: FakeMusicDocumentTree
    private lateinit var metadata: FakeAudioMetadataExtractor
    private lateinit var repository: MusicLibraryRepository

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        database = Room.inMemoryDatabaseBuilder(
            context,
            MusicLibraryDatabase::class.java,
        ).build()
        root = fakeMusicRoot(Uri.parse("content://fake.music/tree/music"))
        tree = FakeMusicDocumentTree(root)
        metadata = FakeAudioMetadataExtractor()
        repository = MusicLibraryRepository(context, database, tree, metadata)
    }

    @After
    fun tearDown() {
        repository.cancelAndClose()
    }

    @Test
    fun persistsSelectedRootAndFindsUniqueAndDuplicateFolders() = runBlocking {
        val classicRock = root.folder("Classic Rock")
        val aerosmith = classicRock.folder("Aerosmith")
        aerosmith.file("Dream On.mp3")
        root.folder("Rock").folder("Live")
        root.folder("Jazz").folder("Live")

        repository.selectMusicFolder(root.uri).join()

        assertEquals(root.uri.toString(), SettingsRepository(context).selectedMusicFolderUri)
        assertTrue(
            "Unexpected scan state: ${repository.scanState.value}",
            repository.scanState.value is LibraryScanState.Complete,
        )
        assertEquals(aerosmith.name, repository.findFolderByName(" aerosmith ")?.folderName)
        assertNull(repository.findFolderByName("Live"))
        assertEquals(2, repository.findFoldersByName("live").size)
        assertEquals(2, repository.getDuplicateFolderNames()["live"]?.size)
        val voiceMatch = VoiceSearchHandler()
            .findFolder("Okay Google, play the Live on PowerPlayer", repository)!!
        assertEquals(2, voiceMatch.matchingFolderCount)
        assertEquals("Jazz/Live", voiceMatch.folder.relativePath)
        val indexedClassicRock = repository.findFolderByName(classicRock.name)!!
        assertEquals(1, repository.getFolderChildren(indexedClassicRock.folderId).size)
    }

    @Test
    fun recursiveQueriesAndRescansReflectAddsUpdatesAndRemovals() = runBlocking {
        val parent = root.folder("Rock")
        val album = parent.folder("Album")
        val keep = album.file("Keep.mp3", size = 10L, lastModified = 500L)
        val remove = parent.file("Remove.flac", size = 11L, lastModified = 500L)
        metadata.values[keep.uri.toString()] = ExtractedAudioMetadata(title = "Keep")
        metadata.values[remove.uri.toString()] = ExtractedAudioMetadata(title = "Remove")
        repository.selectMusicFolder(root.uri).join()

        assertTrue(
            "Unexpected scan state: ${repository.scanState.value}",
            repository.scanState.value is LibraryScanState.Complete,
        )
        val parentFolder = repository.findFolderByName("Rock")!!
        val firstSnapshotFiles = repository.getRecursiveAudioFiles(parentFolder.folderId)
        assertEquals(listOf("Keep", "Remove"), firstSnapshotFiles.map { it.title })
        assertEquals(1, repository.getDescendantFolders(parentFolder.folderId).size)

        parent.children.remove(remove)
        val added = parent.file("Added.flac", size = 12L, lastModified = 700L)
        metadata.values[added.uri.toString()] = ExtractedAudioMetadata(title = "Added")
        keep.lastModified = 600L
        metadata.values[keep.uri.toString()] = ExtractedAudioMetadata(title = "Updated")
        repository.startScan().join()

        val currentFiles = repository.getRecursiveAudioFiles(parentFolder.folderId)
        assertEquals(listOf("Added", "Updated"), currentFiles.map { it.title })
        assertNull(repository.findAudioFileById(
            StableIds.fromDocumentUri(remove.uri.toString()),
        ))
        assertEquals(2, repository.getLibrarySummary().audioFileCount)
        assertEquals(2, repository.getLibrarySummary().rootFolder!!.recursiveTrackCount)
        assertEquals(2, repository.searchAudioFiles("a").size)
        assertEquals(1, repository.getDirectAudioFiles(parentFolder.folderId).size)
    }

    @Test
    fun folderPlaylistIncludesDescendantsInOrderAndSkipsBrokenFiles() = runBlocking {
        val classicRock = root.folder("Classic Rock")
        val topTrack = classicRock.file("Track 10.mp3")
        val unnumberedTrack = classicRock.file("Unnumbered.mp3")
        val aerosmith = classicRock.folder("Aerosmith")
        val aeroTrackThree = aerosmith.file("Track 03.mp3")
        val aeroTrackOne = aerosmith.file("Track 01.mp3")
        val brokenTrack = aerosmith.file("Broken.mp3")
        val bostonTrack = classicRock.folder("Boston").file("Boston.flac")
        val jazzTrack = root.folder("Jazz").file("So What.flac")
        metadata.values[topTrack.uri.toString()] = ExtractedAudioMetadata(trackNumber = 10)
        metadata.values[aeroTrackThree.uri.toString()] = ExtractedAudioMetadata(trackNumber = 3)
        metadata.values[aeroTrackOne.uri.toString()] = ExtractedAudioMetadata(trackNumber = 1)
        metadata.values[brokenTrack.uri.toString()] = ExtractedAudioMetadata(error = "bad audio")
        repository.selectMusicFolder(root.uri).join()

        val manager = PlaylistManager()
        val playlist = manager.createFolderPlaylist(
            StableIds.fromDocumentUri(
                repository.findFolderByName("Classic Rock")!!.documentUri,
            ),
            repository,
        )
        val expectedIds = listOf(
            topTrack,
            unnumberedTrack,
            aeroTrackOne,
            aeroTrackThree,
            bostonTrack,
        ).map { StableIds.fromDocumentUri(it.uri.toString()) }
        val actualIds = playlist.mediaItems.mapNotNull {
            manager.trackIdFromMediaId(it.mediaId)
        }

        assertEquals(expectedIds, actualIds)
        assertEquals(actualIds.size, actualIds.toSet().size)
        assertFalse(actualIds.contains(StableIds.fromDocumentUri(brokenTrack.uri.toString())))
        assertFalse(actualIds.contains(StableIds.fromDocumentUri(jazzTrack.uri.toString())))

        val restoredPlaylist = manager.restoreFolderPlaylist(
            playlist.folderId,
            listOf(expectedIds.last(), "removed-track-id", expectedIds.first()),
            repository,
        )
        assertEquals(
            listOf(expectedIds.last(), expectedIds.first()),
            restoredPlaylist.mediaItems.mapNotNull {
                manager.trackIdFromMediaId(it.mediaId)
            },
        )

        val shuffledIds = manager.createFolderPlaylist(
            playlist.folderId,
            repository,
            shuffle = true,
        ).mediaItems.mapNotNull { manager.trackIdFromMediaId(it.mediaId) }
        assertEquals(expectedIds.toSet(), shuffledIds.toSet())
        assertEquals(shuffledIds.size, shuffledIds.toSet().size)

        val laterTrack = classicRock.file("Later.mp3")
        repository.startScan().join()
        assertEquals(
            expectedIds,
            playlist.mediaItems.mapNotNull { manager.trackIdFromMediaId(it.mediaId) },
        )
        val rescannedPlaylist = manager.createFolderPlaylist(playlist.folderId, repository)
        assertTrue(
            rescannedPlaylist.mediaItems.any {
                manager.trackIdFromMediaId(it.mediaId) ==
                    StableIds.fromDocumentUri(laterTrack.uri.toString())
            },
        )
    }

    @Test
    fun changedRootHidesOldCatalogAndFailedScanPreservesLastCommittedSnapshot() = runBlocking {
        val oldFile = root.file("Old.mp3", lastModified = 500L)
        metadata.values[oldFile.uri.toString()] = ExtractedAudioMetadata(title = "Old")
        repository.selectMusicFolder(root.uri).join()
        val oldRootId = StableIds.fromDocumentUri(root.uri.toString())

        val selectedUri = Uri.parse("content://fake.music/tree/other")
        val otherRoot = fakeMusicRoot(selectedUri, "Other")
        otherRoot.file("New.flac")
        tree.rootDocument = otherRoot
        repository.selectMusicFolder(selectedUri).join()

        assertNull(repository.findFolderById(oldRootId))
        assertEquals(1, repository.getLibrarySummary().audioFileCount)
        val committedFileId = StableIds.fromDocumentUri(
            otherRoot.children.single().uri.toString(),
        )

        otherRoot.folder("Broken").apply {
            listFailure = IllegalStateException("provider error")
        }
        repository.startScan().join()

        assertTrue(repository.scanState.value is LibraryScanState.Failed)
        assertNotNull(repository.findAudioFileById(committedFileId))
        assertEquals(1, repository.getLibrarySummary().audioFileCount)
    }

    @Test
    fun cancellationResetsScanStateAndLeavesThePreviousSnapshotIntact() = runBlocking {
        root.file("Pending.mp3")
        repository.selectMusicFolder(root.uri).join()
        val scanStarted = CountDownLatch(1)
        val continueScan = CountDownLatch(1)
        root.beforeListChildren = {
            scanStarted.countDown()
            check(continueScan.await(5, TimeUnit.SECONDS))
        }

        val scanJob = repository.startScan()
        try {
            assertTrue(scanStarted.await(5, TimeUnit.SECONDS))
            repository.cancelScan()
        } finally {
            continueScan.countDown()
        }
        scanJob.join()

        assertEquals(LibraryScanState.Idle, repository.scanState.value)
        assertEquals(1, repository.getLibrarySummary().audioFileCount)
    }

    @Test
    fun indexesTenThousandFilesAndMeasuresLookupAndRetrieval() = runBlocking {
        val databaseName = "powerplayer-library-performance-${System.nanoTime()}.db"
        val performanceDatabase = Room.databaseBuilder(
            context,
            MusicLibraryDatabase::class.java,
            databaseName,
        ).build()
        val performanceRoot = fakeMusicRoot(Uri.parse("content://fake.music/tree/performance"))
        val performanceTree = FakeMusicDocumentTree(performanceRoot)
        val performanceMetadata = FakeAudioMetadataExtractor()
        repeat(10) { areaNumber ->
            val area = performanceRoot.folder("Area %02d".format(areaNumber))
            repeat(5) { discNumber ->
                val disc = area.folder("Disc %02d".format(discNumber))
                repeat(10) { folderNumber ->
                    val folder = disc.folder("Folder %02d".format(folderNumber))
                    repeat(20) { trackNumber ->
                        folder.file(
                            "Track-%02d.mp3".format(trackNumber),
                            size = 1_000L + trackNumber,
                            lastModified = 1_700_000_000_000L,
                        )
                    }
                }
            }
        }

        val performanceRepository = MusicLibraryRepository(
            context,
            performanceDatabase,
            performanceTree,
            performanceMetadata,
        )
        try {
            val startedAt = System.nanoTime()
            performanceRepository.selectMusicFolder(performanceRoot.uri).join()
            val initialScanMs = elapsedMs(startedAt)
            assertEquals(10_000, performanceRepository.getLibrarySummary().audioFileCount)
            assertEquals(561, performanceRepository.getLibrarySummary().folderCount)

            val lookupStartedAt = System.nanoTime()
            val folder = performanceRepository.findFolderByName("Area 09")!!
            val lookupMs = elapsedMs(lookupStartedAt)

            val retrievalStartedAt = System.nanoTime()
            val files = performanceRepository.getRecursiveAudioFiles(folder.folderId)
            val retrievalMs = elapsedMs(retrievalStartedAt)
            assertEquals(1_000, files.size)

            val incrementalStartedAt = System.nanoTime()
            performanceRepository.startScan().join()
            val incrementalScanMs = elapsedMs(incrementalStartedAt)
            assertEquals(10_000, performanceMetadata.calls.values.sum())

            performanceRepository.cancelAndClose()
            val databaseBytes = File(context.getDatabasePath(databaseName).path).length()
            val runtime = Runtime.getRuntime()
            runtime.gc()
            val approximateUsedMemoryBytes = runtime.totalMemory() - runtime.freeMemory()
            println(
                "PowerPlayer catalog metrics: initialScanMs=$initialScanMs, " +
                    "incrementalScanMs=$incrementalScanMs, lookupMs=$lookupMs, " +
                    "retrievalMs=$retrievalMs, databaseBytes=$databaseBytes, " +
                    "approximateUsedMemoryBytes=$approximateUsedMemoryBytes",
            )
            assertTrue(initialScanMs > 0L)
            assertTrue(incrementalScanMs > 0L)
            assertTrue(lookupMs >= 0L)
            assertTrue(retrievalMs >= 0L)
            assertTrue(databaseBytes > 0L)
        } finally {
            performanceRepository.cancelAndClose()
            context.deleteDatabase(databaseName)
        }
    }

    private fun elapsedMs(startedAtNanos: Long): Long =
        (System.nanoTime() - startedAtNanos) / 1_000_000L

}
