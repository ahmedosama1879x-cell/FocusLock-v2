package com.focuslock.app

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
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
import com.focuslock.app.domain.DigitalDetoxLauncherMath
import com.focuslock.app.domain.DigitalDetoxMath
import com.focuslock.app.ui.DETOX_LYRIC_COUPLETS
import com.focuslock.app.ui.DetoxAmbientLyricBlock
import com.focuslock.app.ui.DetoxCrownGold
import com.focuslock.app.ui.DetoxDockTile
import com.focuslock.app.ui.DetoxDockTileButton
import com.focuslock.app.ui.DetoxOverlayShape
import com.focuslock.app.ui.DetoxOverlayStatusPill
import com.focuslock.app.ui.components.PixelCrownSprite
import com.focuslock.app.ui.theme.LocalTacticalPalette
import com.focuslock.app.ui.theme.TacticalPalette
import com.focuslock.app.ui.theme.TacticalThemeId
import com.focuslock.app.ui.theme.TacticalTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class DetoxExtendChip(val label: String, val deltaMs: Long)

private val DETOX_EXTEND_CHIPS = listOf(
    DetoxExtendChip("+15m", 15L * 60L * 1_000L),
    DetoxExtendChip("+30m", 30L * 60L * 1_000L),
    DetoxExtendChip("+1h", 60L * 60L * 1_000L),
    DetoxExtendChip("+2h", 120L * 60L * 1_000L)
)

/**
 * Full-screen dark Digital Detox overlay with live `HH:MM:SS` countdown, upward-only `+Extend`,
 * ambient "Heavy Is The Crown" lyric inlay, and union-of-locks Whitelist App Dock.
 */
class DigitalDetoxOverlayActivity : ComponentActivity() {

    private var closeReceiverRegistered: Boolean = false
    private val closeOverlayReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == DigitalDetoxLauncherHelper.ACTION_DETOX_OVERLAY_CLOSE && !isFinishing) {
                finish()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        suppressActivityTransitions()
        registerCloseReceiver()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (!DigitalDetoxManager.isActive(applicationContext)) finish()
            }
        })
        setContent {
            val themeId = remember { TacticalThemeId.loadDirectBoot(applicationContext) }
            CompositionLocalProvider(LocalTacticalPalette provides TacticalPalette(themeId)) {
                DigitalDetoxOverlayScreen(
                    appContext = applicationContext,
                    onLaunchDialer = { launchDialer() },
                    onLaunchPackage = { pkg -> launchWhitelistedApp(pkg) },
                    onSessionExpired = { finish() }
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        DigitalDetoxLauncherHelper.setOverlayVisible(true)
    }

    override fun onStop() {
        DigitalDetoxLauncherHelper.setOverlayVisible(false)
        super.onStop()
    }

    override fun onDestroy() {
        DigitalDetoxLauncherHelper.setOverlayVisible(false)
        if (closeReceiverRegistered) {
            closeReceiverRegistered = false
            runCatching { unregisterReceiver(closeOverlayReceiver) }
        }
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        suppressActivityTransitions()
    }

    override fun onResume() {
        super.onResume()
        val session = DigitalDetoxManager.getSessionState(applicationContext)
        val decision = DigitalDetoxLauncherMath.computeOverlayResumeDecision(
            session = session,
            nowMs = System.currentTimeMillis(),
            detoxAliasEnabled = DigitalDetoxLauncherHelper.isDetoxHomeAliasEnabled(applicationContext)
        )
        if (decision.shouldFinish) {
            if (decision.shouldReconcileAndRestore) {
                DigitalDetoxManager.reconcile(applicationContext)
            }
            if (decision.shouldLaunchRestoredHome) {
                DigitalDetoxLauncherHelper.launchRestoredHome(applicationContext)
            }
            finish()
        }
    }

    private fun registerCloseReceiver() {
        if (closeReceiverRegistered) return
        val filter = IntentFilter(DigitalDetoxLauncherHelper.ACTION_DETOX_OVERLAY_CLOSE)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(closeOverlayReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                registerReceiver(closeOverlayReceiver, filter)
            }
            closeReceiverRegistered = true
        }
    }

    private fun suppressActivityTransitions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(Activity.OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(Activity.OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    private fun launchDialer() {
        runCatching {
            startActivity(Intent(Intent.ACTION_DIAL).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
        }
    }

    private fun launchWhitelistedApp(packageName: String) {
        runCatching {
            val launchIntent = packageManager.getLaunchIntentForPackage(packageName) ?: return
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(launchIntent)
        }
    }
}

@Composable
private fun DigitalDetoxOverlayScreen(
    appContext: Context,
    onLaunchDialer: () -> Unit,
    onLaunchPackage: (String) -> Unit,
    onSessionExpired: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val detoxVersion = DigitalDetoxManager.stateVersion.collectAsState()
    val qbVersion = QuickBlockManager.stateVersion.collectAsState()
    val sessionState = remember { mutableStateOf(DigitalDetoxManager.getSessionState(appContext)) }
    val homePinStatusState = remember { mutableStateOf(DigitalDetoxLauncherHelper.getDetoxHomePinStatus(appContext)) }
    val dockTilesState = remember { mutableStateOf<List<DetoxDockTile>>(emptyList()) }
    val nowWallMsState = remember { mutableLongStateOf(System.currentTimeMillis()) }
    val nowElapsedMsState = remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    val lyricIndexState = remember { mutableIntStateOf(0) }
    val isExtendingState = remember { mutableStateOf(false) }

    LaunchedEffect(detoxVersion.value, qbVersion.value) {
        val (session, tiles, pinStatus) = withContext(Dispatchers.IO) {
            val st = DigitalDetoxManager.getSessionState(appContext)
            val locks = DigitalDetoxManager.getLockSourcesSnapshot(appContext)
            val qbEndTimes = runCatching { QuickBlockManager.getActivePackageEndTimes(appContext) }.getOrDefault(emptyMap())
            val effectiveDock = DigitalDetoxMath.computeEffectiveWhitelistDockPackages(
                st.whitelistPackages, locks.manualSuspendedPackages,
                locks.quickBlockActivePackages, locks.scheduleActivePackages
            )
            val built = ArrayList<DetoxDockTile>()
            built.add(DetoxDockTile("dialer", "Phone / Dialer", isDialer = true))
            for (pkg in st.whitelistPackages.sorted()) {
                if (pkg in locks.manualSuspendedPackages || pkg in locks.scheduleActivePackages) continue
                val label = UsageBehaviorMonitor.resolveAppLabel(appContext, pkg)
                val qbEnd = qbEndTimes[pkg]
                if (pkg in effectiveDock) built.add(DetoxDockTile(pkg, label))
                else if (qbEnd != null) built.add(DetoxDockTile(pkg, label, quickBlockEndsAtElapsedMs = qbEnd))
            }
            Triple(st, built, DigitalDetoxLauncherHelper.getDetoxHomePinStatus(appContext))
        }
        sessionState.value = session
        dockTilesState.value = tiles
        homePinStatusState.value = pinStatus
        if (!DigitalDetoxMath.isActiveAt(session, System.currentTimeMillis())) {
            withContext(Dispatchers.IO) { DigitalDetoxManager.reconcile(appContext) }
            onSessionExpired()
        }
    }

    LaunchedEffect(sessionState.value.active, sessionState.value.endTimeMs) {
        val st = sessionState.value
        if (!st.active) return@LaunchedEffect
        while (true) {
            val nowWall = System.currentTimeMillis()
            nowWallMsState.longValue = nowWall
            nowElapsedMsState.longValue = SystemClock.elapsedRealtime()
            val rem = DigitalDetoxMath.remainingMs(st, nowWall)
            if (rem <= 0L) {
                withContext(Dispatchers.IO) { DigitalDetoxManager.reconcile(appContext) }
                onSessionExpired()
                break
            }
            delay(minOf(1_000L, rem.coerceAtLeast(1L)))
        }
    }

    LaunchedEffect(lyricIndexState.intValue) {
        delay(20_000L)
        lyricIndexState.intValue = (lyricIndexState.intValue + 1) % DETOX_LYRIC_COUPLETS.size
    }

    val session = sessionState.value
    val homePinStatus = homePinStatusState.value
    val remainingMs = DigitalDetoxMath.remainingMs(session, nowWallMsState.longValue)
    val atMaxCap = remainingMs >= DigitalDetoxMath.MAX_DURATION_MS - 1_000L

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(TacticalTokens.BgCanvas)
            .systemBarsPadding()
            .padding(horizontal = 18.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(top = 4.dp)
        ) {
            PixelCrownSprite(tint = DetoxCrownGold, modifier = Modifier.size(15.dp))
            Text(
                text = "HEAVY IS THE CROWN",
                color = DetoxCrownGold.copy(alpha = 0.88f),
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                letterSpacing = 2.8.sp,
                maxLines = 1
            )
        }

        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = DigitalDetoxMath.formatHhMmSs(remainingMs),
                color = TacticalTokens.TextPrimary,
                fontSize = 46.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                letterSpacing = 2.sp,
                maxLines = 1
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                DetoxOverlayStatusPill("ZERO-MERCY DETOX ACTIVE", TacticalTokens.AccentLocked)
                if (session.muteNotificationsEnabled) {
                    DetoxOverlayStatusPill("MUTED: ${session.mutedNotificationCount}", DetoxCrownGold)
                }
            }
            DetoxOverlayStatusPill(
                text = homePinStatus.label,
                accent = if (homePinStatus.isActive) TacticalTokens.AccentReady else TacticalTokens.AccentLocked
            )
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            DETOX_EXTEND_CHIPS.forEach { chip ->
                val enabled = !isExtendingState.value && !atMaxCap
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 38.dp)
                        .clip(DetoxOverlayShape)
                        .background(if (enabled) TacticalTokens.BgSurface else TacticalTokens.BgCanvas)
                        .border(TacticalTokens.BorderWidth, if (enabled) DetoxCrownGold.copy(alpha = 0.45f) else TacticalTokens.BorderHairline, DetoxOverlayShape)
                        .clickable(enabled = enabled) {
                            isExtendingState.value = true
                            scope.launch {
                                val res = withContext(Dispatchers.IO) { DigitalDetoxManager.extendDetoxSession(appContext, chip.deltaMs) }
                                sessionState.value = res.session
                                nowWallMsState.longValue = System.currentTimeMillis()
                                isExtendingState.value = false
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (atMaxCap) "MAX" else chip.label,
                        color = if (enabled) DetoxCrownGold else TacticalTokens.TextMuted,
                        fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1
                    )
                }
            }
        }

        DetoxAmbientLyricBlock(
            coupletIndex = lyricIndexState.intValue,
            onAdvance = { lyricIndexState.intValue = (lyricIndexState.intValue + 1) % DETOX_LYRIC_COUPLETS.size }
        )

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("WHITELIST APP DOCK", color = TacticalTokens.TextSecondary, fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, letterSpacing = 1.4.sp)
            Text("CALLS & ALARMS ALWAYS ON", color = TacticalTokens.TextMuted, fontSize = 9.sp, fontFamily = FontFamily.Monospace)
        }

        Column(
            modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            dockTilesState.value.chunked(2).forEach { pair ->
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    pair.forEach { tile ->
                        DetoxDockTileButton(
                            tile = tile,
                            nowElapsedMs = nowElapsedMsState.longValue,
                            modifier = Modifier.weight(1f),
                            onClick = { if (tile.isDialer) onLaunchDialer() else onLaunchPackage(tile.packageName) }
                        )
                    }
                    if (pair.size == 1) Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }
}
