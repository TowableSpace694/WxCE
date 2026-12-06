package com.hack.wxce.msg

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuoteParsingTest {

    private val group = "12345@chatroom"
    private val placeholder = "无法显示此消息，你目前使用的微信版本暂时不支持此类型的消息"
    private val names = mapOf("wxid_fake_b" to "群友乙", "wxid_fake_a" to "群友甲")
    private val resolver: (String) -> String = { names[it] ?: it }

    private fun quoteXml(
        title: String = "这条是回复正文😘",
        referType: Int = 1,
        referContent: String = "被引用的那句话😳、",
        displayName: String = "群友乙",
    ) = """<?xml version="1.0"?>
<msg><appmsg appid="" sdkver="0"><title>$title</title><des /><type>57</type>
<appattach><cdnthumbaeskey /></appattach>
<refermsg><type>$referType</type><svrid>778899</svrid><fromusr>$group</fromusr>
<chatusr>wxid_fake_b</chatusr><displayname>$displayName</displayname>
<content>$referContent</content></refermsg></appmsg><fromusername>wxid_fake_a</fromusername></msg>"""

    @Test
    fun rawXmlQuoteFieldsParsed() {
        val q = parseQuoteXml("wxid_fake_a:\n" + quoteXml())!!
        assertEquals("这条是回复正文😘", q.title)
        assertEquals("群友乙", q.referDisplayName)
        assertEquals("被引用的那句话😳、", q.referContent)
        assertEquals(1, q.referType)
        assertEquals(778899L, q.referServerId)
    }

    @Test
    fun xmlEntitiesAndCdataDecoded() {
        val xml = quoteXml(title = "<![CDATA[a < b & c]]>", referContent = "x &amp; y &lt;3 &#128515;")
        val parsed = parseQuoteXml(xml)!!
        assertEquals("a < b & c", parsed.title)
        assertEquals("x & y <3 😃", quotedSummary(parsed.referType, parsed.referContent))
    }

    @Test
    fun nonTextQuotedContentSummarised() {
        assertEquals("[图片]", quotedSummary(3, "&lt;msg&gt;&lt;img aeskey=\"x\"/&gt;&lt;/msg&gt;"))
        assertEquals("[语音]", quotedSummary(34, ""))
        assertEquals("[视频]", quotedSummary(43, ""))
        assertEquals("[表情]", quotedSummary(47, ""))
        val link = "&lt;msg&gt;&lt;appmsg&gt;&lt;title&gt;一篇文章&lt;/title&gt;&lt;type&gt;5&lt;/type&gt;&lt;/appmsg&gt;&lt;/msg&gt;"
        assertEquals("一篇文章", quotedSummary(49, link))
        assertEquals("你好", quotedSummary(1, "wxid_fake_b:\n你好"))
        assertTrue(quotedSummary(1, "长".repeat(500)).length <= QUOTE_PREVIEW_MAX)
    }

    @Test
    fun nonQuoteAppMessagesAreNotQuotes() {
        val link = "<msg><appmsg><title>链接标题</title><type>5</type></appmsg></msg>"
        assertNull(parseQuoteXml(link))
    }

    @Test
    fun quotePreviewShowsReplyBody() {
        assertEquals("这条是回复正文😘", quotePreviewText("wxid_fake_a:\n" + quoteXml()))
        assertNull(quotePreviewText("<msg><appmsg><title>链接</title><type>5</type></appmsg></msg>"))
    }
}
