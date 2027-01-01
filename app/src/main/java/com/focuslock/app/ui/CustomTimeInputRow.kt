package com.focuslock.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.focuslock.app.domain.AppGroupMath
import com.focuslock.app.ui.theme.TacticalTokens

private val TimeFieldShape = RoundedCornerShape(TacticalTokens.CardRadius)

/**
 * Shared direct numeric `HH : MM` time input row (1-minute precision, `00:00`–`23:59`).
 * Syncs cleanly on preset changes, avoids cursor fighting while clearing/retyping, and honors [enabled].
 */
@Composable
internal fun CustomTimeInputRow(
    label: String,
    minuteOfDay: Int,
    onMinuteOfDayChange: (Int) -> Unit,
    enabled: Boolean = true,
    accent: Color = TacticalTokens.AccentShield,
    modifier: Modifier = Modifier
) {
    val safeMinute = minuteOfDay.coerceIn(AppGroupMath.MIN_MINUTE_OF_DAY, AppGroupMath.MAX_MINUTE_OF_DAY)
    val hourText = remember { mutableStateOf(AppGroupMath.formatHour(safeMinute)) }
    val minuteText = remember { mutableStateOf(AppGroupMath.formatMinute(safeMinute)) }
    val lastEmitted = remember { mutableIntStateOf(safeMinute) }

    LaunchedEffect(safeMinute) {
        if (safeMinute != lastEmitted.intValue) {
            hourText.value = AppGroupMath.formatHour(safeMinute)
            minuteText.value = AppGroupMath.formatMinute(safeMinute)
            lastEmitted.intValue = safeMinute
        }
    }

    fun emitIfValid(h: String, m: String) {
        val next = AppGroupMath.parseCustomTime(h, m, safeMinute)
        lastEmitted.intValue = next
        onMinuteOfDayChange(next)
    }

    Row(modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Text(
            text = label,
            color = if (enabled) TacticalTokens.TextSecondary else TacticalTokens.TextMuted,
            fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            NumericTimePartField(
                value = hourText.value, placeholder = "HH", enabled = enabled, accent = accent,
                onValueChange = { raw ->
                    val digits = raw.filter { it.isDigit() }.take(2)
                    hourText.value = digits
                    if (digits.isNotEmpty()) emitIfValid(digits, minuteText.value)
                },
                onFocusLost = {
                    val resolved = AppGroupMath.parseCustomTime(hourText.value, minuteText.value, safeMinute)
                    hourText.value = AppGroupMath.formatHour(resolved)
                    if (resolved != safeMinute) { lastEmitted.intValue = resolved; onMinuteOfDayChange(resolved) }
                }
            )
            Text(
                text = ":",
                color = if (enabled) TacticalTokens.TextPrimary else TacticalTokens.TextMuted,
                fontSize = 14.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace
            )
            NumericTimePartField(
                value = minuteText.value, placeholder = "MM", enabled = enabled, accent = accent,
                onValueChange = { raw ->
                    val digits = raw.filter { it.isDigit() }.take(2)
                    minuteText.value = digits
                    if (digits.isNotEmpty()) emitIfValid(hourText.value, digits)
                },
                onFocusLost = {
                    val resolved = AppGroupMath.parseCustomTime(hourText.value, minuteText.value, safeMinute)
                    minuteText.value = AppGroupMath.formatMinute(resolved)
                    if (resolved != safeMinute) { lastEmitted.intValue = resolved; onMinuteOfDayChange(resolved) }
                }
            )
        }
    }
}

@Composable
private fun NumericTimePartField(
    value: String,
    placeholder: String,
    enabled: Boolean,
    accent: Color,
    onValueChange: (String) -> Unit,
    onFocusLost: () -> Unit
) {
    val wasFocused = remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value, onValueChange = onValueChange, enabled = enabled, singleLine = true,
        shape = TimeFieldShape, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        textStyle = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, textAlign = TextAlign.Center),
        placeholder = { Text(placeholder, fontSize = 11.sp, fontFamily = FontFamily.Monospace, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()) },
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = accent, unfocusedBorderColor = TacticalTokens.BorderStrong,
            disabledBorderColor = TacticalTokens.BorderHairline, focusedTextColor = TacticalTokens.TextPrimary,
            unfocusedTextColor = TacticalTokens.TextPrimary, disabledTextColor = TacticalTokens.TextMuted,
            focusedContainerColor = TacticalTokens.BgCanvas, unfocusedContainerColor = TacticalTokens.BgCanvas,
            disabledContainerColor = TacticalTokens.BgSurface
        ),
        modifier = Modifier.width(64.dp).onFocusChanged { state ->
            if (wasFocused.value && !state.isFocused) onFocusLost()
            wasFocused.value = state.isFocused
        }
    )
}
