package com.focuslock.app.domain

/**
 * Pure JVM representation of a single Android `UsageEvents.Event`
 * record, decoupled from Android SDK classes for deterministic unit testing.
 */
data class RawUsageEvent(
    val timestampMs: Long,
    val eventType: Int,
    val packageName: String,
    val className: String? = null
)

/**
 * Reconstructed foreground session split into actively engaged time and passive idle time.
 *
 * Invariant: `activeEngagedMs + passiveIdleMs == (endedAtMs - startedAtMs)`.
 */
data class UsageSession(
    val packageName: String,
    val className: String?,
    val startedAtMs: Long,
    val endedAtMs: Long,
    val activeEngagedMs: Long,
    val passiveIdleMs: Long,
    val isClosedByScreenOrLock: Boolean
)

/**
 * Per-package aggregate across reconstructed [UsageSession] records.
 */
data class AppUsageSummary(
    val packageName: String,
    val activeEngagedMs: Long,
    val passiveIdleMs: Long,
    val sessionCount: Int,
    val longestActiveMs: Long
)

/**
 * Configuration for [UsageSessionReconstructor.reconstruct].
 *
 * @property idleSplitThresholdMs Stretch without a [UsageSessionReconstructor.USER_INTERACTION]
 * event after which open session time is classified into [UsageSession.passiveIdleMs]
 * rather than [UsageSession.activeEngagedMs] (default: 3 minutes).
 */
data class ReconstructConfig(
    val idleSplitThresholdMs: Long = 3L * 60L * 1_000L
)

/**
 * Pure Kotlin dual-bucket session reconstructor for Android UsageStats event streams.
 *
 * Zero Android SDK imports: all event type constants mirror `android.app.usage.UsageEvents.Event`.
 */
object UsageSessionReconstructor {

    const val ACTIVITY_RESUMED = 1
    const val ACTIVITY_PAUSED = 2
    const val USER_INTERACTION = 7
    const val SCREEN_INTERACTIVE = 15
    const val SCREEN_NON_INTERACTIVE = 16
    const val KEYGUARD_SHOWN = 17
    const val KEYGUARD_HIDDEN = 18
    const val ACTIVITY_STOPPED = 23
    const val DEVICE_SHUTDOWN = 26
    const val DEVICE_STARTUP = 27

    private data class ActivityKey(
        val packageName: String,
        val className: String?
    )

    private class OpenSession(
        val packageName: String,
        val className: String?,
        val startedAtMs: Long,
        private val idleSplitThresholdMs: Long
    ) {
        private var cursorMs: Long = startedAtMs
        var activeEngagedMs: Long = 0L
            private set
        var passiveIdleMs: Long = 0L
            private set

        fun recordInteraction(timestampMs: Long) {
            advanceTo(timestampMs)
        }

        fun close(endedAtMs: Long, closedByScreenOrLock: Boolean): UsageSession? {
            if (endedAtMs <= startedAtMs) return null
            advanceTo(endedAtMs)
            return UsageSession(
                packageName = packageName,
                className = className,
                startedAtMs = startedAtMs,
                endedAtMs = endedAtMs,
                activeEngagedMs = activeEngagedMs,
                passiveIdleMs = passiveIdleMs,
                isClosedByScreenOrLock = closedByScreenOrLock
            )
        }

        private fun advanceTo(timestampMs: Long) {
            if (timestampMs <= cursorMs) return
            val delta = timestampMs - cursorMs
            val activeDelta = minOf(delta, idleSplitThresholdMs)
            val passiveDelta = delta - activeDelta
            activeEngagedMs += activeDelta
            passiveIdleMs += passiveDelta
            cursorMs = timestampMs
        }
    }

    /**
     * Reconstructs foreground [UsageSession] records from raw UsageEvents up to [windowEndMs].
     */
    fun reconstruct(
        events: List<RawUsageEvent>,
        windowEndMs: Long,
        config: ReconstructConfig = ReconstructConfig()
    ): List<UsageSession> {
        if (events.isEmpty()) return emptyList()

        val thresholdMs = config.idleSplitThresholdMs.coerceAtLeast(0L)
        val sortedEvents = events
            .asSequence()
            .filter { it.timestampMs <= windowEndMs }
            .sortedBy { it.timestampMs }
            .toList()

        if (sortedEvents.isEmpty()) return emptyList()

        val completed = mutableListOf<UsageSession>()
        val openSessions = LinkedHashMap<ActivityKey, OpenSession>()

        var screenInteractive = true
        var keyguardShown = false
        var prevEvent: RawUsageEvent? = null

        fun closeAllOpen(atMs: Long, closedByScreenOrLock: Boolean) {
            if (openSessions.isEmpty()) return
            for (session in openSessions.values) {
                session.close(atMs, closedByScreenOrLock)?.let { completed.add(it) }
            }
            openSessions.clear()
        }

        fun closeActivity(packageName: String, className: String?, atMs: Long) {
            if (openSessions.isEmpty()) return
            val exactKey = ActivityKey(packageName, className)
            val exact = openSessions.remove(exactKey)
            if (exact != null) {
                exact.close(atMs, closedByScreenOrLock = false)?.let { completed.add(it) }
                return
            }
            if (className == null) {
                val matchingKeys = openSessions.keys.filter { it.packageName == packageName }
                for (key in matchingKeys) {
                    openSessions.remove(key)
                        ?.close(atMs, closedByScreenOrLock = false)
                        ?.let { completed.add(it) }
                }
            }
        }

        for (event in sortedEvents) {
            if (event == prevEvent) continue
            prevEvent = event

            when (event.eventType) {
                ACTIVITY_RESUMED -> {
                    if (!screenInteractive || keyguardShown) continue
                    if (event.packageName.isBlank()) continue
                    val key = ActivityKey(event.packageName, event.className)
                    if (!openSessions.containsKey(key)) {
                        openSessions[key] = OpenSession(
                            packageName = event.packageName,
                            className = event.className,
                            startedAtMs = event.timestampMs,
                            idleSplitThresholdMs = thresholdMs
                        )
                    }
                }

                ACTIVITY_PAUSED,
                ACTIVITY_STOPPED -> {
                    closeActivity(event.packageName, event.className, event.timestampMs)
                }

                USER_INTERACTION -> {
                    if (!screenInteractive || keyguardShown) continue
                    for ((key, session) in openSessions) {
                        if (key.packageName == event.packageName &&
                            (event.className == null || key.className == event.className)
                        ) {
                            session.recordInteraction(event.timestampMs)
                        }
                    }
                }

                SCREEN_INTERACTIVE -> {
                    screenInteractive = true
                }

                SCREEN_NON_INTERACTIVE -> {
                    screenInteractive = false
                    closeAllOpen(event.timestampMs, closedByScreenOrLock = true)
                }

                KEYGUARD_SHOWN -> {
                    keyguardShown = true
                    closeAllOpen(event.timestampMs, closedByScreenOrLock = true)
                }

                KEYGUARD_HIDDEN -> {
                    keyguardShown = false
                }

                DEVICE_SHUTDOWN -> {
                    screenInteractive = false
                    closeAllOpen(event.timestampMs, closedByScreenOrLock = true)
                }

                DEVICE_STARTUP -> {
                    openSessions.clear()
                    screenInteractive = true
                    keyguardShown = false
                }
            }
        }

        if (screenInteractive && !keyguardShown && openSessions.isNotEmpty()) {
            closeAllOpen(windowEndMs, closedByScreenOrLock = false)
        } else {
            openSessions.clear()
        }

        return completed
    }

    /**
     * Aggregates reconstructed [UsageSession] records per package, sorted deterministically
     * by active engaged time descending, then passive idle time descending, then package name.
     */
    fun summarizeByPackage(sessions: List<UsageSession>): List<AppUsageSummary> {
        if (sessions.isEmpty()) return emptyList()

        return sessions
            .groupBy { it.packageName }
            .map { (pkg, pkgSessions) ->
                var totalActive = 0L
                var totalPassive = 0L
                var longestActive = 0L
                for (session in pkgSessions) {
                    totalActive += session.activeEngagedMs
                    totalPassive += session.passiveIdleMs
                    if (session.activeEngagedMs > longestActive) {
                        longestActive = session.activeEngagedMs
                    }
                }
                AppUsageSummary(
                    packageName = pkg,
                    activeEngagedMs = totalActive,
                    passiveIdleMs = totalPassive,
                    sessionCount = pkgSessions.size,
                    longestActiveMs = longestActive
                )
            }
            .sortedWith(
                compareByDescending<AppUsageSummary> { it.activeEngagedMs }
                    .thenByDescending { it.passiveIdleMs }
                    .thenBy { it.packageName }
            )
    }
}
