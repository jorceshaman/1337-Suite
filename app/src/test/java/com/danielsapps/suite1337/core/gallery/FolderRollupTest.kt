package com.danielsapps.suite1337.core.gallery

import android.net.TestUriSupport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderRollupTest {

    private fun folder(
        id: String,
        name: String,
        relPath: String,
        count: Int = 1,
        modified: Long = 100L,
        pinned: Boolean = false,
        hidden: Boolean = false,
        tag: FolderMediaTag = FolderMediaTag.PHOTOS
    ) = GalleryFolder(
        bucketId = id,
        displayName = name,
        relativePath = relPath,
        coverUri = TestUriSupport.create(),
        coverIsVideo = false,
        itemCount = count,
        latestModifiedSec = modified,
        isHiddenFolder = hidden,
        mediaTag = tag,
        isPinned = pinned
    )

    private val systemOn = FolderRollupOptions(collapseSystemAudio = true, collapseNestedTrees = false)
    private val treesOn = FolderRollupOptions(collapseSystemAudio = false, collapseNestedTrees = true)

    // ---- System tones -------------------------------------------------------------------------

    @Test
    fun `ringtones notifications alarms and media audio roll up into one parent card`() {
        val folders = listOf(
            folder("cam", "Camera", "DCIM/Camera/", 10, 500L),
            folder("rt", "Ringtones", "Ringtones/", 4, 300L, tag = FolderMediaTag.MUSIC),
            folder("nt", "Notifications", "Notifications/", 3, 200L, tag = FolderMediaTag.MUSIC),
            folder("al", "Alarms", "Music/Alarms/", 2, 100L, tag = FolderMediaTag.MUSIC),
            folder("ma", "sounds", "media/audio/ui/", 5, 400L, tag = FolderMediaTag.MUSIC)
        )

        val result = FolderRollup.apply(
            folders = folders,
            options = systemOn,
            systemTonesLabel = "Ringtones & Notifications"
        )

        assertEquals(listOf("cam", FolderRollup.SYSTEM_TONES_ID), result.topLevel.map { it.bucketId })
        val parent = result.topLevel.first { it.bucketId == FolderRollup.SYSTEM_TONES_ID }
        assertEquals("Ringtones & Notifications", parent.displayName)
        assertEquals(RollupKind.SYSTEM_TONES, parent.rollupKind)
        assertEquals(14, parent.itemCount)
        assertEquals(400L, parent.latestModifiedSec)
        assertFalse(parent.ownsDirectMedia)
        assertEquals(setOf("rt", "nt", "al", "ma"), parent.memberBucketIds.toSet())
        assertEquals(4, result.childrenByParent.getValue(FolderRollup.SYSTEM_TONES_ID).size)
        assertEquals(FolderRollup.SYSTEM_TONES_ID, result.parentByChild["nt"])
    }

    @Test
    fun `system tone rollup is skipped when the toggle is off`() {
        val folders = listOf(
            folder("rt", "Ringtones", "Ringtones/"),
            folder("cam", "Camera", "DCIM/Camera/")
        )
        val result = FolderRollup.apply(folders, FolderRollupOptions(collapseSystemAudio = false))
        assertEquals(folders, result.topLevel)
        assertTrue(result.childrenByParent.isEmpty())
    }

    @Test
    fun `isSystemToneFolder matches nested and media audio directories only`() {
        assertTrue(FolderRollup.isSystemToneFolder("Ringtones/"))
        assertTrue(FolderRollup.isSystemToneFolder("Music/Alarms/Custom/"))
        assertTrue(FolderRollup.isSystemToneFolder("media/audio/notifications/"))
        assertTrue(FolderRollup.isSystemToneFolder("Android\\media\\audio\\x"))
        assertFalse(FolderRollup.isSystemToneFolder("Music/Albums/"))
        assertFalse(FolderRollup.isSystemToneFolder("media/video/"))
        assertFalse(FolderRollup.isSystemToneFolder(""))
    }

    // ---- Nested trees -------------------------------------------------------------------------

    @Test
    fun `nested tree collapses to the top level parent and exposes children only when opened`() {
        val folders = listOf(
            folder("pics", "Pictures", "Pictures/", 5, 100L),
            folder("vac", "Vacation", "Pictures/Vacation/", 3, 200L),
            folder("day1", "Day1", "Pictures/Vacation/Day1/", 2, 300L),
            folder("dl", "Download", "Download/", 1, 50L)
        )

        val result = FolderRollup.apply(folders, treesOn)

        assertEquals(listOf("pics", "dl"), result.topLevel.map { it.bucketId })
        val pics = result.topLevel.first { it.bucketId == "pics" }
        assertEquals(RollupKind.TREE, pics.rollupKind)
        assertTrue("real top-level folder keeps its own files", pics.ownsDirectMedia)
        assertEquals(10, pics.itemCount)
        assertEquals(300L, pics.latestModifiedSec)
        assertEquals(setOf("vac", "day1"), pics.memberBucketIds.toSet())

        // Opening Pictures reveals only the immediate child (Vacation) as a card...
        val picsChildren = result.childrenByParent.getValue("pics")
        assertEquals(listOf("vac"), picsChildren.map { it.bucketId })
        assertEquals(5, picsChildren.single().itemCount)
        // ...which itself drills down to Day1.
        assertEquals(listOf("day1"), result.childrenByParent.getValue("vac").map { it.bucketId })
        assertEquals(listOf("pics", "vac"), result.ancestorsOf("day1"))
        assertNull(result.parentByChild["dl"])
    }

    @Test
    fun `tree without a folder at the root level gets a virtual parent card`() {
        val folders = listOf(
            folder("cam", "Camera", "DCIM/Camera/", 7, 10L),
            folder("shots", "Screenshots", "DCIM/Screenshots/", 2, 20L)
        )
        val result = FolderRollup.apply(folders, treesOn)

        val parent = result.topLevel.single()
        assertEquals("__ROLLUP_TREE__:dcim", parent.bucketId)
        assertEquals("DCIM", parent.displayName)
        assertFalse(parent.ownsDirectMedia)
        assertEquals(9, parent.itemCount)
        assertEquals(setOf("cam", "shots"), result.childrenByParent.getValue(parent.bucketId).map { it.bucketId }.toSet())
    }

    @Test
    fun `a lone nested folder stays flat`() {
        val folders = listOf(
            folder("cam", "Camera", "DCIM/Camera/"),
            folder("dl", "Download", "Download/")
        )
        val result = FolderRollup.apply(folders, treesOn)
        assertEquals(folders, result.topLevel)
        assertTrue(result.childrenByParent.isEmpty())
    }

    @Test
    fun `pinned folders and favorites are never auto collapsed`() {
        val fav = folder("__VIRTUAL_FAVORITES__", "Favorites", "Virtual Album").copy(isVirtualFavorites = true)
        val folders = listOf(
            fav,
            folder("pinned", "Camera", "DCIM/Camera/", pinned = true),
            folder("shots", "Screenshots", "DCIM/Screenshots/"),
            folder("clips", "Clips", "DCIM/Clips/")
        )
        val result = FolderRollup.apply(folders, treesOn)

        assertTrue(result.topLevel.any { it.bucketId == "__VIRTUAL_FAVORITES__" })
        assertTrue(result.topLevel.any { it.bucketId == "pinned" })
        val parent = result.topLevel.first { it.rollupKind == RollupKind.TREE }
        assertEquals(setOf("shots", "clips"), parent.memberBucketIds.toSet())
    }

    @Test
    fun `hidden nomedia state propagates to the parent only when every child is hidden`() {
        val allHidden = FolderRollup.apply(
            listOf(
                folder("hidden:/s/Vault/a", "a", "Vault/a/", hidden = true),
                folder("hidden:/s/Vault/b", "b", "Vault/b/", hidden = true)
            ),
            treesOn
        ).topLevel.single()
        assertTrue(allHidden.isHiddenFolder)
        assertTrue(allHidden.hasNomedia)

        val mixed = FolderRollup.apply(
            listOf(
                folder("hidden:/s/Mix/a", "a", "Mix/a/", hidden = true),
                folder("open", "b", "Mix/b/", hidden = false)
            ),
            treesOn
        ).topLevel.single()
        assertFalse(mixed.isHiddenFolder)
        assertTrue("badge still shows because a child carries .nomedia", mixed.hasNomedia)
    }

    // ---- User "Group Under Parent Card" -------------------------------------------------------

    @Test
    fun `user groups win over system and tree rules`() {
        val folders = listOf(
            folder("rt", "Ringtones", "Ringtones/"),
            folder("a", "A", "Misc/A/"),
            folder("b", "B", "Misc/B/"),
            folder("c", "C", "Other/C/")
        )
        val options = FolderRollupOptions(
            collapseSystemAudio = true,
            collapseNestedTrees = true,
            userGroups = listOf(UserFolderGroup("Work", setOf("rt", "a", "c")))
        )
        val result = FolderRollup.apply(folders, options)

        val group = result.topLevel.first { it.rollupKind == RollupKind.USER_GROUP }
        assertEquals("Work", group.displayName)
        assertEquals(FolderRollup.userGroupId("Work"), group.bucketId)
        assertEquals(setOf("rt", "a", "c"), group.memberBucketIds.toSet())
        // "b" is the only Misc folder left, so the tree rule no longer forms a tree.
        assertTrue(result.topLevel.any { it.bucketId == "b" })
        assertNotNull(result.parentByChild["rt"])
    }

    @Test
    fun `user group persistence survives special characters`() {
        val groups = listOf(
            UserFolderGroup("Trips & 100% fun / \"2024\"", setOf("hidden:/storage/emulated/0/My Stuff/#1?", "12345")),
            UserFolderGroup("Z", setOf("9"))
        )
        val encoded = FolderRollup.serializeUserGroups(groups)
        val decoded = FolderRollup.parseUserGroups(encoded)
        assertEquals(groups.sortedBy { it.name.lowercase() }, decoded)
        assertTrue(FolderRollup.parseUserGroups(setOf("garbage", ":", "!!:??")).isEmpty())
    }

    @Test
    fun `sortFolders keeps pinned and favorites first`() {
        val sorted = MediaStoreRepository.sortFolders(
            listOf(
                folder("b", "B", "B/", modified = 10L),
                folder("a", "A", "A/", modified = 30L, pinned = true),
                folder("c", "C", "C/", modified = 20L)
            ),
            GallerySortOption.DATE_DESC
        )
        assertEquals(listOf("a", "c", "b"), sorted.map { it.bucketId })
    }
}
