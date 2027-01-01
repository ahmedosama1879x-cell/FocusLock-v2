package com.focuslock.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.focuslock.app.domain.DurationInputMath
import com.focuslock.app.ui.theme.TacticalTokens

private val DurationFieldShape = RoundedCornerShape(TacticalTokens.CardRadius)

/**
 * Compact numeric `HH : MM` duration input row for timers. Syncs with preset chips, adapts
 * 2- or 3-digit hours to [maxDurationMs], enforces `[minDurationMs, maxDurationMs]` + optional
 * upward-only [lockedFloorMs], and shows inline validation when out of range.
 * Null [actionLabel] emits valid edits live; non-null (e.g. `"SET"`/`"↑ EXTEND"`) commits on tap.
 */
@Composable
internal fun CustomDurationInputRow(
    label: String,
    durationMs: Long,
    minDurationMs: Long,
    maxDurationMs: Long,
    onApplyDurationMs: (Long) -> Unit,
    lockedFloorMs: Long? = null,
    actionLabel: String? = null,
    enabled: Boolean = true,
    accent: Color = TacticalTokens.AccentShield,
    modifier: Modifier = Modifier
) {
    val maxHourDigits = remember(maxDurationMs) { DurationInputMath.maxHourDigits(maxDurationMs) }
    val hourText = remember { mutableStateOf(DurationInputMath.formatHourPart(durationMs)) }
    val minuteText = remember { mutableStateOf(DurationInputMath.formatMinutePart(durationMs)) }
    val lastSyncedMs = remember { mutableLongStateOf(durationMs) }
    val dirtyState = remember { mutableStateOf(false) }

    LaunchedEffect(durationMs) {
        if (durationMs != lastSyncedMs.longValue) {
            hourText.value = DurationInputMath.formatHourPart(durationMs)
            minuteText.value = DurationInputMath.formatMinutePart(durationMs)
            lastSyncedMs.longValue = durationMs
            dirtyState.value = false
        }
    }

    val evaluation = remember(hourText.value, minuteText.value, minDurationMs, maxDurationMs, lockedFloorMs) {
        DurationInputMath.evaluateCustomDuration(hourText.value, minuteText.value, minDurationMs, maxDurationMs, lockedFloorMs)
    }

    fun handleEdit(nextHours: String, nextMinutes: String) {
        hourText.value = nextHours; minuteText.value = nextMinutes; dirtyState.value = true
        if (actionLabel == null) {
            val eval = DurationInputMath.evaluateCustomDuration(nextHours, nextMinutes, minDurationMs, maxDurationMs, lockedFloorMs)
            val parsed = eval.parsedMs
            if (eval.isValid && parsed != null && parsed != lastSyncedMs.longValue) {
                lastSyncedMs.longValue = parsed
                onApplyDurationMs(parsed)
            }
        }
    }

    val canCommit = enabled && evaluation.isValid && evaluation.parsedMs != null &&
        (lockedFloorMs != null || evaluation.parsedMs != durationMs)

    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        CustomDurationFieldsRow(
            label = label, hourText = hourText.value, minuteText = minuteText.value,
            maxHourDigits = maxHourDigits, actionLabel = actionLabel, enabled = enabled,
            canCommitAction = canCommit, isLockedMode = lockedFloorMs != null, accent = accent,
            onHourChange = { raw -> handleEdit(raw.filter { it.isDigit() }.take(maxHourDigits), minuteText.value) },
            onMinuteChange = { raw -> handleEdit(hourText.value, raw.filter { it.isDigit() }.take(2)) },
            onFocusLost = {
                if (actionLabel == null && evaluation.isValid && evaluation.parsedMs != null) {
                    hourText.value = DurationInputMath.formatHourPart(evaluation.parsedMs)
                    minuteText.value = DurationInputMath.formatMinutePart(evaluation.parsedMs)
                }
            },
            onCommitAction = {
                val targetMs = evaluation.parsedMs ?: return@CustomDurationFieldsRow
                dirtyState.value = false
                onApplyDurationMs(targetMs)
            }
        )
        if (dirtyState.value && !evaluation.isValid && evaluation.errorMessage != null) {
            Text(evaluation.errorMessage, color = TacticalTokens.AccentLocked, fontSize = 10.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun CustomDurationFieldsRow(
    label: String, hourText: String, minuteText: String, maxHourDigits: Int,
    actionLabel: String?, enabled: Boolean, canCommitAction: Boolean,
    isLockedMode: Boolean, accent: Color, onHourChange: (String) -> Unit,
    onMinuteChange: (String) -> Unit, onFocusLost: () -> Unit, onCommitAction: () -> Unit
) {
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Text(
            text = label, color = if (enabled) TacticalTokens.TextSecondary else TacticalTokens.TextMuted,
            fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
        )
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
            DurationPartField(
                value = hourText, placeholder = if (maxHourDigits >= 3) "HHH" else "HH",
                width = if (maxHourDigits >= 3) 66.dp else 56.dp, enabled = enabled, accent = accent,
                onValueChange = onHourChange, onFocusLost = onFocusLost
            )
            Text(":", color = if (enabled) TacticalTokens.TextPrimary else TacticalTokens.TextMuted, fontSize = 14.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
            DurationPartField(
                value = minuteText, placeholder = "MM", width = 56.dp, enabled = enabled, accent = accent,
                onValueChange = onMinuteChange, onFocusLost = onFocusLost
            )
            if (actionLabel != null) {
                DurationActionChip(actionLabel, canCommitAction, if (isLockedMode) TacticalTokens.AccentReady else accent, onCommitAction)
            }
        }
    }
}

@Composable
private fun DurationActionChip(text: String, enabled: Boolean, accent: Color, onClick: () -> Unit) {
    Box(
        modifier = Modifier.heightIn(min = 48.dp).clip(DurationFieldShape)
            .background(if (enabled) accent.copy(alpha = 0.16f) else TacticalTokens.BgSurface)
            .border(TacticalTokens.BorderWidth, if (enabled) accent else TacticalTokens.BorderHairline, DurationFieldShape)
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text, color = if (enabled) accent else TacticalTokens.TextMuted, fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1)
    }
}

@Composable
private fun DurationPartField(
    value: String, placeholder: String, width: Dp, enabled: Boolean,
    accent: Color, onValueChange: (String) -> Unit, onFocusLost: () -> Unit
) {
    val wasFocused = remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value, onValueChange = onValueChange, enabled = enabled, singleLine = true,
        shape = DurationFieldShape, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        textStyle = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, textAlign = TextAlign.Center),
        placeholder = { Text(placeholder, fontSize = 10.sp, fontFamily = FontFamily.Monospace, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()) },
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = accent, unfocusedBorderColor = TacticalTokens.BorderStrong,
            disabledBorderColor = TacticalTokens.BorderHairline, focusedTextColor = TacticalTokens.TextPrimary,
            unfocusedTextColor = TacticalTokens.TextPrimary, disabledTextColor = TacticalTokens.TextMuted,
            focusedContainerColor = TacticalTokens.BgCanvas, unfocusedContainerColor = TacticalTokens.BgCanvas,
            disabledContainerColor = TacticalTokens.BgSurface
        ),
        modifier = Modifier.width(width).onFocusChanged { state ->
            if (wasFocused.value && !state.isFocused) onFocusLost()
            wasFocused.value = state.isFocused
        }
    )
}
