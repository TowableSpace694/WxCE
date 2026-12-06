package com.hack.wxce.spoof

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IlinkStoreTest {

    @Test
    fun parseCamelCaseJson() {
        val raw = """
            {
              "productId": 1024,
              "keyVersion": 2,
              "deviceSn": "SN-TEST-001",
              "deviceSignature": "MEUCIQDxAbCdEfGhIjKlMnOpQrStUvWxYz=="
            }
        """.trimIndent()
        val cred = IlinkStore.parseText(raw)
        assertNotNull(cred)
        assertEquals(1024, cred!!.productId)
        assertEquals(2, cred.keyVersion)
        assertEquals("SN-TEST-001", cred.deviceSn)
        assertEquals("MEUCIQDxAbCdEfGhIjKlMnOpQrStUvWxYz==", cred.signature)
        assertTrue(cred.isComplete())
    }

    @Test
    fun parseSnakeCaseJsonAndQuotedNumbers() {
        val raw = """{"ilink_product_id":"2048","ilink_key_version":"3","ilink_device_id":"DEV998877","ilink_device_signature":"SIG+/ABC=123=="}"""
        val cred = IlinkStore.parseText(raw)
        assertNotNull(cred)
        assertEquals(2048, cred!!.productId)
        assertEquals(3, cred.keyVersion)
        assertEquals("DEV998877", cred.deviceSn)
        assertEquals("SIG+/ABC=123==", cred.signature)
    }

    @Test
    fun parseSettingsGlobalKeyValueLines() {
        val raw = """
            ilink_product_id=4096
            ilink_key_version=1
            ilink_device_id=WATCH_SN_XYZ
            ilink_device_signature=MEQCIAaa+bbb/ccc==
        """.trimIndent()
        val cred = IlinkStore.parseText(raw)
        assertNotNull(cred)
        assertEquals(4096, cred!!.productId)
        assertEquals(1, cred.keyVersion)
        assertEquals("WATCH_SN_XYZ", cred.deviceSn)
        assertEquals("MEQCIAaa+bbb/ccc==", cred.signature)
    }

    @Test
    fun rejectIncompleteOrZeroValues() {
        assertNull(IlinkStore.parseText(""))
        assertNull(
            IlinkStore.parseText("""{"productId":0,"keyVersion":1,"deviceSn":"SN","deviceSignature":"SIG"}"""),
        )
        assertNull(
            IlinkStore.parseText("""{"productId":100,"keyVersion":0,"deviceSn":"SN","deviceSignature":"SIG"}"""),
        )
        assertNull(
            IlinkStore.parseText("""{"productId":100,"keyVersion":1,"deviceSn":"SN","deviceSignature":""}"""),
        )
        assertFalse(IlinkStore.Credential(0, "SN", "SIG", 1).isComplete())
        assertFalse(IlinkStore.Credential(100, "SN", "SIG", 0).isComplete())
        assertFalse(IlinkStore.Credential(100, "", "SIG", 1).isComplete())
    }

    @Test
    fun maskedSignatureFormat() {
        assertEquals("****", IlinkStore.Credential(1, "sn", "12345678", 1).maskedSignature())
        assertEquals("ABCD...WXYZ", IlinkStore.Credential(1, "sn", "ABCD12345WXYZ", 1).maskedSignature())
    }
}
