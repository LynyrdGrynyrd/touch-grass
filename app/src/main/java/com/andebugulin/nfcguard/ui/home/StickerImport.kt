package com.andebugulin.nfcguard.ui.home

import com.andebugulin.nfcguard.AppState
import com.andebugulin.nfcguard.Mode
import com.andebugulin.nfcguard.data.ConfigManager.ExportData

/** Compare stable mode IDs. Sticker names aren't unique and often survive a replacement. */
internal class StickerImport(private val current: AppState, private val backup: ExportData) {
    data class Change(val local: Mode, val file: Mode) {
        val linksChanged = local.effectiveNfcTagIds.toSet() != file.effectiveNfcTagIds.toSet()
        val limitsChanged = local.tagUnlockLimits != file.tagUnlockLimits
        val toggleChanged = local.tapToToggle != file.tapToToggle
    }

    private val localModes = current.modes.associateBy { it.id }
    val localTags = current.nfcTags.associateBy { it.id }
    val fileTags = backup.nfcTags.associateBy { it.id }
    val changes = backup.modes.mapNotNull { file ->
        val local = localModes[file.id] ?: return@mapNotNull null
        Change(local, file).takeIf { it.linksChanged || it.limitsChanged || it.toggleChanged ||
            local.effectiveNfcTagIds.any { id -> id in localTags && id !in fileTags }
        }
    }

    private fun Mode.references() = effectiveNfcTagIds + tagUnlockLimits.keys

    /** Produce a normal import. The same schedule and puck checks still run under the repository lock. */
    fun resolve(keepCurrent: Boolean): ExportData {
        if (!keepCurrent || changes.isEmpty()) return backup
        val retained = changes.associate { it.local.id to it.local }
        val modes = backup.modes.map { file ->
            val local = retained[file.id] ?: return@map file
            file.copy(
                nfcTagId = null,
                nfcTagIds = local.effectiveNfcTagIds,
                tagUnlockLimits = local.tagUnlockLimits,
                tapToToggle = local.tapToToggle
            )
        }
        // Remove old sticker records only if they belonged to replaced links and
        // no other restored mode needs them. Preserve unrelated spares.
        val required = modes.flatMap { it.references() }.toSet()
        val unused = changes.flatMap { it.file.references() }.toSet() - required
        val kept = retained.values.flatMap { it.references() }.toSet()
        val tags = backup.nfcTags.filterNot { it.id in unused || it.id in kept }
            .plus(current.nfcTags.filter { it.id in kept })
        return backup.copy(modes = modes, nfcTags = tags)
    }
}
