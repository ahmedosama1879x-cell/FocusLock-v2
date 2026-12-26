package com.focuslock.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.focuslock.app.SelfUpdateManager
import com.focuslock.app.ui.theme.LocalTacticalPalette
import com.focuslock.app.ui.theme.TacticalTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val SelfUpdatePanelShape = RoundedCornerShape(TacticalTokens.CardRadius)

/**
 * In-app verified anti-downgrade FocusLock APK updater panel rendered inside the
 * FocusLock Self-Update Lock card.
 */
@Composable
fun SelfUpdatePanel(
    isSelfUpdateLocked: Boolean,
    isDeviceOwner: Boolean,
    isBusy: Boolean
) {
    val appContext = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val installingState = remember { mutableStateOf(false) }
    val feedbackState = remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    val accent = LocalTacticalPalette.current.accent

    val apkPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        if (isSelfUpdateLocked) {
            feedbackState.value = "FocusLock Self-Update Lock is armed. Wait for its cooldown to expire." to true
            return@rememberLauncherForActivityResult
        }
        installingState.value = true
        feedbackState.value = "Verifying package ID, SHA-256 signature, and version..." to false
        scope.launch(Dispatchers.IO) {
            val result = runCatching {
                SelfUpdateManager.installVerifiedUpdate(appContext, uri)
            }.getOrElse { err ->
                com.focuslock.app.SelfUpdateInstallResult(
                    success = false,
                    message = err.localizedMessage ?: "Self-update failed."
                )
            }
            withContext(Dispatchers.Main) {
                installingState.value = false
                feedbackState.value = result.message to !result.success
            }
        }
    }

    val buttonEnabled = !isSelfUpdateLocked && isDeviceOwner && !isBusy && !installingState.value

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(SelfUpdatePanelShape)
            .background(TacticalTokens.BgElevated)
            .border(
                TacticalTokens.BorderWidth,
                if (isSelfUpdateLocked) TacticalTokens.AccentLocked.copy(alpha = 0.55f) else TacticalTokens.BorderHairline,
                SelfUpdatePanelShape
            )
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = if (isSelfUpdateLocked) {
                "IN-APP SELF-UPDATER LOCKED"
            } else {
                "VERIFIED ANTI-DOWNGRADE SELF-UPDATER"
            },
            color = if (isSelfUpdateLocked) TacticalTokens.AccentLocked else TacticalTokens.TextPrimary,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace
        )
        Text(
            text = if (isSelfUpdateLocked) {
                "Self-updates are disabled until FocusLock Self-Update Lock cooldown expires."
            } else {
                "Requires com.focuslock.app, matching SHA-256 signing cert, and non-downgrade version. " +
                    "Works even while Global Install Lock is armed (GitHub Actions .apk/.zip downloads allowed in Chrome)."
            },
            color = TacticalTokens.TextSecondary,
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace
        )
        if (!isSelfUpdateLocked) {
            ShieldActionButton(
                label = if (installingState.value) "VERIFYING & INSTALLING..." else "INSTALL FOCUSLOCK UPDATE (.APK)",
                accent = accent,
                enabled = buttonEnabled,
                modifier = Modifier.fillMaxWidth()
            ) {
                apkPickerLauncher.launch(arrayOf("application/vnd.android.package-archive"))
            }
        }
        ShieldFeedbackLine(feedbackState.value)
    }
}
