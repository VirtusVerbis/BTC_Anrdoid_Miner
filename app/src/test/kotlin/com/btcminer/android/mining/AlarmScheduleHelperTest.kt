package com.btcminer.android.mining

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlarmScheduleHelperTest {

    @Test
    fun shouldUseExactScheduling_whenPreferFalse_neverExact() {
        assertFalse(AlarmScheduleHelper.shouldUseExactScheduling(preferExact = false, canScheduleExact = true))
        assertFalse(AlarmScheduleHelper.shouldUseExactScheduling(preferExact = false, canScheduleExact = false))
    }

    @Test
    fun shouldUseExactScheduling_whenPreferTrue_dependsOnPermission() {
        assertTrue(AlarmScheduleHelper.shouldUseExactScheduling(preferExact = true, canScheduleExact = true))
        assertFalse(AlarmScheduleHelper.shouldUseExactScheduling(preferExact = true, canScheduleExact = false))
    }
}