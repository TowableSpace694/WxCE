package com.hack.wxce.notify

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

data class NotifyEvent(
    val time: Long,
    val title: String,
    val text: String,
    val isQuote: Boolean,
    val quotedSummary: String = "",
    val replyText: String = "",
    val raw: String = "",
) {
    override fun toString(): String =
        if (isQuote) "[引用] $title：$quotedSummary ← $replyText"
        else "$title：$text"
}

object QuoteParser {

    private val QUOTE_PATTERNS = listOf(
        Regex("""^(?:引用)\s*(.*?)的\s*消息[：:]\s*(.*)$""", RegexOption.DOT_MATCHES_ALL),
        Regex("""^引用\s*(.*?)[：:]\s*(.*)$""", RegexOption.DOT_MATCHES_ALL),
    )

    fun parse(
        title: String,
        text: String,
        bigText: String,
        lines: String,
        postTime: Long,
    ): NotifyEvent {
        val candidates = listOf(bigText, text, lines)
            .filter { it.isNotBlank() }
            .distinct()
        val groupPrefix = Regex("""^[^:：\n]{1,32}[:：]\s*(?=引用)""")

        for (content in candidates) {
            val variants = listOf(
                content,
                content.replaceFirst(groupPrefix, ""),
            ).distinct()
            for (variant in variants) {
                for (p in QUOTE_PATTERNS) {
                    val m = p.find(variant) ?: continue
                    val quotedSummary = m.groupValues[1].trim()
                    val replyText = m.groupValues[2].trim()
                    if (quotedSummary.isEmpty() || replyText.isEmpty()) continue
                    return NotifyEvent(
                        time = postTime,
                        title = title,
                        text = content,
                        isQuote = true,
                        quotedSummary = quotedSummary,
                        replyText = replyText,
                        raw = content,
                    )
                }
            }
        }
        val content = candidates.firstOrNull().orEmpty()
        return NotifyEvent(
            time = postTime, title = title, text = content,
            isQuote = false, raw = content,
        )
    }
}

object NotificationLog {
    private const val MAX = 200
    val events = CopyOnWriteArrayList<NotifyEvent>()

    fun add(event: NotifyEvent) {
        events.add(0, event)
        while (events.size > MAX) events.removeAt(events.size - 1)
    }

    fun add(text: String) {
        add(NotifyEvent(time = System.currentTimeMillis(), title = "系统", text = text, isQuote = false))
    }

    fun format(): String {
        val fmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
        return events.take(60).joinToString("\n") { e ->
            "${fmt.format(Date(e.time))} $e"
        }
    }
}
