package com.kurogane.dividend.ui.screens

import org.junit.Assert.*
import org.junit.Test

class StockDetailValuesTest {
    @Test fun parsesNonNegativeAmountsOnly() {
        assertEquals(1234.5, " 1,234.5 ".toNullableEditableAmount()!!, 0.0)
        assertEquals(0.0, "0".toNullableEditableAmount()!!, 0.0)
        listOf("", " ", "-1", "NaN", "Infinity", "abc").forEach {
            assertNull(it.toNullableEditableAmount())
        }
    }

    @Test fun editsUseOneDecimalHalfUpAndDistinguishMissingFromZero() {
        assertEquals("12.4", 12.35.toEditableAmount())
        assertEquals("12", 12.0.toEditableAmount())
        assertEquals("", Double.NaN.toEditableAmount())
        assertTrue(sameEditableAmount(12.35, 12.4))
        assertFalse(sameEditableAmount(12.34, 12.35))
        assertFalse(isEditableValueModified("", null))
        assertTrue(isEditableValueModified("", 0.0))
        assertTrue(isEditableValueModified("bad", null))
    }

    @Test fun analysisBandClampsOutsideValuesAndHandlesEmptyRanges() {
        assertEquals("下端に近い位置", positionWithinBand(-1.0, 0.0, 10.0))
        assertEquals("中央付近", positionWithinBand(5.0, 0.0, 10.0))
        assertEquals("上端に近い位置", positionWithinBand(11.0, 0.0, 10.0))
        assertEquals("中央", positionWithinBand(1.0, 1.0, 1.0))
    }
}
