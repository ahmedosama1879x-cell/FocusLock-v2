package com.focuslock.app

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.focuslock.app.domain.shield.ChromeManagedPolicySpec
import com.focuslock.app.domain.shield.ExplicitLexiconMatcher
import com.focuslock.app.domain.shield.GoogleSearchAndPlayGuard
import java.net.URLDecoder

/**
 * M20.3c Explicit Search Block accessibility hot-path helpers delegated from
 * [ContentShieldManager.shouldBack] strictly when `LOCK_KEY_EXPLICIT_SEARCH` is ON.
 * Zero SharedPreferences / DPM IPC here; no deprecated node `recycle()`; bounded BFS only.
 * Gemini, NotebookLM, and Android Settings remain permanently whitelisted.
 */
internal object ContentShieldA11y {
    private const val PACKAGE_DEBOUNCE_MS = 200L
    private const val BFS_MAX_NODES = 64
    private const val BFS_MAX_DEPTH = 8
    private const val CHROME_URL_BAR = "com.android.chrome:id/url_bar"
    private const val GOOGLE_SEARCH = "google.com/search"

    private val WHITELISTED_PACKAGES: Set<String> = setOf(
        "com.android.settings",
        "com.google.android.apps.bard",
        "com.google.android.apps.notebooklm",
        "com.google.android.apps.labs.language.tailwind"
    )

    private val lock = Any()
    private val handler by lazy { Handler(Looper.getMainLooper()) }
    private val lastTextEvalMs = HashMap<String, Long>()
    private val lastContentEvalMs = HashMap<String, Long>()
    private val lastScannedText = HashMap<String, String>()
    private val pendingText = HashMap<String, String>()
    private val flushScheduled = HashSet<String>()

    fun evaluate(
        pkg: String,
        event: AccessibilityEvent,
        onDeferredBack: () -> Unit,
        root: () -> AccessibilityNodeInfo?
    ): Boolean {
        if (pkg in WHITELISTED_PACKAGES) return false
        val type = event.eventType
        if (type == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED) {
            if (pkg != ChromeManagedPolicySpec.CHROME_PACKAGE && pkg != GoogleSearchAndPlayGuard.GSA_PACKAGE) {
                return false
            }
            if (event.isPassword) return false
            return textChanged(pkg, event.text?.joinToString(" ").orEmpty(), onDeferredBack)
        }
        return when (pkg) {
            ChromeManagedPolicySpec.CHROME_PACKAGE ->
                type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED && chromeContentChanged(pkg, root)
            GoogleSearchAndPlayGuard.GSA_PACKAGE ->
                type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
                    GoogleSearchAndPlayGuard.classify(pkg, event.className?.toString()) !=
                    GoogleSearchAndPlayGuard.Action.NONE
            else -> false
        }
    }

    /** Leading edge when idle; otherwise evaluates latest text when 200ms debounce closes. */
    private fun textChanged(pkg: String, text: String, onMatch: () -> Unit): Boolean {
        val now = SystemClock.elapsedRealtime()
        synchronized(lock) {
            if (lastScannedText[pkg] == text) return false
            val last = lastTextEvalMs[pkg] ?: 0L
            if (now - last < PACKAGE_DEBOUNCE_MS) {
                pendingText[pkg] = text
                if (flushScheduled.add(pkg)) {
                    handler.postDelayed({ flush(pkg, onMatch) }, last + PACKAGE_DEBOUNCE_MS - now)
                }
                return false
            }
            lastTextEvalMs[pkg] = now
            lastScannedText[pkg] = text
            pendingText.remove(pkg)
        }
        return ExplicitLexiconMatcher.matches(text)
    }

    private fun flush(pkg: String, onMatch: () -> Unit) {
        val text = synchronized(lock) {
            flushScheduled.remove(pkg)
            lastTextEvalMs[pkg] = SystemClock.elapsedRealtime()
            val pending = pendingText.remove(pkg) ?: return
            if (lastScannedText[pkg] == pending) return
            lastScannedText[pkg] = pending
            pending
        }
        if (ExplicitLexiconMatcher.matches(text)) onMatch()
    }

    /** 200ms per-package debounced O(1) url_bar scan + last-scanned-text dedup + bounded search-box BFS. */
    private fun chromeContentChanged(pkg: String, root: () -> AccessibilityNodeInfo?): Boolean {
        val now = SystemClock.elapsedRealtime()
        synchronized(lock) {
            val last = lastContentEvalMs[pkg] ?: 0L
            if (now - last < PACKAGE_DEBOUNCE_MS) return false
            lastContentEvalMs[pkg] = now
        }
        val r = root() ?: return false
        val url = r.findAccessibilityNodeInfosByViewId(CHROME_URL_BAR).firstOrNull()?.text?.toString()
            ?: return false
        val contentKey = "$pkg:url:$url"
        synchronized(lock) {
            if (lastScannedText[pkg] == contentKey) return false
            lastScannedText[pkg] = contentKey
        }
        val decodedUrl = if (url.contains('%') || url.contains('+')) {
            runCatching { URLDecoder.decode(url, "UTF-8") }.getOrDefault(url)
        } else url
        if (ExplicitLexiconMatcher.matches(decodedUrl)) return true
        if (!url.contains(GOOGLE_SEARCH)) return false
        val q = GoogleSearchAndPlayGuard.extractGoogleSearchQuery(url)
        if (q != null && ExplicitLexiconMatcher.matches(q)) return true
        val box = firstSearchEditText(r) ?: return false
        return ExplicitLexiconMatcher.matches(box)
    }

    /** Bounded iterative BFS (maxNodes = 64, maxDepth = 8) for first non-password, non-url_bar EditText. */
    private fun firstSearchEditText(start: AccessibilityNodeInfo): String? {
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.add(start to 0)
        var visited = 0
        while (queue.isNotEmpty() && visited < BFS_MAX_NODES) {
            val (node, depth) = queue.removeFirst()
            visited++
            if (node.className?.toString() == "android.widget.EditText" &&
                !node.isPassword &&
                node.viewIdResourceName != CHROME_URL_BAR
            ) return node.text?.toString()
            if (depth >= BFS_MAX_DEPTH) continue
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it to depth + 1) }
            }
        }
        return null
    }
}
