package com.hack.wxce.notify

import android.accessibilityservice.AccessibilityService
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class WechatUiProbeService : AccessibilityService() {

    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault())

    override fun onServiceConnected() {
        Log.i(TAG, "connected")
        dumpTo("service-connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg != TARGET_PACKAGE) return

        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        ) return

        val now = System.currentTimeMillis()
        if (now - lastDump < MIN_INTERVAL_MS) return
        lastDump = now

        dumpTo("event-${event.eventType}")
    }

    override fun onInterrupt() {
        Log.w(TAG, "interrupted")
    }

    private fun dumpTo(reason: String) {
        val root = rootInActiveWindow ?: run {
            Log.w(TAG, "[$reason] root=null")
            return
        }
        val sb = StringBuilder()
        sb.appendLine("===== ${fmt.format(Date())}  $reason  pkg=${root.packageName} =====")
        walk(root, 0, sb)

        val text = sb.toString()
        Log.i(TAG, text)

        runCatching {
            val dir = File(filesDir, "uiprobe").apply { if (!exists()) mkdirs() }
            File(dir, "wechat_ui.log").appendText(text)
        }
    }

    private fun walk(node: AccessibilityNodeInfo?, depth: Int, sb: StringBuilder) {
        if (node == null || depth > MAX_DEPTH) return
        val cls = node.className?.toString()?.substringAfterLast('.') ?: "?"
        val text = node.text?.toString()?.takeIf { it.isNotBlank() }
        val desc = node.contentDescription?.toString()?.takeIf { it.isNotBlank() }

        if (text != null || desc != null) {
            sb.append("  ".repeat(depth))
            sb.append(cls)
            if (text != null) sb.append(" text=").append(text.replace("\n", "\\n"))
            if (desc != null) sb.append(" desc=").append(desc.replace("\n", "\\n"))
            sb.appendLine()
        }

        for (i in 0 until node.childCount) {
            walk(node.getChild(i), depth + 1, sb)
        }
    }

    companion object {
        private const val TAG = "WechatUiProbe"
        const val TARGET_PACKAGE = "com.tencent.mm"
        private const val MAX_DEPTH = 40
        private const val MIN_INTERVAL_MS = 800L

        @Volatile
        private var lastDump = 0L
    }
}
