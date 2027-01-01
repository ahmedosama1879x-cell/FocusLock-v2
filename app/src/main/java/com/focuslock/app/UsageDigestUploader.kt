package com.focuslock.app

import android.content.Context
import android.util.Log
import com.focuslock.app.domain.DailyMetricsSnapshot
import com.focuslock.app.domain.UsageDigestMath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

/**
 * Outcome of an opt-in daily telemetry digest upload attempt.
 */
sealed class UploadResult {
    data class Success(
        val dateIso: String,
        val payloadBytes: Int,
        val httpStatus: Int
    ) : UploadResult()

    data class Skipped(val reason: String) : UploadResult()

    data class Unauthorized(
        val httpStatus: Int,
        val detail: String? = null
    ) : UploadResult()

    data class NetworkError(
        val message: String,
        val httpStatus: Int? = null
    ) : UploadResult()
}

/**
 * Opt-in daily usage digest uploader backed strictly by standard [HttpURLConnection]
 * and [UsageDigestMath.buildDailyDigestJson].
 *
 * - Disabled by default (`DigestUploadConfig.digestEnabled == false`).
 * - Enforces HTTPS `https://script.google.com/` prefix, non-blank ingest token,
 *   and 1x/day idempotency (`lastUploadedDateIso != targetDateIso`).
 * - Runs strictly on [Dispatchers.IO] with 10,000 ms connect/read timeouts and never
 *   throws uncaught exceptions or logs secrets/packages/domains.
 */
object UsageDigestUploader {

    private const val TAG = UsageTelemetryEngine.TAG
    private const val ALLOWED_URL_PREFIX = "https://script.google.com/"
    private const val ACTION_TELEMETRY_DIGEST = "telemetry_digest"
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 10_000
    private const val MAX_RESPONSE_CHARS = 8_192

    /**
     * Uploads a daily digest for [targetDateIso] using snapshots persisted in [UsageTelemetryStore].
     */
    suspend fun uploadStoredDailyDigest(
        context: Context,
        targetDateIso: String
    ): UploadResult = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val allSnapshots = UsageTelemetryStore.loadAllSnapshots(appContext)
        val target = allSnapshots.firstOrNull { it.dateIso == targetDateIso }
            ?: return@withContext UploadResult.Skipped("snapshot_not_found")
        uploadDailyDigest(
            context = appContext,
            targetSnapshot = target,
            historyLast28d = allSnapshots
        )
    }

    /**
     * Builds and uploads a compact daily digest for [targetSnapshot] if opt-in upload is
     * enabled, configured with a valid Apps Script Web App URL + token, and not yet
     * uploaded for `targetSnapshot.dateIso`.
     */
    suspend fun uploadDailyDigest(
        context: Context,
        targetSnapshot: DailyMetricsSnapshot,
        historyLast28d: List<DailyMetricsSnapshot> = emptyList()
    ): UploadResult = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        try {
            val config = UsageTelemetryStore.loadDigestConfig(appContext)
            if (!config.digestEnabled) {
                return@withContext UploadResult.Skipped("digest_disabled")
            }

            val targetDateIso = targetSnapshot.dateIso.trim()
            if (targetDateIso.isEmpty()) {
                return@withContext UploadResult.Skipped("invalid_date")
            }

            if (config.lastUploadedDateIso == targetDateIso) {
                return@withContext UploadResult.Skipped("already_uploaded")
            }

            val url = config.portalWebAppUrl?.trim().orEmpty()
            if (!url.startsWith(ALLOWED_URL_PREFIX)) {
                Log.w(TAG, "digest upload skipped: invalid portal URL scheme/host")
                return@withContext UploadResult.Skipped("invalid_url")
            }

            val token = config.ingestToken?.trim().orEmpty()
            if (token.isEmpty()) {
                Log.w(TAG, "digest upload skipped: missing ingest token")
                return@withContext UploadResult.Skipped("missing_token")
            }

            val history = if (historyLast28d.isNotEmpty()) {
                historyLast28d
            } else {
                UsageTelemetryStore.loadAllSnapshots(appContext)
            }

            val digestResult = UsageDigestMath.buildDailyDigestJson(
                today = targetSnapshot,
                historyLast28d = history,
                privacyMode = config.privacyMode
            )

            val requestBody = JSONObject().apply {
                put("action", ACTION_TELEMETRY_DIGEST)
                put("token", token)
                put("digest", JSONObject(digestResult.jsonPayload))
            }.toString()

            val bodyBytes = requestBody.toByteArray(Charsets.UTF_8)
            val response = executePost(url, bodyBytes)

            val httpStatus = response.httpStatus
            if (httpStatus == HttpURLConnection.HTTP_UNAUTHORIZED ||
                httpStatus == HttpURLConnection.HTTP_FORBIDDEN
            ) {
                Log.w(TAG, "digest upload unauthorized: http=$httpStatus date=$targetDateIso")
                return@withContext UploadResult.Unauthorized(httpStatus = httpStatus)
            }

            if (httpStatus !in 200..299) {
                Log.w(TAG, "digest upload failed: http=$httpStatus date=$targetDateIso")
                return@withContext UploadResult.NetworkError(
                    message = "HTTP $httpStatus",
                    httpStatus = httpStatus
                )
            }

            val parsed = parseResponseJson(response.body)
            if (parsed != null) {
                val appStatus = parsed.optInt("status", httpStatus)
                val ok = parsed.optBoolean("ok", true)
                val errorCode = parsed.optString("error", "").trim()

                if (!ok && (appStatus == 401 || appStatus == 403 || errorCode == "unauthorized")) {
                    Log.w(TAG, "digest upload rejected (unauthorized): date=$targetDateIso")
                    return@withContext UploadResult.Unauthorized(
                        httpStatus = appStatus,
                        detail = errorCode.ifEmpty { null }
                    )
                }

                if (!ok) {
                    val errMsg = errorCode.ifEmpty { "server_rejected" }
                    Log.w(TAG, "digest upload rejected: status=$appStatus date=$targetDateIso")
                    return@withContext UploadResult.NetworkError(
                        message = errMsg,
                        httpStatus = appStatus
                    )
                }
            }

            UsageTelemetryStore.markDateUploaded(appContext, targetDateIso)
            Log.i(
                TAG,
                "digest uploaded: date=$targetDateIso bytes=${digestResult.payloadBytes} http=$httpStatus"
            )
            UploadResult.Success(
                dateIso = targetDateIso,
                payloadBytes = digestResult.payloadBytes,
                httpStatus = httpStatus
            )
        } catch (t: Throwable) {
            Log.w(TAG, "digest upload network error (${t.javaClass.simpleName})")
            UploadResult.NetworkError(message = t.javaClass.simpleName)
        }
    }

    private data class HttpResponse(
        val httpStatus: Int,
        val body: String
    )

    private fun executePost(endpointUrl: String, bodyBytes: ByteArray): HttpResponse {
        val conn = (URL(endpointUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            doOutput = true
            doInput = true
            useCaches = false
            instanceFollowRedirects = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
            setFixedLengthStreamingMode(bodyBytes.size)
        }

        try {
            conn.outputStream.use { out ->
                out.write(bodyBytes)
                out.flush()
            }

            val status = conn.responseCode
            // Google Apps Script Web Apps respond to POST with a 302 redirect to a
            // script.googleusercontent.com GET URL carrying the JSON ContentService output.
            if (status in REDIRECT_CODES) {
                val location = conn.getHeaderField("Location")?.trim().orEmpty()
                if (location.startsWith("https://")) {
                    return executeRedirectGet(location)
                }
            }

            val body = readBoundedResponse(conn, status)
            return HttpResponse(httpStatus = status, body = body)
        } finally {
            conn.disconnect()
        }
    }

    private fun executeRedirectGet(redirectUrl: String): HttpResponse {
        val conn = (URL(redirectUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            doInput = true
            useCaches = false
            instanceFollowRedirects = true
            setRequestProperty("Accept", "application/json")
        }

        try {
            val status = conn.responseCode
            val body = readBoundedResponse(conn, status)
            return HttpResponse(httpStatus = status, body = body)
        } finally {
            conn.disconnect()
        }
    }

    private fun readBoundedResponse(conn: HttpURLConnection, status: Int): String {
        val stream = try {
            if (status in 200..299) conn.inputStream else conn.errorStream
        } catch (_: Throwable) {
            null
        } ?: return ""

        return stream.use { input ->
            BufferedReader(InputStreamReader(input, Charsets.UTF_8)).use { reader ->
                val sb = StringBuilder()
                val buf = CharArray(1024)
                while (sb.length < MAX_RESPONSE_CHARS) {
                    val remaining = MAX_RESPONSE_CHARS - sb.length
                    val read = reader.read(buf, 0, minOf(buf.size, remaining))
                    if (read <= 0) break
                    sb.append(buf, 0, read)
                }
                sb.toString()
            }
        }
    }

    private fun parseResponseJson(raw: String): JSONObject? {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("{")) return null
        return runCatching { JSONObject(trimmed) }.getOrNull()
    }

    private val REDIRECT_CODES = setOf(
        HttpURLConnection.HTTP_MOVED_PERM,
        HttpURLConnection.HTTP_MOVED_TEMP,
        HttpURLConnection.HTTP_SEE_OTHER,
        307,
        308
    )
}
