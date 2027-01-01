package com.focuslock.app

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.focuslock.app.domain.shield.ArabicRasmMatcher
import com.focuslock.app.domain.shield.ChromeManagedPolicySpec
import com.focuslock.app.domain.shield.GoogleSearchAndPlayGuard

/**
 * M20.3b Explicit Search Block accessibility hot-path helpers delegated from
 * [ContentShieldManager.shouldBack] strictly when `LOCK_KEY_EXPLICIT_SEARCH` is ON.
 * Zero SharedPreferences / DPM IPC here; no deprecated node `recycle()`; bounded BFS only.
 * Gemini and NotebookLM remain whitelisted; zero Play Store logic.
 */
internal object ContentShieldA11y {
    private const val TEXT_DEBOUNCE_MS = 250L
    private const val CHROME_THROTTLE_MS = 300L
    private const val BFS_MAX_NODES = 64
    private const val BFS_MAX_DEPTH = 8
    private const val CHROME_URL_BAR = "com.android.chrome:id/url_bar"
    private const val GOOGLE_SEARCH = "google.com/search"

    private val lock = Any()
    private val handler by lazy { Handler(Looper.getMainLooper()) }
    private val lastTextEvalMs = HashMap<String, Long>()
    private val pendingText = HashMap<String, String>()
    private val flushScheduled = HashSet<String>()

    @Volatile private var lastChromeEvalMs = 0L
    @Volatile private var lastChromeUrl: String? = null

    fun evaluate(
        pkg: String,
        event: AccessibilityEvent,
        onDeferredBack: () -> Unit,
        root: () -> AccessibilityNodeInfo?
    ): Boolean {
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
                type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED && chromeSearchPage(root)
            GoogleSearchAndPlayGuard.GSA_PACKAGE ->
                type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
                    GoogleSearchAndPlayGuard.classify(pkg, event.className?.toString()) !=
                    GoogleSearchAndPlayGuard.Action.NONE
            else -> false
        }
    }

    /** Leading edge when idle; otherwise evaluates latest text when debounce closes. */
    private fun textChanged(pkg: String, text: String, onMatch: () -> Unit): Boolean {
        val now = SystemClock.elapsedRealtime()
        synchronized(lock) {
            val last = lastTextEvalMs[pkg] ?: 0L
            if (now - last < TEXT_DEBOUNCE_MS) {
                pendingText[pkg] = text
                if (flushScheduled.add(pkg)) {
                    handler.postDelayed({ flush(pkg, onMatch) }, last + TEXT_DEBOUNCE_MS - now)
                }
                return false
            }
            lastTextEvalMs[pkg] = now
            pendingText.remove(pkg)
        }
        return ArabicRasmMatcher.matches(text)
    }

    private fun flush(pkg: String, onMatch: () -> Unit) {
        val text = synchronized(lock) {
            flushScheduled.remove(pkg)
            lastTextEvalMs[pkg] = SystemClock.elapsedRealtime()
            pendingText.remove(pkg)
        } ?: return
        if (ArabicRasmMatcher.matches(text)) onMatch()
    }

    /** O(1) url_bar read; BFS of in-page search box only when url_bar changed to google.com/search. */
    private fun chromeSearchPage(root: () -> AccessibilityNodeInfo?): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now - lastChromeEvalMs < CHROME_THROTTLE_MS) return false
        lastChromeEvalMs = now
        val r = root() ?: return false
        val url = r.findAccessibilityNodeInfosByViewId(CHROME_URL_BAR).firstOrNull()?.text?.toString()
            ?: return false
        if (url == lastChromeUrl) return false
        lastChromeUrl = url
        if (!url.contains(GOOGLE_SEARCH)) return false
        val q = GoogleSearchAndPlayGuard.extractGoogleSearchQuery(url)
        if (q != null && ArabicRasmMatcher.matches(q)) return true
        val box = firstSearchEditText(r) ?: return false
        return ArabicRasmMatcher.matches(box)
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
