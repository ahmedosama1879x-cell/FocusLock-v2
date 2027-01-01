package com.focuslock.app.domain

/**
 * Aggregated foreground duration for a single package since the `04:30 AM` logical-day boundary.
 */
data class CircadianAppUsageTotal(
    val packageName: String,
    val foregroundDurationMs: Long,
    val sessionCount: Int,
    val lastEventTimestampMs: Long
)

/**
 * Result of reconstructing live `UsageEvents` strictly from [logicalDayStartMs] to [evaluatedAtMs].
 */
data class CircadianUsageReport(
    val logicalDayStartMs: Long,
    val evaluatedAtMs: Long,
    val totalDistractionMs: Long,
    val topApps: List<CircadianAppUsageTotal>,
    val activeForegroundPackage: String?
)

/**
 * Pure-JVM `UsageEvents` session reconstructor anchored strictly at the `04:30 AM` circadian
 * logical-day boundary (zero `android.*` imports).
 *
 * Mirrors `android.app.usage.UsageEvents.Event` constants:
 * - Resume: `ACTIVITY_RESUMED` (1) / `MOVE_TO_FOREGROUND` (1)
 * - Pause/Close: `ACTIVITY_PAUSED` (2) / `MOVE_TO_BACKGROUND` (2), `ACTIVITY_STOPPED` (23),
 *   `SCREEN_NON_INTERACTIVE` (16), `KEYGUARD_SHOWN` (17), `DEVICE_SHUTDOWN` (26)
 */
object CircadianUsageEventsMath {

    const val ACTIVITY_RESUMED: Int = 1
    const val MOVE_TO_FOREGROUND: Int = 1
    const val ACTIVITY_PAUSED: Int = 2
    const val MOVE_TO_BACKGROUND: Int = 2
    const val SCREEN_INTERACTIVE: Int = 15
    const val SCREEN_NON_INTERACTIVE: Int = 16
    const val KEYGUARD_SHOWN: Int = 17
    const val KEYGUARD_HIDDEN: Int = 18
    const val ACTIVITY_STOPPED: Int = 23
    const val DEVICE_SHUTDOWN: Int = 26
    const val DEVICE_STARTUP: Int = 27

    private const val MILLIS_PER_MINUTE: Long = 60_000L

    /** System launchers, SystemUI, and FocusLock itself excluded from distraction totals. */
    val DEFAULT_EXCLUDED_PACKAGES: Set<String> = setOf(
        "com.focuslock.app",
        "com.focus.launcher",
        "com.sec.android.app.launcher",
        "com.sec.android.emergencylauncher",
        "com.android.launcher",
        "com.android.launcher3",
        "com.google.android.apps.nexuslauncher",
        "com.android.systemui",
        "android"
    )

    private class PackageAccumulator {
        var totalMs: Long = 0L
        var sessionCount: Int = 0
        var lastTimestampMs: Long = 0L
    }

    /**
     * Reconstructs exact per-package foreground durations from raw [events] starting strictly at
     * [logicalDayStartMs] through [nowMs].
     *
     * Guarantees:
     * - Events strictly before [logicalDayStartMs] or after [nowMs] are excluded.
     * - Out-of-order streams are stably ordered by timestamp.
     * - Duplicate or overlapping resume events for the same package never double-count time.
     * - Zero and negative intervals are ignored.
     * - Any currently active foreground session is clamped cleanly to [nowMs].
     * - Excluded launcher/system/FocusLock packages still close prior apps when focused and are
     *   reported via [CircadianUsageReport.activeForegroundPackage], but are omitted from
     *   [CircadianUsageReport.topApps] and [CircadianUsageReport.totalDistractionMs].
     */
    fun reconstructSinceBoundary(
        events: List<RawUsageEvent>,
        logicalDayStartMs: Long,
        nowMs: Long,
        excludedPackages: Set<String> = DEFAULT_EXCLUDED_PACKAGES,
        extraExcludedPackages: Set<String> = emptySet()
    ): CircadianUsageReport {
        if (nowMs <= logicalDayStartMs || events.isEmpty()) {
            return CircadianUsageReport(
                logicalDayStartMs = logicalDayStartMs,
                evaluatedAtMs = nowMs,
                totalDistractionMs = 0L,
                topApps = emptyList(),
                activeForegroundPackage = null
            )
        }

        val ordered = events
            .asSequence()
            .filter { it.timestampMs in logicalDayStartMs..nowMs }
            .sortedBy { it.timestampMs }
            .toList()

        if (ordered.isEmpty()) {
            return CircadianUsageReport(
                logicalDayStartMs = logicalDayStartMs,
                evaluatedAtMs = nowMs,
                totalDistractionMs = 0L,
                topApps = emptyList(),
                activeForegroundPackage = null
            )
        }

        val totals = LinkedHashMap<String, PackageAccumulator>()
        var screenInteractive = true
        var currentPkg: String? = null
        var currentStartMs = -1L
        val activeClasses = LinkedHashSet<String>()
        var prevEvent: RawUsageEvent? = null

        fun closeCurrent(atMs: Long) {
            val pkg = currentPkg ?: return
            val clampedEnd = atMs.coerceIn(logicalDayStartMs, nowMs)
            val delta = clampedEnd - currentStartMs
            if (currentStartMs >= logicalDayStartMs && delta > 0L) {
                val acc = totals.getOrPut(pkg) { PackageAccumulator() }
                acc.totalMs += delta
                acc.sessionCount += 1
                if (clampedEnd > acc.lastTimestampMs) {
                    acc.lastTimestampMs = clampedEnd
                }
            }
            currentPkg = null
            currentStartMs = -1L
            activeClasses.clear()
        }

        for (event in ordered) {
            if (event == prevEvent) continue
            prevEvent = event

            val ts = event.timestampMs
            val pkg = event.packageName.trim()
            val cls = event.className?.trim()?.takeIf { it.isNotEmpty() }

            when (event.eventType) {
                ACTIVITY_RESUMED -> {
                    if (!screenInteractive || pkg.isEmpty()) continue
                    if (currentPkg == pkg) {
                        if (cls != null) activeClasses.add(cls)
                    } else {
                        closeCurrent(ts)
                        currentPkg = pkg
                        currentStartMs = ts
                        activeClasses.clear()
                        if (cls != null) activeClasses.add(cls)
                    }
                }

                ACTIVITY_PAUSED,
                ACTIVITY_STOPPED -> {
                    if (currentPkg != pkg) continue
                    if (cls != null && activeClasses.isNotEmpty()) {
                        if (!activeClasses.remove(cls)) continue
                        if (activeClasses.isNotEmpty()) continue
                    }
                    closeCurrent(ts)
                }

                SCREEN_INTERACTIVE,
                KEYGUARD_HIDDEN -> {
                    screenInteractive = true
                }

                KEYGUARD_SHOWN -> {
                    closeCurrent(ts)
                }

                SCREEN_NON_INTERACTIVE,
                DEVICE_SHUTDOWN -> {
                    closeCurrent(ts)
                    screenInteractive = false
                }

                DEVICE_STARTUP -> {
                    currentPkg = null
                    currentStartMs = -1L
                    activeClasses.clear()
                    screenInteractive = true
                }
            }
        }

        val liveForegroundPkg = if (screenInteractive) currentPkg else null
        if (screenInteractive && currentPkg != null) {
            closeCurrent(nowMs)
        }

        val effectiveExcluded = if (extraExcludedPackages.isEmpty()) {
            excludedPackages
        } else {
            excludedPackages + extraExcludedPackages
        }

        val topApps = totals.entries
            .asSequence()
            .filter { (pkg, acc) -> pkg !in effectiveExcluded && acc.totalMs > 0L }
            .map { (pkg, acc) ->
                CircadianAppUsageTotal(
                    packageName = pkg,
                    foregroundDurationMs = acc.totalMs,
                    sessionCount = acc.sessionCount,
                    lastEventTimestampMs = acc.lastTimestampMs
                )
            }
            .sortedWith(
                compareByDescending<CircadianAppUsageTotal> { it.foregroundDurationMs }
                    .thenBy { it.packageName }
            )
            .toList()

        val totalDistractionMs = topApps.sumOf { it.foregroundDurationMs }
        return CircadianUsageReport(
            logicalDayStartMs = logicalDayStartMs,
            evaluatedAtMs = nowMs,
            totalDistractionMs = totalDistractionMs,
            topApps = topApps,
            activeForegroundPackage = liveForegroundPkg
        )
    }

    /**
     * Incrementally advances [previousPackage] across a short window of recent [events] so
     * 1-second Dark-Room ticks can resolve the live foreground package without rescanning the
     * entire day on every tick.
     */
    fun advanceForegroundPackage(
        previousPackage: String?,
        events: List<RawUsageEvent>,
        sinceMs: Long,
        nowMs: Long
    ): String? {
        if (nowMs < sinceMs) return previousPackage
        val ordered = events
            .asSequence()
            .filter { it.timestampMs in sinceMs..nowMs }
            .sortedBy { it.timestampMs }
            .toList()
        if (ordered.isEmpty()) return previousPackage

        var current = previousPackage?.trim()?.takeIf { it.isNotEmpty() }
        var screenInteractive = true
        for (event in ordered) {
            val pkg = event.packageName.trim()
            when (event.eventType) {
                ACTIVITY_RESUMED -> {
                    if (screenInteractive && pkg.isNotEmpty()) current = pkg
                }
                ACTIVITY_PAUSED,
                ACTIVITY_STOPPED -> {
                    if (current == pkg) current = null
                }
                SCREEN_INTERACTIVE,
                KEYGUARD_HIDDEN -> screenInteractive = true
                KEYGUARD_SHOWN -> current = null
                SCREEN_NON_INTERACTIVE,
                DEVICE_SHUTDOWN -> {
                    current = null
                    screenInteractive = false
                }
                DEVICE_STARTUP -> {
                    current = null
                    screenInteractive = true
                }
            }
        }
        return if (screenInteractive) current else null
    }

    /** Formats a duration strictly as `Xh Ym` (e.g. `0h 42m`, `2h 15m`). */
    fun formatHoursMinutes(durationMs: Long): String {
        val totalMinutes = durationMs.coerceAtLeast(0L) / MILLIS_PER_MINUTE
        val hours = totalMinutes / 60L
        val minutes = totalMinutes % 60L
        return "${hours}h ${minutes}m"
    }
}
