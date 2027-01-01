package com.focuslock.app.domain

enum class NotificationCategory {
    CALL,
    ALARM,
    EMERGENCY,
    NAVIGATION,
    MESSAGE,
    SOCIAL,
    PROMO,
    EMAIL,
    NEWS,
    OTHER
}

data class NotificationEvent(
    val packageName: String,
    val channelCategory: NotificationCategory,
    val isOngoing: Boolean,
    val isGroupSummary: Boolean,
    val postedAtMillis: Long,
    val title: String = ""
)

data class DigestConfig(
    val enabled: Boolean,
    val releaseSlotsMinutesOfDay: List<Int>,
    val maxSnoozeCapMinutes: Int = 240,
    val bypassPackages: Set<String> = emptySet()
)

data class NotificationDigestDecision(
    val action: NotificationDigestMath.Action,
    val snoozeDurationMillis: Long,
    val nextReleaseSlotMinuteOfDay: Int?,
    val reason: String
)

data class HeldPackageDigest(
    val packageName: String,
    val count: Int,
    val previewTitles: List<String>,
    val truncatedCount: Int,
    val latestPostedAtMillis: Long
)

/**
 * Pure JVM notification digest policy and summary math
 * (zero android.* dependencies).
 */
object NotificationDigestMath {

    enum class Action {
        ALLOW_IMMEDIATELY,
        SNOOZE_UNTIL_SLOT
    }

    const val FOCUSLOCK_PACKAGE: String = "com.focuslock.app"
    const val MIN_SNOOZE_MILLIS: Long = 60_000L
    const val MILLIS_PER_MINUTE: Long = 60_000L
    const val MINUTES_PER_DAY: Int = 1440
    const val MILLIS_PER_DAY: Long = MINUTES_PER_DAY.toLong() * MILLIS_PER_MINUTE
    const val DEFAULT_MAX_PREVIEW_TITLES: Int = 3

    val CRITICAL_CATEGORIES: Set<NotificationCategory> = setOf(
        NotificationCategory.CALL,
        NotificationCategory.ALARM,
        NotificationCategory.EMERGENCY,
        NotificationCategory.NAVIGATION
    )

    /**
     * Evaluates whether [event] should be allowed immediately or snoozed until the next
     * configured release slot in [config], using deterministic [zoneOffsetMinutes].
     */
    fun evaluate(
        event: NotificationEvent,
        config: DigestConfig,
        zoneOffsetMinutes: Int = 0
    ): NotificationDigestDecision {
        val normalizedPkg = event.packageName.trim()
        val normalizedBypass = config.bypassPackages
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()

        if (event.isOngoing) {
            return allowImmediately("Ongoing notification is exempt from digest snoozing.")
        }
        if (event.isGroupSummary) {
            return allowImmediately("Group summary notification is exempt from digest snoozing.")
        }
        if (event.channelCategory in CRITICAL_CATEGORIES) {
            return allowImmediately("Critical category ${event.channelCategory.name} bypasses digest.")
        }
        if (normalizedPkg == FOCUSLOCK_PACKAGE) {
            return allowImmediately("FocusLock own notifications always bypass digest.")
        }
        if (normalizedPkg in normalizedBypass) {
            return allowImmediately("Package '$normalizedPkg' is in bypassPackages allowlist.")
        }
        if (!config.enabled) {
            return allowImmediately("Notification digest is disabled.")
        }

        val sortedSlots = config.releaseSlotsMinutesOfDay
            .asSequence()
            .filter { it in 0 until MINUTES_PER_DAY }
            .distinct()
            .sorted()
            .toList()
        if (sortedSlots.isEmpty()) {
            return allowImmediately("No valid release slots configured.")
        }

        val localMillis = event.postedAtMillis + zoneOffsetMinutes.toLong() * MILLIS_PER_MINUTE
        val millisOfDay = Math.floorMod(localMillis, MILLIS_PER_DAY)

        val nextSlotToday = sortedSlots.firstOrNull { slotMinute ->
            slotMinute.toLong() * MILLIS_PER_MINUTE > millisOfDay
        }

        val targetSlotMinute: Int
        val rawSnoozeMillis: Long
        if (nextSlotToday != null) {
            targetSlotMinute = nextSlotToday
            rawSnoozeMillis = targetSlotMinute.toLong() * MILLIS_PER_MINUTE - millisOfDay
        } else {
            targetSlotMinute = sortedSlots.first()
            rawSnoozeMillis = (MILLIS_PER_DAY - millisOfDay) + targetSlotMinute.toLong() * MILLIS_PER_MINUTE
        }

        val maxCapMillis = maxOf(
            MIN_SNOOZE_MILLIS,
            config.maxSnoozeCapMinutes.toLong().coerceAtLeast(1L) * MILLIS_PER_MINUTE
        )
        val clampedSnoozeMillis = rawSnoozeMillis.coerceIn(MIN_SNOOZE_MILLIS, maxCapMillis)

        return NotificationDigestDecision(
            action = Action.SNOOZE_UNTIL_SLOT,
            snoozeDurationMillis = clampedSnoozeMillis,
            nextReleaseSlotMinuteOfDay = targetSlotMinute,
            reason = "Snoozed until release slot $targetSlotMinute."
        )
    }

    /**
     * Groups held notifications by normalized package name, sorts descending by count then
     * alphabetically by package name, and caps preview titles per package cleanly.
     */
    fun summarizeHeldNotifications(
        events: List<NotificationEvent>,
        maxPreviewTitlesPerPackage: Int = DEFAULT_MAX_PREVIEW_TITLES
    ): List<HeldPackageDigest> {
        if (events.isEmpty()) return emptyList()
        val previewCap = maxPreviewTitlesPerPackage.coerceAtLeast(0)

        return events
            .asSequence()
            .mapNotNull { ev ->
                val pkg = ev.packageName.trim()
                if (pkg.isEmpty()) null else pkg to ev
            }
            .groupBy({ it.first }, { it.second })
            .entries
            .map { (pkg, groupEvents) ->
                val ordered = groupEvents.sortedWith(
                    compareByDescending<NotificationEvent> { it.postedAtMillis }
                        .thenBy { it.title.trim() }
                )
                val previewTitles = ordered
                    .asSequence()
                    .map { it.title.trim() }
                    .filter { it.isNotEmpty() }
                    .take(previewCap)
                    .toList()
                val truncatedCount = (ordered.size - previewTitles.size).coerceAtLeast(0)
                val latestPosted = ordered.maxOf { it.postedAtMillis }

                HeldPackageDigest(
                    packageName = pkg,
                    count = ordered.size,
                    previewTitles = previewTitles,
                    truncatedCount = truncatedCount,
                    latestPostedAtMillis = latestPosted
                )
            }
            .sortedWith(
                compareByDescending<HeldPackageDigest> { it.count }
                    .thenBy { it.packageName }
            )
    }

    private fun allowImmediately(reason: String): NotificationDigestDecision =
        NotificationDigestDecision(
            action = Action.ALLOW_IMMEDIATELY,
            snoozeDurationMillis = 0L,
            nextReleaseSlotMinuteOfDay = null,
            reason = reason
        )
}
