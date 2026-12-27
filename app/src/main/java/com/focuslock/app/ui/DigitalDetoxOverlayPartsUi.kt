package com.focuslock.app.ui

import android.widget.Toast
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.focuslock.app.DigitalDetoxLauncherHelper
import com.focuslock.app.DigitalDetoxManager
import com.focuslock.app.ui.theme.TacticalTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal val DetoxOverlayShape = RoundedCornerShape(TacticalTokens.CardRadius)
internal val DetoxCrownGold = Color(0xFFD9AE52)
private val LyricPrimary = Color(0xFFE7DFCF)
private val LyricSecondary = Color(0xFFAFA287)
private val LyricDivider = Color(0xFF3A3122)

internal data class DetoxLyricCouplet(val line1: String, val line2: String? = null)

internal data class DetoxDockTile(
    val packageName: String,
    val label: String,
    val isDialer: Boolean = false,
    val quickBlockEndsAtElapsedMs: Long? = null
)

internal val DETOX_LYRIC_COUPLETS = listOf(
    DetoxLyricCouplet(
        "This is what you asked for, heavy is the crown",
        "Fire in the sunrise, ashes rainin' down"
    ),
    DetoxLyricCouplet(
        "Try to hold it in, but it keeps bleedin' out",
        "This is what you asked for, heavy is the crown"
    ),
    DetoxLyricCouplet(
        "It's pourin' in, you're laid on the floor again",
        "One knock at the door and then—we both know how the story ends"
    ),
    DetoxLyricCouplet(
        "You can't win if your white flag's out when the war begins"
    ),
    DetoxLyricCouplet(
        "Aimin' so high, but swingin' so low",
        "Tryin' to catch fire, but feelin' so cold"
    ),
    DetoxLyricCouplet(
        "Hold it inside and hope it won't show",
        "I'm sayin' it's not, but inside, I know"
    )
)

/**
 * Quiet, centered editorial lyric block with amber accent bar, hairline gold dividers,
 * and gentle Crossfade between couplets (every 20s or tap to advance).
 */
@Composable
internal fun DetoxAmbientLyricBlock(
    coupletIndex: Int,
    onAdvance: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(DetoxOverlayShape)
            .clickable(onClick = onAdvance)
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(modifier = Modifier.fillMaxWidth(0.42f).height(1.dp).background(LyricDivider))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min)
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(modifier = Modifier.width(2.dp).fillMaxHeight().background(DetoxCrownGold.copy(alpha = 0.55f)))
            Crossfade(
                targetState = coupletIndex,
                animationSpec = tween(durationMillis = 850),
                label = "detox_lyric_crossfade",
                modifier = Modifier.weight(1f)
            ) { idx ->
                val couplet = DETOX_LYRIC_COUPLETS[idx % DETOX_LYRIC_COUPLETS.size]
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = couplet.line1,
                        color = LyricPrimary.copy(alpha = 0.86f),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        lineHeight = 17.sp,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    couplet.line2?.let { second ->
                        Text(
                            text = second,
                            color = LyricSecondary.copy(alpha = 0.85f),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Normal,
                            lineHeight = 17.sp,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
        Box(modifier = Modifier.fillMaxWidth(0.42f).height(1.dp).background(LyricDivider))
    }
}

@Composable
internal fun DetoxDockTileButton(
    tile: DetoxDockTile,
    nowElapsedMs: Long,
    modifier: Modifier,
    onClick: () -> Unit
) {
    val qbEnd = tile.quickBlockEndsAtElapsedMs
    val qbRemMs = if (qbEnd != null) (qbEnd - nowElapsedMs).coerceAtLeast(0L) else 0L
    val lockedByQuickBlock = qbEnd != null && qbRemMs > 0L
    val borderColor = when {
        lockedByQuickBlock -> TacticalTokens.AccentLocked.copy(alpha = 0.45f)
        tile.isDialer -> TacticalTokens.AccentReady.copy(alpha = 0.55f)
        else -> TacticalTokens.BorderStrong
    }
    Column(
        modifier = modifier
            .heightIn(min = 66.dp)
            .clip(DetoxOverlayShape)
            .background(if (lockedByQuickBlock) TacticalTokens.BgCanvas else TacticalTokens.BgSurface)
            .border(TacticalTokens.BorderWidth, borderColor, DetoxOverlayShape)
            .clickable(enabled = !lockedByQuickBlock, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = tile.label,
            color = if (lockedByQuickBlock) TacticalTokens.TextMuted else TacticalTokens.TextPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = when {
                lockedByQuickBlock -> "QUICKBLOCK · ${formatQuickBlockCountdown(qbRemMs)}"
                tile.isDialer -> "ALWAYS READY"
                else -> "OPEN"
            },
            color = when {
                lockedByQuickBlock -> TacticalTokens.AccentLocked
                tile.isDialer -> TacticalTokens.AccentReady
                else -> DetoxCrownGold.copy(alpha = 0.85f)
            },
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            maxLines = 1
        )
    }
}

@Composable
internal fun DetoxOverlayStatusPill(text: String, accent: Color) {
    Box(
        modifier = Modifier
            .clip(DetoxOverlayShape)
            .background(accent.copy(alpha = 0.14f))
            .border(TacticalTokens.BorderWidth, accent.copy(alpha = 0.55f), DetoxOverlayShape)
            .padding(horizontal = 8.dp, vertical = 3.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text, color = accent, fontSize = 9.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1)
    }
}

@Composable
internal fun DetoxRestoredHomeDiagnosticsRow() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val stateVersion = DigitalDetoxManager.stateVersion.collectAsState()
    val isReleasing = remember { mutableStateOf(false) }
    val pinnedComponent = remember(stateVersion.value) {
        DigitalDetoxLauncherHelper.getRestoredHomePinnedComponent(context)
    }
    val detoxActive = remember(stateVersion.value) {
        DigitalDetoxManager.isActive(context)
    }
    if (pinnedComponent.isNullOrBlank() || detoxActive) return

    val pkgName = pinnedComponent.substringBefore('/')
    OutlinedButton(
        onClick = {
            if (isReleasing.value) return@OutlinedButton
            isReleasing.value = true
            scope.launch {
                val (_, message) = withContext(Dispatchers.IO) {
                    DigitalDetoxLauncherHelper.releasePinnedOriginalLauncher(context)
                }
                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                isReleasing.value = false
            }
        },
        enabled = !isReleasing.value,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = "Release Home Default ($pkgName)",
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
