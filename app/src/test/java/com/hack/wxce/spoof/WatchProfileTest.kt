package com.hack.wxce.spoof

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchProfileTest {

    @Test
    fun defaultDeviceFingerprintAndFieldsAreConsistent() {
        val d = WatchProfile.device
        assertEquals("Xiaoxun", d.brand)
        assertEquals("Xiaoxun", d.manufacturer)
        assertEquals("XunWatch", d.model)
        assertEquals(30, d.sdkInt)
        assertEquals("11", d.release)
        assertTrue(d.buildId.isNotBlank())
        assertTrue(d.securityPatch.isNotBlank())
        assertEquals(
            "Xiaoxun/xunwatch/xunwatch:11/RP1A.200720.011/V1.7.5.20230816:user/release-keys",
            d.fingerprint,
        )
        assertFalse(d.fingerprint.contains("OS3."))
        assertFalse(d.fingerprint.contains("BP2A"))
    }

    @Test
    fun customDeviceRecomputesFingerprint() {
        val custom = WatchProfile.device.copy(
            brand = "XiaoMi",
            product = "watch",
            device = "watch",
            release = "10",
            buildId = "Q123",
            incremental = "V10.0",
        )
        assertEquals(
            "XiaoMi/watch/watch:10/Q123/V10.0:user/release-keys",
            custom.fingerprint,
        )
    }
}
