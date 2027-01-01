package com.kurogane.dividend.ui.screens

import com.kurogane.dividend.data.DvmBackupKind
import org.junit.Assert.*
import org.junit.Test

class BackupFileSelectionTest {
    @Test fun secureBundleMustBeTheOnlySelectedFile() {
        assertTrue(isSecureBackupSelection(listOf(true)))
        assertFalse(isSecureBackupSelection(listOf(false)))
        assertFalse(isSecureBackupSelection(listOf(false, false)))
        for (selection in listOf(listOf(true, false), listOf(false, true), listOf(true, true), emptyList(), listOf(false, false, false))) {
            assertThrows(IllegalArgumentException::class.java) { isSecureBackupSelection(selection) }
        }
    }
    @Test fun legacyKindsCannotBeDuplicated() {
        validateLegacyBackupKinds(listOf(DvmBackupKind.STOCKS))
        validateLegacyBackupKinds(listOf(DvmBackupKind.DIVIEW_EXTRAS))
        validateLegacyBackupKinds(listOf(DvmBackupKind.STOCKS, DvmBackupKind.DIVIEW_EXTRAS))
        assertThrows(IllegalArgumentException::class.java) { validateLegacyBackupKinds(listOf(DvmBackupKind.STOCKS, DvmBackupKind.STOCKS)) }
        assertThrows(IllegalArgumentException::class.java) { validateLegacyBackupKinds(listOf(DvmBackupKind.DIVIEW_EXTRAS, DvmBackupKind.DIVIEW_EXTRAS)) }
    }
}
