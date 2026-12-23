package com.powerplayer.android.library

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import androidx.sqlite.db.SimpleSQLiteQuery
import com.powerplayer.android.FolderScanner
import com.powerplayer.android.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Locale

data class LibrarySummary(
    val rootFolder: FolderEntity?,
    val folderCount: Int,
    val audioFileCount: Int,
)

class MusicLibraryRepository(
    context: Context,
    private val databaseOverride: MusicLibraryDatabase? = null,
    private val documentTreeOverride: MusicDocumentTree? = null,
    private val metadataExtractorOverride: AudioMetadataExtractor? = null,
) {
    private val appContext = context.applicationContext
    private val settingsRepository = SettingsRepository(appContext)
    private val database by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        databaseOverride ?: MusicLibraryDatabase.create(appContext)
    }
    private val scanner by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        FolderScanner(
            documentTree = documentTreeOverride ?: SafMusicDocumentTree(appContext),
            metadataExtractor = metadataExtractorOverride
                ?: AndroidAudioMetadataExtractor(appContext.contentResolver),
        )
    }
    private val scanScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val scanMutex = Mutex()
    private val mutableScanState = MutableStateFlow<LibraryScanState>(LibraryScanState.Idle)
    private var scanJob: Job? = null

    val scanState: StateFlow<LibraryScanState> = mutableScanState.asStateFlow()

    val selectedMusicFolderUri: String?
        get() = settingsRepository.selectedMusicFolderUri

    @Synchronized
    fun selectMusicFolder(uri: Uri): Job {
        val oldUri = settingsRepository.selectedMusicFolderUri
        if (!settingsRepository.saveSelectedMusicFolderUri(uri.toString())) {
            throw IllegalStateException("Could not save the selected Music folder.")
        }
        if (oldUri != uri.toString()) {
            scanJob?.cancel()
            scanJob = null
        }
        return startScan()
    }

    @Synchronized
    fun startScan(): Job {
        scanJob?.takeIf(Job::isActive)?.let { return it }
        val job = scanScope.launch {
            scanMutex.withLock {
                performScan()
            }
        }
        scanJob = job
        return job
    }

    @Synchronized
    fun cancelScan() {
        scanJob?.cancel()
    }

    suspend fun getLibrarySummary(): LibrarySummary {
        val root = currentRootFolder()
        if (root == null) return LibrarySummary(null, 0, 0)
        return LibrarySummary(
            rootFolder = root,
            folderCount = database.folderDao().count(),
            audioFileCount = database.audioFileDao().count(),
        )
    }

    suspend fun findFolderById(folderId: String): FolderEntity? {
        if (currentRootFolder() == null) return null
        return database.folderDao().findById(folderId)
    }

    suspend fun findFolderByName(name: String): FolderEntity? {
        if (currentRootFolder() == null) return null
        val folders = database.folderDao()
        val exact = folders.findByExactName(name)
        if (exact.isNotEmpty()) return exact.singleOrNull()

        val caseInsensitive = folders.findByCaseInsensitiveName(name)
        if (caseInsensitive.isNotEmpty()) return caseInsensitive.singleOrNull()

        val normalized = StableIds.normalizeFolderName(name)
        if (normalized.isEmpty()) return null
        val normalizedMatches = folders.findByNormalizedName(normalized)
        if (normalizedMatches.isNotEmpty()) return normalizedMatches.singleOrNull()
        return folders.findByNormalizedPart(normalized).singleOrNull()
    }

    suspend fun findFoldersByName(name: String): List<FolderEntity> {
        if (currentRootFolder() == null) return emptyList()
        val normalized = StableIds.normalizeFolderName(name)
        if (normalized.isEmpty()) return emptyList()
        val exact = database.folderDao().findByExactName(name)
        if (exact.isNotEmpty()) return exact
        val caseInsensitive = database.folderDao().findByCaseInsensitiveName(name)
        if (caseInsensitive.isNotEmpty()) return caseInsensitive
        return database.folderDao().findByNormalizedName(normalized)
    }

    suspend fun getDuplicateFolderNames(): Map<String, List<FolderEntity>> {
        if (currentRootFolder() == null) return emptyMap()
        val dao = database.folderDao()
        return dao.getDuplicateNormalizedNames()
            .sorted()
            .associateWith { normalizedName -> dao.findByNormalizedName(normalizedName) }
    }

    suspend fun getFolderChildren(folderId: String): List<FolderEntity> {
        if (findFolderById(folderId) == null) return emptyList()
        return database.folderDao().getChildren(folderId)
    }

    suspend fun getDescendantFolders(folderId: String): List<FolderEntity> {
        if (findFolderById(folderId) == null) return emptyList()
        val query = SimpleSQLiteQuery(
            """
            WITH RECURSIVE descendants(folderId) AS (
                SELECT folderId FROM folders WHERE parentFolderId = ?
                UNION ALL
                SELECT folders.folderId
                FROM folders JOIN descendants ON folders.parentFolderId = descendants.folderId
            )
            SELECT folders.* FROM folders
            JOIN descendants ON folders.folderId = descendants.folderId
            ORDER BY folders.relativePath COLLATE NOCASE ASC, folders.folderId ASC
            """.trimIndent(),
            arrayOf(folderId),
        )
        return database.folderDao().getDescendants(query)
    }

    suspend fun getRecursiveAudioFiles(folderId: String): List<AudioFileEntity> {
        if (findFolderById(folderId) == null) return emptyList()
        val query = SimpleSQLiteQuery(
            """
            WITH RECURSIVE descendants(folderId) AS (
                SELECT folderId FROM folders WHERE folderId = ?
                UNION ALL
                SELECT folders.folderId
                FROM folders JOIN descendants ON folders.parentFolderId = descendants.folderId
            )
            SELECT audio_files.* FROM audio_files
            JOIN descendants ON audio_files.folderId = descendants.folderId
            ORDER BY audio_files.title COLLATE NOCASE ASC,
                     audio_files.artist COLLATE NOCASE ASC,
                     audio_files.album COLLATE NOCASE ASC,
                     audio_files.filename COLLATE NOCASE ASC,
                     audio_files.fileId ASC
            """.trimIndent(),
            arrayOf(folderId),
        )
        return database.audioFileDao().getRecursiveFiles(query)
    }

    suspend fun getDirectAudioFiles(folderId: String): List<AudioFileEntity> {
        if (findFolderById(folderId) == null) return emptyList()
        return database.audioFileDao().getDirectFiles(folderId)
    }

    suspend fun getAllFolders(): List<FolderEntity> {
        if (currentRootFolder() == null) return emptyList()
        return database.folderDao().getAll()
    }

    suspend fun searchAudioFiles(query: String): List<AudioFileEntity> {
        if (currentRootFolder() == null || query.isBlank()) return emptyList()
        return database.audioFileDao().search(query)
    }

    suspend fun findAudioFileById(fileId: String): AudioFileEntity? {
        if (currentRootFolder() == null) return null
        return database.audioFileDao().findById(fileId)
    }

    suspend fun getAllAudioFiles(): List<AudioFileEntity> {
        if (currentRootFolder() == null) return emptyList()
        return database.audioFileDao().getAll()
    }

    suspend fun isFolderAccessPersisted(uri: Uri): Boolean =
        appContext.contentResolver.persistedUriPermissions.any { permission ->
            permission.uri == uri && permission.isReadPermission
        }

    fun cancelAndClose() {
        cancelScan()
        scanScope.coroutineContext[Job]?.cancel()
        if (databaseOverride != null && database.isOpen) database.close()
    }

    private suspend fun performScan() {
        val selectedUri = settingsRepository.selectedMusicFolderUri
        if (selectedUri == null) {
            mutableScanState.value = LibraryScanState.Failed("Select a Music folder before scanning.")
            return
        }

        try {
            val existingFiles = database.audioFileDao().getAll().associateBy(AudioFileEntity::fileId)
            val snapshot = scanner.scan(Uri.parse(selectedUri), existingFiles) { progress ->
                mutableScanState.value = LibraryScanState.Scanning(progress)
            }
            database.withTransaction {
                val scanDao = database.libraryScanDao()
                scanDao.clearFolderIds()
                scanDao.clearAudioIds()
                scanDao.insertFolderIds(snapshot.folders.map { ScanFolderIdEntity(it.folderId) })
                scanDao.insertAudioIds(snapshot.audioFiles.map { ScanAudioIdEntity(it.fileId) })
                database.folderDao().upsertAll(
                    snapshot.folders.sortedBy { it.relativePath.length },
                )
                database.audioFileDao().upsertAll(snapshot.audioFiles)
                scanDao.deleteUnseenAudioFiles()
                scanDao.deleteUnseenFolders()
                scanDao.clearFolderIds()
                scanDao.clearAudioIds()
            }
            mutableScanState.value = LibraryScanState.Complete(
                folderCount = snapshot.folders.size,
                audioFileCount = snapshot.audioFiles.size,
                issues = snapshot.issues,
            )
        } catch (exception: CancellationException) {
            val cancelledJob = currentCoroutineContext()[Job]
            synchronized(this) {
                if (scanJob === cancelledJob) mutableScanState.value = LibraryScanState.Idle
            }
            throw exception
        } catch (exception: Exception) {
            mutableScanState.value = LibraryScanState.Failed(
                exception.message ?: "The library scan failed; the previous index was preserved.",
            )
        }
    }

    private suspend fun currentRootFolder(): FolderEntity? {
        val selectedUri = settingsRepository.selectedMusicFolderUri ?: return null
        return database.folderDao().findRoot()?.takeIf { it.documentUri == selectedUri }
    }
}
