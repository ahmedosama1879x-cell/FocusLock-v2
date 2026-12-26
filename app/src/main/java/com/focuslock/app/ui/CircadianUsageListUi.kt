package com.focuslock.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.focuslock.app.LiveAppUsageRow
import com.focuslock.app.ui.theme.TacticalTokens
import java.util.Locale

private val BehaviorItemShape = RoundedCornerShape(TacticalTokens.CardRadius)

@Composable
internal fun CircadianTopAppsList(
    apps: List<LiveAppUsageRow>,
    resetClock: String,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(BehaviorItemShape)
            .background(TacticalTokens.BgCanvas)
            .border(TacticalTokens.BorderWidth, TacticalTokens.BorderHairline, BehaviorItemShape)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            text = "LIVE USAGE SINCE $resetClock",
            color = TacticalTokens.TextMuted,
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            maxLines = 1
        )
        if (apps.isEmpty()) {
            Text(
                text = "No tracked distraction app activity since $resetClock.",
                color = TacticalTokens.TextSecondary,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        } else {
            apps.forEachIndexed { index, row ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${index + 1}. ${row.appLabel}",
                        color = TacticalTokens.TextPrimary,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(end = 8.dp)
                    )
                    Text(
                        text = row.formattedDuration,
                        color = TacticalTokens.AccentShield,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }
}

@Composable
internal fun BehaviorToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    lockedOn: Boolean,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(BehaviorItemShape)
            .background(TacticalTokens.BgElevated)
            .border(
                TacticalTokens.BorderWidth,
                if (lockedOn) TacticalTokens.AccentLocked.copy(alpha = 0.55f) else TacticalTokens.BorderHairline,
                BehaviorItemShape
            )
            .padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f).padding(end = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                color = if (lockedOn) TacticalTokens.AccentLocked else TacticalTokens.TextPrimary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                color = TacticalTokens.TextSecondary,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
        }
        Switch(checked = checked, enabled = enabled, onCheckedChange = onToggle)
    }
}

@Composable
internal fun TelemetryPill(label: String, modifier: Modifier) {
    Box(
        modifier
            .clip(BehaviorItemShape)
            .background(TacticalTokens.BgCanvas)
            .border(TacticalTokens.BorderWidth, TacticalTokens.BorderHairline, BehaviorItemShape)
            .padding(horizontal = 6.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = TacticalTokens.TextSecondary,
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            maxLines = 1,
            softWrap = false,
            textAlign = TextAlign.Center
        )
    }
}

internal fun formatMinuteOfDay(minuteOfDay: Int): String =
    String.format(Locale.US, "%02d:%02d", (minuteOfDay / 60).coerceIn(0, 23), (minuteOfDay % 60).coerceIn(0, 59))

internal fun formatHmsCountdown(remainingMs: Long): String {
    val totalSec = (remainingMs.coerceAtLeast(0L) + 999L) / 1_000L
    return String.format(Locale.US, "%02d:%02d:%02d", totalSec / 3_600L, (totalSec % 3_600L) / 60L, totalSec % 60L)
}
