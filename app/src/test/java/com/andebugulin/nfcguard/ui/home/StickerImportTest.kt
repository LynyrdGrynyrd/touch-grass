package com.andebugulin.nfcguard.ui.home

import com.andebugulin.nfcguard.AppState
import com.andebugulin.nfcguard.data.ConfigManager
import com.andebugulin.nfcguard.data.ConfigManager.ExportData
import com.andebugulin.nfcguard.testing.mode
import com.andebugulin.nfcguard.testing.tag
import org.junit.Assert.*
import org.junit.Test

class StickerImportTest {
    private val new = tag("aa", "Desk")
    private val old = tag("bb", "Desk")
    private val here = mode("study", "Work", tagIds = listOf(new.id)).copy(tapToToggle = true)
    private val local = AppState(modes = listOf(here), nfcTags = listOf(new))
    private val file = mode("study", "Study", apps = listOf("news"), tagIds = listOf(old.id))
    private val backup = ExportData(modes = listOf(file), nfcTags = listOf(old), schedules = emptyList())

    @Test fun matchingModeUsesLocalToggleAndLinksEvenWithIdenticalStickerLabels() {
        val preview = StickerImport(local, backup)
        assertTrue(preview.changes.single().linksChanged)
        assertTrue(preview.changes.single().toggleChanged)
        assertSame(backup, preview.resolve(false))
        val result = preview.resolve(true)
        assertEquals(listOf(new), result.nfcTags)
        assertEquals(file.copy(nfcTagIds = listOf(new.id), tapToToggle = true), result.modes.single())
    }

    @Test fun preserveUnrelatedSparesAndStickersStillNeededByImportedModes() {
        val spare = tag("cc", "Spare")
        val extra = file.copy(id = "other")
        val result = StickerImport(local, backup.copy(
            modes = listOf(file, extra), nfcTags = listOf(old, spare)
        )).resolve(true)
        assertEquals(setOf(new, old, spare), result.nfcTags.toSet())
        assertEquals(extra, result.modes.last())
    }

    @Test fun matchingLinkWithChangedBreakLimitRetainsPermanentOverrideOverWildcard() {
        val limited = file.copy(tagUnlockLimits = mapOf("ANY" to 2L, old.id to null))
        val preview = StickerImport(AppState(modes = listOf(limited), nfcTags = listOf(old)), backup)
        assertFalse(preview.changes.single().linksChanged)
        assertTrue(preview.changes.single().limitsChanged)
        assertEquals(limited.tagUnlockLimits, preview.resolve(true).modes.single().tagUnlockLimits)
    }

    @Test fun unrelatedModeWithSameNameCannotInheritLocalLinks() {
        val renamed = backup.copy(modes = listOf(file.copy(id = "elsewhere", name = here.name)))
        val preview = StickerImport(local, renamed)
        assertTrue(preview.changes.isEmpty())
        assertSame(renamed, preview.resolve(true))
    }

    @Test fun noConflictForReorderedTagsAndNoDuplicateRegistrationForRetainedFileTags() {
        val both = file.copy(nfcTagIds = listOf(old.id, new.id))
        val two = local.copy(nfcTags = listOf(old, new), modes = listOf(both))
        val reordered = backup.copy(
            modes = listOf(both.copy(nfcTagIds = both.nfcTagIds.reversed())),
            nfcTags = two.nfcTags
        )
        assertTrue(StickerImport(two, reordered).changes.isEmpty())
        val retained = StickerImport(local, reordered).resolve(true)
        assertEquals(listOf(new), retained.nfcTags)
        assertTrue(ConfigManager.validStructure(retained))
    }
}
