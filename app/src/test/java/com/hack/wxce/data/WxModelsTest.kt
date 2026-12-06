package com.hack.wxce.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class WxModelsTest {

    @Test
    fun emptyConversationProducesEmptyPreviewAndEmptyTime() {
        assertEquals("", summarizeBody(0, ""))
        assertEquals("", summarizeBody(0, "   "))
        assertEquals("", summarizeBody(1, ""))
        assertEquals("", formatConvTime(0L))
        assertEquals("", formatConvTime(100L))
        assertEquals("", formatMsgTime(0L))
        assertEquals("", formatChatTimeDivider(0L))
    }

    @Test
    fun chatTimeDividerGroupsFiveMinuteIntervals() {
        val base = 1_760_000_000L
        assertTrue(shouldShowChatTimeDivider(null, base))
        assertFalse(shouldShowChatTimeDivider(base, base + 60L))
        assertFalse(shouldShowChatTimeDivider(base, base + 299L))
        assertTrue(shouldShowChatTimeDivider(base, base + 300L))
        assertFalse(shouldShowChatTimeDivider(base, 0L))
    }

    @Test
    fun chatTimeDividerFormatsTodayAndYesterday() {
        val nowCal = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 5, 16, 47, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val todayMsg = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 5, 9, 5, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val yesterdayMsg = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 4, 21, 30, 0)
            set(Calendar.MILLISECOND, 0)
        }
        assertEquals("09:05", formatChatTimeDivider(todayMsg.timeInMillis / 1000L, nowCal.timeInMillis))
        assertEquals("昨天 21:30", formatChatTimeDivider(yesterdayMsg.timeInMillis / 1000L, nowCal.timeInMillis))
    }
}
