package com.danielsapps.suite1337.core.gallery

import android.net.TestUriSupport
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderVisibilityAndCategoryRepositoryTest {

    @Test
    fun `GLOBAL_APP exclude hides everywhere while per-screen INCLUDE and EXCLUDE remain scoped`() = runBlocking {
        val store = InMemoryFolderRulesStore()
        val repo = FolderVisibilityRepository(store)

        repo.setFolderVisibilityRule("vault_dir", FolderVisibilityScope.GLOBAL_APP, FolderVisibilityRuleMode.EXCLUDE)
        repo.setFolderVisibilityRule("memes_dir", FolderVisibilityScope.MUSIC, FolderVisibilityRuleMode.EXCLUDE)
        repo.setFolderVisibilityRule("comics_dir", FolderVisibilityScope.GALLERY, FolderVisibilityRuleMode.INCLUDE)
        repo.setFolderCategoryOverride("custom_books", FolderCategoryType.BOOKS_DOCS)
        repo.setFolderCategoryOverride("mixed_stuff", FolderCategoryType.OTHER)

        val snapshot = repo.rulesSnapshotFlow.first()

        // GLOBAL_APP EXCLUDE blocks EVERY screen including explicit per-screen overrides
        FolderVisibilityScope.entries.forEach { scope ->
            assertFalse(
                "GLOBAL_APP EXCLUDE must hide vault_dir in $scope",
                snapshot.isFolderVisibleInScope("vault_dir", scope, FolderCategoryType.PHOTOS_VIDEOS, eligibleFoldersOnly = false)
            )
        }

        // Per-screen EXCLUDE only affects that scope
        assertFalse(snapshot.isFolderVisibleInScope("memes_dir", FolderVisibilityScope.MUSIC, FolderCategoryType.MUSIC, eligibleFoldersOnly = false))
        assertTrue(snapshot.isFolderVisibleInScope("memes_dir", FolderVisibilityScope.GALLERY, FolderCategoryType.PHOTOS_VIDEOS, eligibleFoldersOnly = false))

        // Per-screen INCLUDE keeps folder visible even when eligibleFoldersOnly = true
        assertTrue(snapshot.isFolderVisibleInScope("comics_dir", FolderVisibilityScope.GALLERY, FolderCategoryType.BOOKS_DOCS, eligibleFoldersOnly = true))
        assertFalse(snapshot.isFolderVisibleInScope("other_books", FolderVisibilityScope.GALLERY, FolderCategoryType.BOOKS_DOCS, eligibleFoldersOnly = true))
        assertTrue(snapshot.isFolderVisibleInScope("other_books", FolderVisibilityScope.BOOKS_DOCS, FolderCategoryType.BOOKS_DOCS, eligibleFoldersOnly = true))

        // Manual FolderCategoryOverride overrides auto classification
        val (cat, isManual) = snapshot.resolveEffectiveCategory("custom_books", FolderCategoryType.PHOTOS_VIDEOS)
        assertEquals(FolderCategoryType.BOOKS_DOCS, cat)
        assertTrue(isManual)

        assertFalse(snapshot.isFolderVisibleInScope("mixed_stuff", FolderVisibilityScope.STUDIO_PICKER, FolderCategoryType.MIXED, eligibleFoldersOnly = true))
    }

    @Test
    fun `FolderMediaClassifier detects BOOKS_DOCS and OTHER and FOLDER_TYPE sorts deterministically`() {
        assertEquals(
            FolderCategoryType.BOOKS_DOCS,
            FolderMediaClassifier.classifyCategoryFromExtensions(listOf("epub", "pdf", "cbz"))
        )
        assertEquals(
            FolderCategoryType.OTHER,
            FolderMediaClassifier.classifyCategoryFromExtensions(listOf("bin", "dat", "iso"))
        )
        assertEquals(
            FolderCategoryType.AUDIOBOOKS,
            FolderMediaClassifier.classifyCategoryFromExtensions(listOf("m4b", "m4b", "m4b"))
        )
        assertEquals(
            FolderCategoryType.MUSIC,
            FolderMediaClassifier.classifyCategoryFromExtensions(listOf("flac", "mp3", "opus"))
        )

        val folders = listOf(
            GalleryFolder("3", "Docs", "Documents", TestUriSupport.create(), false, 4, 100L, categoryType = FolderCategoryType.BOOKS_DOCS),
            GalleryFolder("1", "Camera", "DCIM/Camera", TestUriSupport.create(), false, 10, 200L, categoryType = FolderCategoryType.PHOTOS_VIDEOS),
            GalleryFolder("2", "Albums", "Music/Albums", TestUriSupport.create(), false, 8, 150L, categoryType = FolderCategoryType.MUSIC),
            GalleryFolder("4", "PinnedMisc", "Misc", TestUriSupport.create(), false, 1, 50L, isPinned = true, categoryType = FolderCategoryType.OTHER)
        )
        val sorted = folders.sortedWith(FolderVisibilityRepository.folderTypeComparator())
        assertEquals(listOf("PinnedMisc", "Camera", "Albums", "Docs"), sorted.map { it.displayName })
    }
}
