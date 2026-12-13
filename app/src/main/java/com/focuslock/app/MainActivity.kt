package com.focuslock.app

import android.Manifest
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.launch

data class InstalledAccessibilityItem(
    val label: String,
    val componentString: String
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                FocusLockDashboard()
            }
        }
    }
}

private fun loadInstalledAccessibilityServices(context: Context): List<InstalledAccessibilityItem> {
    val am = context.getSystemService(AccessibilityManager::class.java) ?: return emptyList()
    val pm = context.packageManager
    return am.installedAccessibilityServiceList
        .mapNotNull { info ->
            val serviceInfo = info.resolveInfo?.serviceInfo ?: return@mapNotNull null
            val component = ComponentName(serviceInfo.packageName, serviceInfo.name)
            val label = serviceInfo.loadLabel(pm)?.toString()?.takeIf { it.isNotBlank() }
                ?: serviceInfo.packageName
            InstalledAccessibilityItem(
                label = label,
                componentString = component.flattenToString()
            )
        }
        .distinctBy { it.componentString }
        .sortedBy { it.label.lowercase() }
}

@Composable
private fun FocusLockDashboard() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    fun checkDeviceOwner(): Boolean {
        val dpm = context.getSystemService(DevicePolicyManager::class.java)
        return dpm?.isDeviceOwnerApp(context.packageName) == true
    }

    fun checkWriteSecureSettings(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.WRITE_SECURE_SETTINGS
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun checkNotificationPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    var isDeviceOwner by remember { mutableStateOf(checkDeviceOwner()) }
    var hasSecureSettings by remember { mutableStateOf(checkWriteSecureSettings()) }
    var hasNotifications by remember { mutableStateOf(checkNotificationPermission()) }
    var installedServices by remember { mutableStateOf(loadInstalledAccessibilityServices(context)) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    val isWatchdogRunning by AccessibilityWatchdogService.isRunning.collectAsState()
    val guardedServices by WatchdogPreferences.guardedServicesFlow(context)
        .collectAsState(initial = emptySet())

    val notificationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasNotifications = granted
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                isDeviceOwner = checkDeviceOwner()
                hasSecureSettings = checkWriteSecureSettings()
                hasNotifications = checkNotificationPermission()
                installedServices = loadInstalledAccessibilityServices(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = Color(0xFF0E0F14)
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "FOCUSLOCK // M1",
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                color = Color(0xFFE6E8F0)
            )

            StatusRow(label = "Device Owner", active = isDeviceOwner)
            StatusRow(label = "WRITE_SECURE_SETTINGS", active = hasSecureSettings)
            StatusRow(label = "Watchdog Service", active = isWatchdogRunning)

            if (!hasSecureSettings) {
                InfoCard(
                    title = "ADB Command Required",
                    body = "adb shell pm grant ${context.packageName} android.permission.WRITE_SECURE_SETTINGS",
                    accentColor = Color(0xFFFFB74D)
                )
            }

            if (!hasNotifications && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                OutlinedButton(
                    onClick = { notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Grant Notification Permission")
                }
            }

            errorMessage?.let { msg ->
                InfoCard(title = "Error", body = msg, accentColor = Color(0xFFEF5350))
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Button(
                    onClick = {
                        errorMessage = null
                        try {
                            val intent = Intent(context, AccessibilityWatchdogService::class.java)
                            ContextCompat.startForegroundService(context, intent)
                        } catch (e: Exception) {
                            errorMessage = e.localizedMessage ?: "Failed to start watchdog"
                        }
                    },
                    enabled = hasSecureSettings && !isWatchdogRunning && guardedServices.isNotEmpty(),
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2E7D32))
                ) {
                    Text("Start Watchdog")
                }

                OutlinedButton(
                    onClick = {
                        errorMessage = null
                        context.stopService(Intent(context, AccessibilityWatchdogService::class.java))
                    },
                    enabled = isWatchdogRunning,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Stop")
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            Text(
                text = "GUARDED ACCESSIBILITY SERVICES (${guardedServices.size})",
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                color = Color(0xFF94A3B8)
            )

            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(installedServices, key = { it.componentString }) { item ->
                    val isChecked = guardedServices.contains(item.componentString)
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                scope.launch {
                                    WatchdogPreferences.toggleService(context, item.componentString)
                                }
                            },
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF171923))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = isChecked,
                                onCheckedChange = {
                                    scope.launch {
                                        WatchdogPreferences.toggleService(context, item.componentString)
                                    }
                                }
                            )
                            Column(modifier = Modifier.padding(start = 8.dp)) {
                                Text(
                                    text = item.label,
                                    color = Color(0xFFE2E8F0),
                                    fontWeight = FontWeight.Medium,
                                    fontSize = 14.sp
                                )
                                Text(
                                    text = item.componentString,
                                    color = Color(0xFF64748B),
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusRow(label: String, active: Boolean) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF171923))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(text = label, color = Color(0xFFCBD5E1), fontWeight = FontWeight.Medium)
            Text(
                text = if (active) "ACTIVE" else "INACTIVE",
                color = if (active) Color(0xFF66BB6A) else Color(0xFFEF5350),
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace
            )
        }
    }
}

@Composable
private fun InfoCard(title: String, body: String, accentColor: Color) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1B1E2B))
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(text = title, color = accentColor, fontWeight = FontWeight.Bold, fontSize = 13.sp)
            Spacer(modifier = Modifier.height(4.dp))
            Text(text = body, color = Color(0xFFE2E8F0), fontSize = 12.sp, fontFamily = FontFamily.Monospace)
        }
    }
}
