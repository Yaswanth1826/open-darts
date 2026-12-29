package com.opendarts.ui.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonalParityTest {
    private val reference = FloatArray(8400 * 9)
    private fun changed(column: Int, delta: Float) = reference.copyOf().apply {
        for (i in column until size step 9) this[i] += delta
    }

    @Test fun smallDifferencesDoNotDisableAcceleration() {
        val test = changed(0, .15f)
        test[3] = Float.POSITIVE_INFINITY // unused box height
        test[4] = .02f
        val result = PersonalParity.compare(reference, test)
        assertTrue(result.accepted)
        assertEquals(.075, result.meanXY, .0001)
    }

    @Test fun divergentBackgroundOnAnEmptyBoardRejectsTheGpu() {
        assertFalse(PersonalParity.compare(reference, changed(1, 3f)).accepted)
    }

    @Test fun oneGrossTipOrCalibrationErrorAlsoRejectsTheGpu() {
        for (column in 4..8) {
            val test = reference.copyOf()
            test[test.size - 9 + column] = .55f
            assertFalse(PersonalParity.compare(reference, test).accepted)
        }
    }

    @Test fun nonFiniteOrWrongSizeIsNotEvidenceOfAgreement() {
        assertFalse(PersonalParity.compare(reference, changed(0, Float.NaN)).accepted)
        assertFalse(PersonalParity.compare(reference, changed(5, Float.NaN)).accepted)
        assertFalse(PersonalParity.compare(reference, FloatArray(9)).accepted)
    }
}
