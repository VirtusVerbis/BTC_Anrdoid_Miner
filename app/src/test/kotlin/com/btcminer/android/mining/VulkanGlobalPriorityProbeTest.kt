package com.btcminer.android.mining

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VulkanGlobalPriorityProbeTest {

    @Test
    fun parse_probeString() {
        val p = VulkanGlobalPriorityProbe.parse("ext=1;high=1;allowed=LOW,HIGH;active=HIGH")
        assertTrue(p.extensionPresent)
        assertTrue(p.highAllowed)
        assertEquals("LOW,HIGH", p.allowedLevelsLabel)
        assertEquals("HIGH", p.activeLevelLabel)
    }

    @Test
    fun parse_null_isInert() {
        val p = VulkanGlobalPriorityProbe.parse(null)
        assertFalse(p.extensionPresent)
        assertEquals("none", p.activeLevelLabel)
    }
}