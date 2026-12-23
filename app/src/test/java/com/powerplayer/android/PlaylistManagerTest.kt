package com.powerplayer.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistManagerTest {
    @Test
    fun exposesStableFoldersCategoryAndPlayableFolderItems() {
        val manager = PlaylistManager()
        val category = manager.foldersCategory()
        val folder = manager.folderItem(
            com.powerplayer.android.library.FolderEntity(
                folderId = "stable-folder-id",
                folderName = "Classic Rock",
                parentFolderId = null,
                documentUri = "content://music/tree",
                relativePath = "",
                directTrackCount = 0,
                recursiveTrackCount = 3,
                lastIndexed = 1L,
                normalizedName = "classicrock",
                artworkReferences = emptyList(),
            ),
        )

        assertEquals(PlaylistManager.ROOT_ID, manager.libraryRoot().mediaId)
        assertEquals(PlaylistManager.FOLDERS_ID, category.mediaId)
        assertEquals(PlaylistManager.FOLDERS_TITLE, category.mediaMetadata.title)
        assertTrue(category.mediaMetadata.isBrowsable == true)
        assertFalse(category.mediaMetadata.isPlayable == true)
        assertEquals("folder:stable-folder-id", folder.mediaId)
        assertEquals("Classic Rock", folder.mediaMetadata.title)
        assertTrue(folder.mediaMetadata.isBrowsable == true)
        assertTrue(folder.mediaMetadata.isPlayable == true)
    }
}
