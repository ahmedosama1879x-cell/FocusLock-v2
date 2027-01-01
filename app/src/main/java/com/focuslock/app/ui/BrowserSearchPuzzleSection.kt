package com.focuslock.app.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.focuslock.app.BrowserSearchPosture
import com.focuslock.app.BrowserSearchPuzzleManager
import com.focuslock.app.CooldownManager
import com.focuslock.app.ui.theme.TacticalTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val PostureStripShape = RoundedCornerShape(TacticalTokens.CardRadius)

/**
 * M20.3b Browser & Search Puzzle (VAULT 01):
 * Compact 3-dot Posture Strip (`Policies · Sites · Search`) + 3 single-responsibility cards.
 */
@Composable
internal fun BrowserSearchPuzzleSection(appContext: Context, isDeviceOwner: Boolean) {
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    val lockVersion = CooldownManager.lockStateVersion.collectAsState()
    val postureState = remember { mutableStateOf(BrowserSearchPosture()) }
    val refreshTick = remember { mutableIntStateOf(0) }

    fun refreshPosture() {
        scope.launch(Dispatchers.IO) {
            val loaded = runCatching { BrowserSearchPuzzleManager.getPosture(appContext) }.getOrNull() ?: return@launch
            withContext(Dispatchers.Main) {
                postureState.value = loaded
                refreshTick.intValue += 1
            }
        }
    }

    LaunchedEffect(appContext, isDeviceOwner, lockVersion.value) {
        postureState.value = withContext(Dispatchers.IO) { BrowserSearchPuzzleManager.getPosture(appContext) }
    }

    DisposableEffect(lifecycleOwner, appContext) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refreshPosture()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val posture = postureState.value
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        BrowserSearchPostureStrip(posture = posture)
        ChromePoliciesLockCard(
            appContext = appContext,
            isDeviceOwner = isDeviceOwner,
            posture = posture,
            refreshTick = refreshTick.intValue,
            onMutated = { refreshPosture() }
        )
        WebsiteBlocksLockCard(
            appContext = appContext,
            isDeviceOwner = isDeviceOwner,
            posture = posture,
            refreshTick = refreshTick.intValue,
            onMutated = { refreshPosture() }
        )
        ExplicitSearchBlockCard(
            appContext = appContext,
            isDeviceOwner = isDeviceOwner,
            posture = posture,
            refreshTick = refreshTick.intValue,
            onMutated = { refreshPosture() }
        )
    }
}

@Composable
private fun BrowserSearchPostureStrip(posture: BrowserSearchPosture) {
    val lockedCount = listOf(posture.policiesLocked, posture.sitesLocked, posture.searchLocked).count { it }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(PostureStripShape)
            .background(TacticalTokens.BgElevated)
            .border(TacticalTokens.BorderWidth, TacticalTokens.BorderHairline, PostureStripShape)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            PostureDotItem(label = "Policies", active = posture.policiesLocked)
            PostureDotItem(label = "Sites", active = posture.sitesLocked)
            PostureDotItem(label = "Search", active = posture.searchLocked)
        }
        Text(
            text = "PUZZLE $lockedCount/3",
            color = if (lockedCount == 3) TacticalTokens.AccentReady else TacticalTokens.TextSecondary,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
private fun PostureDotItem(label: String, active: Boolean) {
    val dotColor = if (active) TacticalTokens.AccentReady else TacticalTokens.TextMuted.copy(alpha = 0.45f)
    val textColor = if (active) TacticalTokens.TextPrimary else TacticalTokens.TextMuted
    Row(
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(dotColor)
        )
        Text(
            text = label,
            color = textColor,
            fontSize = 10.sp,
            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
            fontFamily = FontFamily.Monospace,
            maxLines = 1,
            softWrap = false
        )
    }
}
