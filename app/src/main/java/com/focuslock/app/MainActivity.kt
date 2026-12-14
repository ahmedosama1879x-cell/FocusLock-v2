package com.focuslock.app

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Immutable
data class InstalledAccessibilityItem(
    val label: String,
    val componentString: String
)

private val BgCanvas = Color(0xFF0E0F14)
private val BgSurface = Color(0xFF171923)
private val BgSurfaceAlt = Color(0xFF1B1E2B)
private val AccentGreen = Color(0xFF66BB6A)
private val AccentRed = Color(0xFFEF5350)
private val AccentAmber = Color(0xFFFFB74D)
private val TextPrimary = Color(0xFFE6E8F0)
private val TextSecondary = Color(0xFF94A3B8)
private val TextMuted = Color(0xFF64748B)
private val RowShape = RoundedCornerShape(10.dp)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                FocusLockApp()
            }
        }
    }
}

private fun loadInstalledAccessibilityServices(context: Context): List<InstalledAccessibilityItem> {
    val appContext = context.applicationContext
    val am = appContext.getSystemService(AccessibilityManager::class.java) ?: return emptyList()
    val pm = appContext.packageManager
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
private fun FocusLockApp() {
    val context = LocalContext.current
    val appContext = remember(context) { context.applicationContext }
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    fun checkWriteSecureSettings(): Boolean {
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.WRITE_SECURE_SETTINGS
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun checkNotificationPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    var selectedTab by remember { mutableIntStateOf(0) }
    var isDeviceOwner by remember { mutableStateOf(AppSuspensionManager.isDeviceOwner(appContext)) }
    var hasSecureSettings by remember { mutableStateOf(checkWriteSecureSettings()) }
    var hasNotifications by remember { mutableStateOf(checkNotificationPermission()) }

    var installedServices by remember { mutableStateOf<List<InstalledAccessibilityItem>>(emptyList()) }
    var installedApps by remember { mutableStateOf<List<InstalledAppItem>>(emptyList()) }
    var isLoadingApps by remember { mutableStateOf(true) }
    var busyPackages by remember { mutableStateOf<Set<String>>(emptySet()) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var refreshJob by remember { mutableStateOf<Job?>(null) }

    val isWatchdogRunning by AccessibilityWatchdogService.isRunning.collectAsState()
    val guardedServices by WatchdogPreferences.guardedServicesFlow(appContext)
        .collectAsState(initial = emptySet())

    val notificationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasNotifications = granted
    }

    fun triggerRefresh() {
        refreshJob?.cancel()
        refreshJob = scope.launch {
            val services = withContext(Dispatchers.IO) {
                loadInstalledAccessibilityServices(appContext)
            }
            installedServices = services

            val apps = withContext(Dispatchers.IO) {
                AppSuspensionManager.loadLaunchableApps(appContext)
            }
            installedApps = apps
            isLoadingApps = false
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                isDeviceOwner = AppSuspensionManager.isDeviceOwner(appContext)
                hasSecureSettings = checkWriteSecureSettings()
                hasNotifications = checkNotificationPermission()
                triggerRefresh()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            refreshJob?.cancel()
        }
    }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .imePadding(),
        containerColor = BgCanvas
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "FOCUSLOCK // M2",
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                color = TextPrimary
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RowShape)
                    .background(BgSurface)
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                TabButton(
                    label = "WATCHDOG",
                    selected = selectedTab == 0,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        errorMessage = null
                        selectedTab = 0
                    }
                )
                TabButton(
                    label = "SUSPEND APPS",
                    selected = selectedTab == 1,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        errorMessage = null
                        selectedTab = 1
                    }
                )
            }

            errorMessage?.let { msg ->
                InfoBanner(
                    title = "Notice (tap to dismiss)",
                    body = msg,
                    accentColor = AccentRed,
                    onClick = { errorMessage = null }
                )
            }

            if (selectedTab == 0) {
                WatchdogTab(
                    isDeviceOwner = isDeviceOwner,
                    hasSecureSettings = hasSecureSettings,
                    hasNotifications = hasNotifications,
                    isWatchdogRunning = isWatchdogRunning,
                    packageName = appContext.packageName,
                    installedServices = installedServices,
                    guardedServices = guardedServices,
                    onRequestNotifications = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    },
                    onStartWatchdog = {
                        errorMessage = null
                        try {
                            val intent = Intent(appContext, AccessibilityWatchdogService::class.java)
                            ContextCompat.startForegroundService(appContext, intent)
                        } catch (e: Exception) {
                            errorMessage = e.localizedMessage ?: "Failed to start watchdog"
                        }
                    },
                    onStopWatchdog = {
                        errorMessage = null
                        appContext.stopService(Intent(appContext, AccessibilityWatchdogService::class.java))
                    },
                    onToggleService = { componentString ->
                        scope.launch {
                            WatchdogPreferences.toggleService(appContext, componentString)
                        }
                    },
                    modifier = Modifier.weight(1f)
                )
            } else {
                SuspendAppsTab(
                    isDeviceOwner = isDeviceOwner,
                    isLoading = isLoadingApps,
                    packageName = appContext.packageName,
                    apps = installedApps,
                    busyPackages = busyPackages,
                    onToggleSuspend = { appItem, shouldSuspend ->
                        if (busyPackages.contains(appItem.packageName)) return@SuspendAppsTab
                        errorMessage = null
                        refreshJob?.cancel()
                        busyPackages = busyPackages + appItem.packageName
                        scope.launch {
                            val result = withContext(Dispatchers.IO) {
                                AppSuspensionManager.setPackageSuspended(
                                    appContext,
                                    appItem.packageName,
                                    shouldSuspend
                                )
                            }
                            result.onSuccess {
                                installedApps = installedApps.map { existing ->
                                    if (existing.packageName == appItem.packageName) {
                                        existing.copy(isSuspended = shouldSuspend)
                                    } else {
                                        existing
                                    }
                                }
                            }.onFailure { err ->
                                errorMessage = err.localizedMessage ?: "Suspension update failed"
                            }
                            busyPackages = busyPackages - appItem.packageName
                        }
                    },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun TabButton(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) Color(0xFF283044) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = if (selected) TextPrimary else TextMuted,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace
        )
    }
}

@Composable
private fun WatchdogTab(
    isDeviceOwner: Boolean,
    hasSecureSettings: Boolean,
    hasNotifications: Boolean,
    isWatchdogRunning: Boolean,
    packageName: String,
    installedServices: List<InstalledAccessibilityItem>,
    guardedServices: Set<String>,
    onRequestNotifications: () -> Unit,
    onStartWatchdog: () -> Unit,
    onStopWatchdog: () -> Unit,
    onToggleService: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        StatusRow(label = "Device Owner", active = isDeviceOwner)
        StatusRow(label = "WRITE_SECURE_SETTINGS", active = hasSecureSettings)
        StatusRow(label = "Watchdog Service", active = isWatchdogRunning)

        if (!hasSecureSettings) {
            InfoBanner(
                title = "ADB Command Required",
                body = "adb shell pm grant $packageName android.permission.WRITE_SECURE_SETTINGS",
                accentColor = AccentAmber
            )
        }

        if (!hasNotifications && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            OutlinedButton(
                onClick = onRequestNotifications,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Grant Notification Permission")
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Button(
                onClick = onStartWatchdog,
                enabled = hasSecureSettings && !isWatchdogRunning && guardedServices.isNotEmpty(),
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2E7D32))
            ) {
                Text("Start Watchdog")
            }

            OutlinedButton(
                onClick = onStopWatchdog,
                enabled = isWatchdogRunning,
                modifier = Modifier.weight(1f)
            ) {
                Text("Stop")
            }
        }

        Text(
            text = "GUARDED ACCESSIBILITY SERVICES (${guardedServices.size})",
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            color = TextSecondary
        )

        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            items(
                items = installedServices,
                key = { it.componentString },
                contentType = { "accessibility_row" }
            ) { item ->
                val isChecked = guardedServices.contains(item.componentString)
                AccessibilityServiceRow(
                    item = item,
                    checked = isChecked,
                    onToggle = { onToggleService(item.componentString) }
                )
            }
        }
    }
}

@Composable
private fun AccessibilityServiceRow(
    item: InstalledAccessibilityItem,
    checked: Boolean,
    onToggle: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RowShape)
            .background(BgSurface)
            .clickable(onClick = onToggle)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = { onToggle() }
        )
        Column(modifier = Modifier.padding(start = 8.dp)) {
            Text(
                text = item.label,
                color = TextPrimary,
                fontWeight = FontWeight.Medium,
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = item.componentString,
                color = TextMuted,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun SuspendAppsTab(
    isDeviceOwner: Boolean,
    isLoading: Boolean,
    packageName: String,
    apps: List<InstalledAppItem>,
    busyPackages: Set<String>,
    onToggleSuspend: (InstalledAppItem, Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    var searchQuery by remember { mutableStateOf("") }
    var showSuspendedOnly by remember { mutableStateOf(false) }

    val suspendedCount by remember(apps) {
        derivedStateOf { apps.count { it.isSuspended } }
    }

    val filteredApps by remember(apps, searchQuery, showSuspendedOnly) {
        derivedStateOf {
            val q = searchQuery.trim().lowercase()
            apps.filter { app ->
                val matchesFilter = !showSuspendedOnly || app.isSuspended
                val matchesQuery = q.isEmpty() ||
                    app.label.lowercase().contains(q) ||
                    app.packageName.lowercase().contains(q)
                matchesFilter && matchesQuery
            }
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (!isDeviceOwner) {
            InfoBanner(
                title = "Device Owner Required for App Suspension",
                body = "Read-only preview. When ready to switch from OwnDroid:\nadb shell dpm set-device-owner $packageName/.DeviceOwnerReceiver",
                accentColor = AccentAmber
            )
        }

        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = { Text("Search apps or package name...", fontSize = 13.sp) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "SUSPENDED: $suspendedCount / ${apps.size}",
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                color = TextSecondary
            )

            Text(
                text = if (showSuspendedOnly) "SHOWING: SUSPENDED" else "SHOWING: ALL",
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                color = AccentAmber,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable { showSuspendedOnly = !showSuspendedOnly }
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            )
        }

        if (isLoading) {
            Text(
                text = "Loading installed apps...",
                color = TextMuted,
                fontSize = 13.sp,
                modifier = Modifier.padding(top = 12.dp)
            )
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(
                    items = filteredApps,
                    key = { it.packageName },
                    contentType = { "app_row" }
                ) { app ->
                    val isBusy = busyPackages.contains(app.packageName)
                    AppSuspendRow(
                        item = app,
                        enabled = isDeviceOwner && !isBusy,
                        onToggle = { shouldSuspend -> onToggleSuspend(app, shouldSuspend) }
                    )
                }
            }
        }
    }
}

@Composable
private fun AppSuspendRow(
    item: InstalledAppItem,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RowShape)
            .background(if (item.isSuspended) Color(0xFF26171C) else BgSurface)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 10.dp)
        ) {
            Text(
                text = item.label,
                color = if (item.isSuspended) AccentRed else TextPrimary,
                fontWeight = FontWeight.Medium,
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = item.packageName,
                color = TextMuted,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Switch(
            checked = item.isSuspended,
            onCheckedChange = onToggle,
            enabled = enabled
        )
    }
}

@Composable
private fun StatusRow(label: String, active: Boolean) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RowShape)
            .background(BgSurface)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = label, color = Color(0xFFCBD5E1), fontWeight = FontWeight.Medium, fontSize = 13.sp)
        Text(
            text = if (active) "ACTIVE" else "INACTIVE",
            color = if (active) AccentGreen else AccentRed,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp
        )
    }
}

@Composable
private fun InfoBanner(
    title: String,
    body: String,
    accentColor: Color,
    onClick: (() -> Unit)? = null
) {
    val baseModifier = Modifier
        .fillMaxWidth()
        .clip(RowShape)
        .background(BgSurfaceAlt)
    val finalModifier = if (onClick != null) {
        baseModifier.clickable(onClick = onClick)
    } else {
        baseModifier
    }

    Column(modifier = finalModifier.padding(12.dp)) {
        Text(text = title, color = accentColor, fontWeight = FontWeight.Bold, fontSize = 12.sp)
        Spacer(modifier = Modifier.height(4.dp))
        Text(text = body, color = TextPrimary, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
    }
}
