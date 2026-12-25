package com.focuslock.app.ui

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.focuslock.app.domain.AkrasiaRuleMath
import com.focuslock.app.domain.AppTier
import com.focuslock.app.domain.BingeVelocityConfig
import com.focuslock.app.domain.BingeVelocityMath
import com.focuslock.app.domain.EmergencyOverrideState
import com.focuslock.app.domain.PendingRuleChange
import com.focuslock.app.domain.RuleChange
import com.focuslock.app.domain.RuleChangeOutcome
import com.focuslock.app.domain.UsageQuotaMath
import com.focuslock.app.ui.components.PixelBoltSprite
import com.focuslock.app.ui.components.PixelLockSprite
import com.focuslock.app.ui.components.PixelShieldSprite
import com.focuslock.app.ui.components.TacticalCard
import com.focuslock.app.ui.theme.HudMood
import com.focuslock.app.ui.theme.TacticalTokens
import java.time.ZonedDateTime
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private const val BEHAVIOR_DE_PREFS = "focuslock_behavior_guard_de"
private const val KEY_PENDING_QUEUE_JSON = "akrasia_pending_queue_v1"
private const val KEY_OVERRIDE_BOOT_COUNT = "override_boot_count_v1"
private const val KEY_OVERRIDE_ELAPSED_MS = "override_elapsed_ms_v1"
private const val KEY_OVERRIDE_WALL_MS = "override_wall_ms_v1"
private const val KEY_OVERRIDE_WINDOW_MS = "override_window_ms_v1"
private val BehaviorShape = RoundedCornerShape(TacticalTokens.CardRadius)

/**
 * Tactical Pixel HUD Behavior Guard section displaying the 7-day Akrasia Horizon queue,
 * 1-per-7-day Emergency Override token availability, 04:30 Circadian Reset countdown,
 * and Binge-Velocity Circuit Breaker thresholds.
 */
@Composable
fun BehaviorGuardSection(context: Context, modifier: Modifier = Modifier) {
    val appContext = remember(context) { context.applicationContext }
    val nowWallMsState = remember { mutableLongStateOf(System.currentTimeMillis()) }
    val nowElapsedMsState = remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }

    LaunchedEffect(Unit) {
        while (true) {
            nowWallMsState.longValue = System.currentTimeMillis()
            nowElapsedMsState.longValue = SystemClock.elapsedRealtime()
            delay(1_000L)
        }
    }

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        AkrasiaHorizonCard(appContext = appContext, nowWallMs = nowWallMsState.longValue, nowElapsedMs = nowElapsedMsState.longValue)
        CircadianBingeCard(nowWallMs = nowWallMsState.longValue)
    }
}

@Composable
private fun AkrasiaHorizonCard(appContext: Context, nowWallMs: Long, nowElapsedMs: Long) {
    val scope = rememberCoroutineScope()
    val pendingState = remember { mutableStateOf<List<PendingRuleChange>>(emptyList()) }
    val overrideState = remember { mutableStateOf<EmergencyOverrideState?>(null) }
    val noticeState = remember { mutableStateOf<String?>(null) }
    val bootCount = remember(appContext) { readBootCountSafe(appContext) }

    LaunchedEffect(appContext) {
        val (loadedPending, loadedOverride) = withContext(Dispatchers.IO) {
            val promoted = AkrasiaRuleMath.promoteDueChanges(loadPendingQueue(appContext), System.currentTimeMillis())
            if (promoted.promoted.isNotEmpty()) savePendingQueue(appContext, promoted.remaining)
            promoted.remaining to loadOverrideState(appContext)
        }
        pendingState.value = loadedPending
        overrideState.value = loadedOverride
    }

    LaunchedEffect(pendingState.value, nowWallMs) {
        if (pendingState.value.isEmpty()) return@LaunchedEffect
        val promotion = AkrasiaRuleMath.promoteDueChanges(pendingState.value, nowWallMs)
        if (promotion.promoted.isNotEmpty()) {
            pendingState.value = promotion.remaining
            noticeState.value = "${promotion.promoted.size} pending loosening change(s) matured."
            withContext(Dispatchers.IO) { savePendingQueue(appContext, promotion.remaining) }
        }
    }

    val pending = pendingState.value
    val overrideRemMs = AkrasiaRuleMath.overrideCooldownRemainingMs(overrideState.value, bootCount, nowElapsedMs, nowWallMs)
    val overrideAvailable = AkrasiaRuleMath.canUseEmergencyOverride(overrideState.value, bootCount, nowElapsedMs, nowWallMs)
    val hasPending = pending.isNotEmpty()
    val mood = if (hasPending) HudMood.RESET else HudMood.FOCUS
    val accent = com.focuslock.app.ui.theme.LocalTacticalPalette.current.accentFor(mood)
    val overrideBadgeColor = if (overrideAvailable) TacticalTokens.AccentReady else TacticalTokens.AccentReset
    val overrideBadgeText = if (overrideAvailable) "OVERRIDE 1/7D READY" else "OVERRIDE ${formatCompactDaysCountdown(overrideRemMs)}"

    TacticalCard(mood = mood, containerColor = TacticalTokens.BgSurface, borderColor = if (hasPending) accent.copy(alpha = 0.55f) else TacticalTokens.BorderHairline, contentPadding = PaddingValues(TacticalTokens.CardPadding)) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(TacticalTokens.CompactGap)) {
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Row(Modifier.weight(1f), Arrangement.spacedBy(TacticalTokens.CompactGap), Alignment.CenterVertically) {
                    if (hasPending) PixelLockSprite(accent, Modifier.size(16.dp)) else PixelShieldSprite(accent, Modifier.size(16.dp))
                    Text("AKRASIA HORIZON", color = TacticalTokens.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                BehaviorBadge(overrideBadgeText, overrideBadgeColor)
            }
            Text("Tightening applies instantly · Loosening waits 7d (${AkrasiaRuleMath.MAX_OVERRIDES_PER_WINDOW} override / 7d).", color = TacticalTokens.TextSecondary, fontSize = 10.sp, fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis)

            if (pending.isEmpty()) {
                Row(Modifier.fillMaxWidth().clip(BehaviorShape).background(TacticalTokens.BgElevated).border(TacticalTokens.BorderWidth, TacticalTokens.BorderHairline, BehaviorShape).padding(horizontal = 10.dp, vertical = 8.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                    Text("NO PENDING LOOSENING · RULES HELD", color = TacticalTokens.AccentReady, fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Text("7D QUEUE", color = TacticalTokens.TextMuted, fontSize = 9.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, modifier = Modifier.padding(start = 6.dp))
                }
                Box(
                    modifier = Modifier.fillMaxWidth().heightIn(min = TacticalTokens.MinTouchTarget).clip(BehaviorShape).background(accent.copy(alpha = 0.14f)).border(TacticalTokens.BorderWidth, accent, BehaviorShape)
                        .clickable {
                            val now = System.currentTimeMillis()
                            val decision = AkrasiaRuleMath.evaluateChange("strict_loosen_$now", RuleChange.StrictModeChange(true, false), now)
                            if (decision.outcome == RuleChangeOutcome.PENDING_LOOSEN && decision.pendingChange != null) {
                                val next = pendingState.value + decision.pendingChange
                                pendingState.value = next
                                noticeState.value = "Queued 7-day loosening. Cancel anytime to stay locked in."
                                scope.launch(Dispatchers.IO) { savePendingQueue(appContext, next) }
                            }
                        }.padding(horizontal = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text("QUEUE STRICT LOOSENING (7D DELAY)", color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1)
                }
            } else {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    pending.forEach { entry ->
                        val remMs = (entry.effectiveAtWallMs - nowWallMs).coerceAtLeast(0L)
                        Column(Modifier.fillMaxWidth().clip(BehaviorShape).background(TacticalTokens.AccentReset.copy(alpha = 0.10f)).border(TacticalTokens.BorderWidth, TacticalTokens.AccentReset.copy(alpha = 0.55f), BehaviorShape).padding(horizontal = 10.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                                Text(describeRuleChange(entry.change), color = TacticalTokens.TextPrimary, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                Text(formatCompactDaysCountdown(remMs), color = TacticalTokens.AccentReset, fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, modifier = Modifier.padding(start = 8.dp))
                            }
                            Box(
                                modifier = Modifier.fillMaxWidth().heightIn(min = TacticalTokens.MinTouchTarget).clip(BehaviorShape).background(TacticalTokens.AccentReady.copy(alpha = 0.16f)).border(TacticalTokens.BorderWidth, TacticalTokens.AccentReady, BehaviorShape)
                                    .clickable {
                                        val next = AkrasiaRuleMath.cancelPending(pendingState.value, entry.changeId)
                                        pendingState.value = next
                                        noticeState.value = "Loosening canceled — rule remains strict."
                                        scope.launch(Dispatchers.IO) { savePendingQueue(appContext, next) }
                                    }.padding(horizontal = 10.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text("CANCEL LOOSENING", color = TacticalTokens.AccentReady, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1)
                            }
                        }
                    }
                }
            }
            noticeState.value?.let { msg -> Text(msg, color = TacticalTokens.AccentReady, fontSize = 10.sp, fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        }
    }
}

@Composable
private fun CircadianBingeCard(nowWallMs: Long) {
    val zoneOffsetMinutes = remember(nowWallMs / 60_000L) { ZonedDateTime.now().offset.totalSeconds / 60 }
    val window = remember(nowWallMs, zoneOffsetMinutes) { UsageQuotaMath.circadianDayWindow(nowWallMs, zoneOffsetMinutes, UsageQuotaMath.DEFAULT_CIRCADIAN_RESET_MINUTE_OF_DAY) }
    val bingeConfig = remember { BingeVelocityConfig() }
    val decision = remember(nowWallMs, bingeConfig) { BingeVelocityMath.evaluate(emptyList(), nowWallMs, bingeConfig) }
    val resetClock = formatMinuteOfDay(window.effectiveResetMinuteOfDay)
    val windowMin = (bingeConfig.windowMs / BingeVelocityMath.MILLIS_PER_MINUTE).coerceAtLeast(1L)
    val cooldownMin = (bingeConfig.cooldownMs / BingeVelocityMath.MILLIS_PER_MINUTE).coerceAtLeast(1L)
    val mood = if (decision.triggered) HudMood.LOCKED else HudMood.READY
    val accent = TacticalTokens.accentFor(mood)

    TacticalCard(mood = mood, containerColor = TacticalTokens.BgSurface, borderColor = TacticalTokens.BorderHairline, contentPadding = PaddingValues(TacticalTokens.CardPadding)) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(TacticalTokens.CompactGap)) {
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Row(Modifier.weight(1f), Arrangement.spacedBy(TacticalTokens.CompactGap), Alignment.CenterVertically) {
                    PixelBoltSprite(accent, Modifier.size(16.dp))
                    Text("CIRCADIAN & BINGE BREAKER", color = TacticalTokens.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                BehaviorBadge("RESET $resetClock", accent)
            }
            Column(Modifier.fillMaxWidth().clip(BehaviorShape).background(TacticalTokens.BgElevated).border(TacticalTokens.BorderWidth, TacticalTokens.BorderHairline, BehaviorShape).padding(horizontal = 10.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                    Text("LOGICAL DAY ${window.logicalDayKey}", color = TacticalTokens.TextSecondary, fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1)
                    Text(formatHmsCountdown(window.remainingUntilResetMs), color = accent, fontSize = 16.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1)
                }
                Text("Daily quotas roll at $resetClock local — midnight never resets quota early.", color = TacticalTokens.TextMuted, fontSize = 10.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Column(Modifier.fillMaxWidth().clip(BehaviorShape).background(TacticalTokens.BgElevated).border(TacticalTokens.BorderWidth, TacticalTokens.BorderHairline, BehaviorShape).padding(horizontal = 10.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("BINGE BREAKER: ${bingeConfig.maxShortUnlocks} unlocks / ${bingeConfig.maxRapidSwitches} rapid switches in ${windowMin}m -> ${cooldownMin}m cooldown + grayscale", color = TacticalTokens.TextPrimary, fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TelemetryPill("UNLOCKS ${decision.unlockCount}/${bingeConfig.maxShortUnlocks}", Modifier.weight(1f))
                    TelemetryPill("SWITCH ${decision.switchCount}/${bingeConfig.maxRapidSwitches}", Modifier.weight(1f))
                    TelemetryPill("RED ${decision.redAttemptCount}/${bingeConfig.maxRedAttempts}", Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun BehaviorBadge(text: String, accent: Color) {
    Box(Modifier.padding(start = 6.dp).clip(BehaviorShape).background(accent.copy(alpha = 0.14f)).border(TacticalTokens.BorderWidth, accent.copy(alpha = 0.6f), BehaviorShape).padding(horizontal = 6.dp, vertical = 3.dp), contentAlignment = Alignment.Center) {
        Text(text, color = accent, fontSize = 9.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun TelemetryPill(label: String, modifier: Modifier) {
    Box(modifier.clip(BehaviorShape).background(TacticalTokens.BgCanvas).border(TacticalTokens.BorderWidth, TacticalTokens.BorderHairline, BehaviorShape).padding(horizontal = 6.dp, vertical = 4.dp), contentAlignment = Alignment.Center) {
        Text(label, color = TacticalTokens.TextSecondary, fontSize = 9.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1, softWrap = false, textAlign = TextAlign.Center)
    }
}

private fun describeRuleChange(change: RuleChange): String = when (change) {
    is RuleChange.StrictModeChange -> if (change.proposedEnabled) "Strict Mode ON" else "Strict Mode OFF"
    is RuleChange.AppTierChange -> "${change.packageName}: ${change.currentTier.name} -> ${change.proposedTier.name}"
    is RuleChange.QuotaLimitChange -> "${change.packageName}: quota +${(change.proposedLimitMs - change.currentLimitMs) / 60_000L}m"
    is RuleChange.LockWindowChange -> "${change.ruleId}: ${change.currentDurationMinutes}m -> ${change.proposedDurationMinutes}m"
}

private fun formatMinuteOfDay(minuteOfDay: Int): String =
    String.format(Locale.US, "%02d:%02d", (minuteOfDay / 60).coerceIn(0, 23), (minuteOfDay % 60).coerceIn(0, 59))

private fun formatHmsCountdown(remainingMs: Long): String {
    val totalSec = (remainingMs.coerceAtLeast(0L) + 999L) / 1_000L
    return String.format(Locale.US, "%02d:%02d:%02d", totalSec / 3_600L, (totalSec % 3_600L) / 60L, totalSec % 60L)
}

private fun formatCompactDaysCountdown(remainingMs: Long): String {
    val totalSec = (remainingMs.coerceAtLeast(0L) + 999L) / 1_000L
    val days = totalSec / 86_400L; val hours = (totalSec % 86_400L) / 3_600L; val mins = (totalSec % 3_600L) / 60L; val secs = totalSec % 60L
    return if (days > 0L) String.format(Locale.US, "%dd %02dh %02dm", days, hours, mins) else String.format(Locale.US, "%02d:%02d:%02d", hours, mins, secs)
}

private fun readBootCountSafe(appContext: Context): Int = runCatching {
    Settings.Global.getInt(appContext.contentResolver, Settings.Global.BOOT_COUNT, AkrasiaRuleMath.BOOT_COUNT_UNSET)
}.getOrDefault(AkrasiaRuleMath.BOOT_COUNT_UNSET)

private fun behaviorPrefs(appContext: Context): SharedPreferences =
    appContext.createDeviceProtectedStorageContext().getSharedPreferences(BEHAVIOR_DE_PREFS, Context.MODE_PRIVATE)

private fun loadOverrideState(appContext: Context): EmergencyOverrideState? {
    val p = behaviorPrefs(appContext)
    val wall = p.getLong(KEY_OVERRIDE_WALL_MS, 0L); val elapsed = p.getLong(KEY_OVERRIDE_ELAPSED_MS, 0L)
    if (wall <= 0L && elapsed <= 0L) return null
    return EmergencyOverrideState(p.getInt(KEY_OVERRIDE_BOOT_COUNT, AkrasiaRuleMath.BOOT_COUNT_UNSET), elapsed, wall, p.getLong(KEY_OVERRIDE_WINDOW_MS, AkrasiaRuleMath.OVERRIDE_WINDOW_MS))
}

private fun loadPendingQueue(appContext: Context): List<PendingRuleChange> = runCatching {
    val raw = behaviorPrefs(appContext).getString(KEY_PENDING_QUEUE_JSON, null) ?: return emptyList()
    val arr = JSONArray(raw); val out = ArrayList<PendingRuleChange>(arr.length())
    for (i in 0 until arr.length()) {
        val o = arr.optJSONObject(i) ?: continue
        val change: RuleChange = when (o.optString("type")) {
            "strict" -> RuleChange.StrictModeChange(o.optBoolean("cur", true), o.optBoolean("prop", false))
            "tier" -> RuleChange.AppTierChange(o.optString("pkg", "app"), AppTier.valueOf(o.optString("cur", "BLOCKED")), AppTier.valueOf(o.optString("prop", "OPEN")))
            "quota" -> RuleChange.QuotaLimitChange(o.optString("pkg", "app"), o.optLong("cur", 0L), o.optLong("prop", 0L))
            "window" -> RuleChange.LockWindowChange(o.optString("rid", "rule"), o.optInt("cur", 60), o.optInt("prop", 30))
            else -> continue
        }
        val id = o.optString("id").takeIf { it.isNotBlank() } ?: continue
        out.add(PendingRuleChange(id, change, o.optLong("req", 0L), o.optLong("eff", 0L)))
    }
    out
}.getOrDefault(emptyList())

private fun savePendingQueue(appContext: Context, items: List<PendingRuleChange>) {
    val arr = JSONArray()
    items.forEach { item ->
        val o = JSONObject().put("id", item.changeId).put("req", item.requestedAtWallMs).put("eff", item.effectiveAtWallMs)
        when (val c = item.change) {
            is RuleChange.StrictModeChange -> o.put("type", "strict").put("cur", c.currentEnabled).put("prop", c.proposedEnabled)
            is RuleChange.AppTierChange -> o.put("type", "tier").put("pkg", c.packageName).put("cur", c.currentTier.name).put("prop", c.proposedTier.name)
            is RuleChange.QuotaLimitChange -> o.put("type", "quota").put("pkg", c.packageName).put("cur", c.currentLimitMs).put("prop", c.proposedLimitMs)
            is RuleChange.LockWindowChange -> o.put("type", "window").put("rid", c.ruleId).put("cur", c.currentDurationMinutes).put("prop", c.proposedDurationMinutes)
        }
        arr.put(o)
    }
    behaviorPrefs(appContext).edit().putString(KEY_PENDING_QUEUE_JSON, arr.toString()).commit()
}
