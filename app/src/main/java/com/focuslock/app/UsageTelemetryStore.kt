package com.focuslock.app

import android.content.Context
import android.os.UserManager
import android.util.Log
import com.focuslock.app.domain.AppUsageSummary
import com.focuslock.app.domain.DailyMetricsSnapshot
import com.focuslock.app.domain.DigestPrivacyMode
import com.focuslock.app.domain.UsageDigestMath
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Opt-in configuration for uploading compact daily usage digests to a user-owned
 * Google Apps Script Web App. Defaults strictly to disabled (`digestEnabled = false`).
 */
data class DigestUploadConfig(
    val digestEnabled: Boolean = false,
    val portalWebAppUrl: String? = null,
    val ingestToken: String? = null,
    val privacyMode: DigestPrivacyMode = DigestPrivacyMode.PSEUDONYMIZED_FREE_TIER,
    val lastUploadedDateIso: String? = null
)

/**
 * App-private local persistence for FocusLock usage telemetry.
 *
 * - Stores up to [MAX_RETENTION_DAYS] (28) rolling [DailyMetricsSnapshot] entries in an
 *   atomically replaced JSON file inside app-private `filesDir`, protecting historical
 *   baselines from Android's ~7–10 day raw `UsageEvents` purge.
 * - Stores opt-in [DigestUploadConfig] in app-private `SharedPreferences` (default OFF,
 *   no hardcoded URLs, tokens, or API keys).
 * - Guards Credential Encrypted (CE) storage access during Direct Boot.
 */
object UsageTelemetryStore {

    const val MAX_RETENTION_DAYS = 28

    private const val TAG = UsageTelemetryEngine.TAG
    private const val SNAPSHOT_FILE_NAME = "usage_telemetry_snapshots_v1.json"
    private const val SNAPSHOT_TMP_FILE_NAME = "usage_telemetry_snapshots_v1.json.tmp"
    private const val CONFIG_PREFS_NAME = "focuslock_usage_telemetry_config"

    private const val KEY_DIGEST_ENABLED = "digest_enabled"
    private const val KEY_PORTAL_WEB_APP_URL = "portal_web_app_url"
    private const val KEY_INGEST_TOKEN = "ingest_token"
    private const val KEY_PRIVACY_MODE = "privacy_mode"
    private const val KEY_LAST_UPLOADED_DATE_ISO = "last_uploaded_date_iso"

    private const val SCHEMA_VERSION = 1

    private val storeLock = Any()

    /**
     * Upserts [snapshot] by `dateIso` and prunes entries beyond the newest [MAX_RETENTION_DAYS] days.
     * Returns `true` if persisted successfully, or `false` if skipped/failed (e.g., Direct Boot).
     */
    fun saveSnapshot(context: Context, snapshot: DailyMetricsSnapshot): Boolean {
        val appContext = context.applicationContext
        if (!isUserUnlocked(appContext)) return false

        synchronized(storeLock) {
            return runCatching {
                val existing = readSnapshotsLocked(appContext)
                    .associateBy { it.dateIso }
                    .toMutableMap()
                existing[snapshot.dateIso] = snapshot

                val pruned = existing.values
                    .sortedByDescending { it.dateIso }
                    .take(MAX_RETENTION_DAYS)

                writeSnapshotsLocked(appContext, pruned)
                Log.i(TAG, "store saved snapshot date=${snapshot.dateIso} totalDays=${pruned.size}")
                true
            }.onFailure { err ->
                Log.w(TAG, "store saveSnapshot failed (${err.javaClass.simpleName})")
            }.getOrDefault(false)
        }
    }

    /**
     * Loads a single stored [DailyMetricsSnapshot] for [dateIso], or `null` if absent.
     */
    fun loadSnapshot(context: Context, dateIso: String): DailyMetricsSnapshot? {
        return loadAllSnapshots(context).firstOrNull { it.dateIso == dateIso }
    }

    /**
     * Loads all stored [DailyMetricsSnapshot] entries sorted descending by `dateIso`
     * (at most [MAX_RETENTION_DAYS] entries).
     */
    fun loadAllSnapshots(context: Context): List<DailyMetricsSnapshot> {
        val appContext = context.applicationContext
        if (!isUserUnlocked(appContext)) return emptyList()

        synchronized(storeLock) {
            return runCatching {
                readSnapshotsLocked(appContext)
                    .sortedByDescending { it.dateIso }
                    .take(MAX_RETENTION_DAYS)
            }.onFailure { err ->
                Log.w(TAG, "store loadAllSnapshots failed (${err.javaClass.simpleName})")
            }.getOrDefault(emptyList())
        }
    }

    /**
     * Deletes all persisted daily telemetry snapshots from app-private storage.
     */
    fun clearSnapshots(context: Context): Boolean {
        val appContext = context.applicationContext
        if (!isUserUnlocked(appContext)) return false

        synchronized(storeLock) {
            return runCatching {
                val file = File(appContext.filesDir, SNAPSHOT_FILE_NAME)
                val tmp = File(appContext.filesDir, SNAPSHOT_TMP_FILE_NAME)
                if (tmp.exists()) tmp.delete()
                if (file.exists()) file.delete() else true
            }.getOrDefault(false)
        }
    }

    /**
     * Loads opt-in digest upload configuration. Always defaults to `digestEnabled = false`
     * and `DigestPrivacyMode.PSEUDONYMIZED_FREE_TIER`.
     */
    fun loadDigestConfig(context: Context): DigestUploadConfig {
        val appContext = context.applicationContext
        if (!isUserUnlocked(appContext)) return DigestUploadConfig()

        synchronized(storeLock) {
            return runCatching {
                val prefs = appContext.getSharedPreferences(CONFIG_PREFS_NAME, Context.MODE_PRIVATE)
                val rawPrivacy = prefs.getString(
                    KEY_PRIVACY_MODE,
                    DigestPrivacyMode.PSEUDONYMIZED_FREE_TIER.name
                )
                val privacyMode = runCatching {
                    DigestPrivacyMode.valueOf(rawPrivacy ?: DigestPrivacyMode.PSEUDONYMIZED_FREE_TIER.name)
                }.getOrDefault(DigestPrivacyMode.PSEUDONYMIZED_FREE_TIER)

                DigestUploadConfig(
                    digestEnabled = prefs.getBoolean(KEY_DIGEST_ENABLED, false),
                    portalWebAppUrl = prefs.getString(KEY_PORTAL_WEB_APP_URL, null)
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() },
                    ingestToken = prefs.getString(KEY_INGEST_TOKEN, null)
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() },
                    privacyMode = privacyMode,
                    lastUploadedDateIso = prefs.getString(KEY_LAST_UPLOADED_DATE_ISO, null)
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                )
            }.getOrDefault(DigestUploadConfig())
        }
    }

    /**
     * Persists opt-in digest upload configuration to app-private `SharedPreferences`.
     */
    fun saveDigestConfig(context: Context, config: DigestUploadConfig): Boolean {
        val appContext = context.applicationContext
        if (!isUserUnlocked(appContext)) return false

        synchronized(storeLock) {
            return runCatching {
                val prefs = appContext.getSharedPreferences(CONFIG_PREFS_NAME, Context.MODE_PRIVATE)
                prefs.edit()
                    .putBoolean(KEY_DIGEST_ENABLED, config.digestEnabled)
                    .putString(
                        KEY_PORTAL_WEB_APP_URL,
                        config.portalWebAppUrl?.trim()?.takeIf { it.isNotEmpty() }
                    )
                    .putString(
                        KEY_INGEST_TOKEN,
                        config.ingestToken?.trim()?.takeIf { it.isNotEmpty() }
                    )
                    .putString(KEY_PRIVACY_MODE, config.privacyMode.name)
                    .putString(
                        KEY_LAST_UPLOADED_DATE_ISO,
                        config.lastUploadedDateIso?.trim()?.takeIf { it.isNotEmpty() }
                    )
                    .commit()
            }.getOrDefault(false)
        }
    }

    /**
     * Records [dateIso] as uploaded so daily digest uploads remain idempotent (1x/day).
     */
    fun markDateUploaded(context: Context, dateIso: String): Boolean {
        val appContext = context.applicationContext
        if (!isUserUnlocked(appContext)) return false

        synchronized(storeLock) {
            return runCatching {
                val prefs = appContext.getSharedPreferences(CONFIG_PREFS_NAME, Context.MODE_PRIVATE)
                prefs.edit()
                    .putString(KEY_LAST_UPLOADED_DATE_ISO, dateIso.trim())
                    .commit()
            }.getOrDefault(false)
        }
    }

    private fun readSnapshotsLocked(appContext: Context): List<DailyMetricsSnapshot> {
        val file = File(appContext.filesDir, SNAPSHOT_FILE_NAME)
        if (!file.exists() || !file.isFile) return emptyList()

        val raw = file.readText(Charsets.UTF_8)
        if (raw.isBlank()) return emptyList()

        val root = JSONObject(raw)
        val daysArray = root.optJSONArray("days") ?: return emptyList()
        val result = ArrayList<DailyMetricsSnapshot>(daysArray.length())

        for (i in 0 until daysArray.length()) {
            val dayObj = daysArray.optJSONObject(i) ?: continue
            parseSnapshot(dayObj)?.let { result.add(it) }
        }
        return result
    }

    private fun writeSnapshotsLocked(appContext: Context, snapshots: List<DailyMetricsSnapshot>) {
        val root = JSONObject().apply {
            put("version", SCHEMA_VERSION)
            val daysArray = JSONArray()
            for (snapshot in snapshots) {
                daysArray.put(serializeSnapshot(snapshot))
            }
            put("days", daysArray)
        }

        val dir = appContext.filesDir
        val tmpFile = File(dir, SNAPSHOT_TMP_FILE_NAME)
        val targetFile = File(dir, SNAPSHOT_FILE_NAME)

        tmpFile.writeText(root.toString(), Charsets.UTF_8)
        if (!tmpFile.renameTo(targetFile)) {
            targetFile.writeText(root.toString(), Charsets.UTF_8)
            tmpFile.delete()
        }
    }

    private fun serializeSnapshot(snapshot: DailyMetricsSnapshot): JSONObject {
        val appsArray = JSONArray()
        for (app in snapshot.appSummaries) {
            appsArray.put(
                JSONObject().apply {
                    put("packageName", app.packageName)
                    put("activeEngagedMs", app.activeEngagedMs)
                    put("passiveIdleMs", app.passiveIdleMs)
                    put("sessionCount", app.sessionCount)
                    put("longestActiveMs", app.longestActiveMs)
                }
            )
        }

        val hourlyArray = JSONArray()
        for (count in snapshot.hourlyRiskCounts) {
            hourlyArray.put(count)
        }

        val domainsArray = JSONArray()
        for ((domain, hits) in snapshot.topDomains) {
            domainsArray.put(
                JSONObject().apply {
                    put("domain", domain)
                    put("hits", hits)
                }
            )
        }

        return JSONObject().apply {
            put("dateIso", snapshot.dateIso)
            put("appSummaries", appsArray)
            put("darkRoomTriggerCount", snapshot.darkRoomTriggerCount)
            put("quickBlockCount", snapshot.quickBlockCount)
            put("hourlyRiskCounts", hourlyArray)
            put("resetTimerStreakDays", snapshot.resetTimerStreakDays)
            put("topDomains", domainsArray)
            put("nextDnsMonthlyQueryCount", snapshot.nextDnsMonthlyQueryCount)
        }
    }

    private fun parseSnapshot(obj: JSONObject): DailyMetricsSnapshot? {
        val dateIso = obj.optString("dateIso", "").trim()
        if (dateIso.isEmpty()) return null

        val appsArray = obj.optJSONArray("appSummaries")
        val apps = ArrayList<AppUsageSummary>(appsArray?.length() ?: 0)
        if (appsArray != null) {
            for (i in 0 until appsArray.length()) {
                val appObj = appsArray.optJSONObject(i) ?: continue
                val pkg = appObj.optString("packageName", "")
                if (pkg.isBlank()) continue
                apps.add(
                    AppUsageSummary(
                        packageName = pkg,
                        activeEngagedMs = appObj.optLong("activeEngagedMs", 0L).coerceAtLeast(0L),
                        passiveIdleMs = appObj.optLong("passiveIdleMs", 0L).coerceAtLeast(0L),
                        sessionCount = appObj.optInt("sessionCount", 0).coerceAtLeast(0),
                        longestActiveMs = appObj.optLong("longestActiveMs", 0L).coerceAtLeast(0L)
                    )
                )
            }
        }

        val hourlyArray = obj.optJSONArray("hourlyRiskCounts")
        val hourly = List(UsageDigestMath.HOURS_PER_DAY) { idx ->
            hourlyArray?.optInt(idx, 0)?.coerceAtLeast(0) ?: 0
        }

        val domainsArray = obj.optJSONArray("topDomains")
        val domains = ArrayList<Pair<String, Int>>(domainsArray?.length() ?: 0)
        if (domainsArray != null) {
            for (i in 0 until domainsArray.length()) {
                val domObj = domainsArray.optJSONObject(i) ?: continue
                val domain = domObj.optString("domain", "")
                if (domain.isBlank()) continue
                domains.add(domain to domObj.optInt("hits", 0).coerceAtLeast(0))
            }
        }

        return DailyMetricsSnapshot(
            dateIso = dateIso,
            appSummaries = apps,
            darkRoomTriggerCount = obj.optInt("darkRoomTriggerCount", 0).coerceAtLeast(0),
            quickBlockCount = obj.optInt("quickBlockCount", 0).coerceAtLeast(0),
            hourlyRiskCounts = hourly,
            resetTimerStreakDays = obj.optInt("resetTimerStreakDays", 0).coerceAtLeast(0),
            topDomains = domains,
            nextDnsMonthlyQueryCount = obj.optInt("nextDnsMonthlyQueryCount", 0).coerceAtLeast(0)
        )
    }

    private fun isUserUnlocked(context: Context): Boolean {
        return runCatching {
            val userManager = context.getSystemService(Context.USER_SERVICE) as? UserManager
            userManager?.isUserUnlocked ?: true
        }.getOrDefault(false)
    }
}
