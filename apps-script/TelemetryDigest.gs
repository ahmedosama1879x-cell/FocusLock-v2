/**
 * FocusLock-v2 M14C — Daily Telemetry Digest, Sheet Ledger, NextDNS Pull & Gemini Brief
 *
 * Companion file to `Code.gs`. All secrets are read exclusively from
 * `PropertiesService.getScriptProperties()` (never hardcoded):
 *   - FOCUSLOCK_INGEST_TOKEN : required shared bearer token for phone POST auth
 *   - GEMINI_API_KEY         : required for Gemini daily brief generation
 *   - GEMINI_MODEL           : optional (default: "gemini-3.5-flash-lite")
 *   - NEXTDNS_API_KEY        : optional NextDNS API key
 *   - NEXTDNS_PROFILE_ID     : optional NextDNS profile ID
 *
 * Human-in-the-loop invariant:
 *   This module ONLY logs metrics and appends read-only suggestions to the
 *   `Suggestions` sheet. It NEVER mutates device locks, schedules, or DNS rules.
 */

var TELEMETRY_DEFAULT_GEMINI_MODEL_ = "gemini-3.5-flash-lite";
var TELEMETRY_SUMMARY_WINDOW_MAX_ROWS_ = 28;
var TELEMETRY_NEXTDNS_QUOTA_WARN_THRESHOLD_ = 250000;

var TELEMETRY_SHEET_DAILY_LOG_ = "Daily_Log";
var TELEMETRY_SHEET_ALIAS_MAP_ = "Alias_Map";
var TELEMETRY_SHEET_SUMMARY_WINDOW_ = "Summary_Window";
var TELEMETRY_SHEET_SUGGESTIONS_ = "Suggestions";

var TELEMETRY_DAILY_LOG_HEADERS_ = [
  "date_iso",
  "active_min",
  "passive_idle_min",
  "dark_room_triggers",
  "quick_blocks",
  "streak_days",
  "nextdns_monthly_queries",
  "nextdns_quota_warning"
];

var TELEMETRY_ALIAS_MAP_HEADERS_ = [
  "alias",
  "real_value",
  "updated_at_iso"
];

var TELEMETRY_SUGGESTIONS_HEADERS_ = [
  "generated_at_iso",
  "date_iso",
  "model",
  "summary",
  "top_risk_window",
  "suggested_tweak",
  "confidence_note",
  "status"
];

/**
 * Entrypoint wired from `doPost(e)` when `payload.action === "telemetry_digest"`.
 *
 * @param {Object} payload Parsed JSON request body.
 * @return {Object} Structured JSON response object.
 */
function handleTelemetryDigestPost(payload) {
  if (!payload || typeof payload !== "object" || Array.isArray(payload)) {
    return { ok: false, status: 400, error: "invalid_payload" };
  }

  var props = PropertiesService.getScriptProperties();
  var expectedToken = String(props.getProperty("FOCUSLOCK_INGEST_TOKEN") || "").trim();
  if (!expectedToken) {
    return { ok: false, status: 500, error: "ingest_token_not_configured" };
  }

  var providedToken = extractBearerToken_(payload);
  if (!constantTimeEquals_(providedToken, expectedToken)) {
    return { ok: false, status: 401, error: "unauthorized" };
  }

  var digestSource = (payload.digest && typeof payload.digest === "object" && !Array.isArray(payload.digest))
    ? payload.digest
    : payload;

  var normalized = validateAndNormalizeDigest_(digestSource);
  if (!normalized.ok) {
    return { ok: false, status: 400, error: normalized.error };
  }

  // Optional NextDNS enrichment (root domains + count pairs only; skipped cleanly if unset).
  var nextDnsResult = fetchNextDnsTopDomains();
  if (!nextDnsResult.skipped && nextDnsResult.ok) {
    if (normalized.row.nextdns_monthly_queries === 0 && nextDnsResult.monthly_queries > 0) {
      normalized.row.nextdns_monthly_queries = nextDnsResult.monthly_queries;
    }
    if (nextDnsResult.quota_warning ||
        normalized.row.nextdns_monthly_queries >= TELEMETRY_NEXTDNS_QUOTA_WARN_THRESHOLD_) {
      normalized.row.nextdns_quota_warning = true;
    }
  }

  var ss = SpreadsheetApp.getActiveSpreadsheet();
  if (!ss) {
    return { ok: false, status: 500, error: "no_active_spreadsheet" };
  }

  // 1. Append validated daily row to Daily_Log.
  var dailySheet = getOrCreateSheet_(ss, TELEMETRY_SHEET_DAILY_LOG_, TELEMETRY_DAILY_LOG_HEADERS_);
  var dailyRowValues = [
    normalized.row.date_iso,
    normalized.row.active_min,
    normalized.row.passive_idle_min,
    normalized.row.dark_room_triggers,
    normalized.row.quick_blocks,
    normalized.row.streak_days,
    normalized.row.nextdns_monthly_queries,
    normalized.row.nextdns_quota_warning
  ];
  dailySheet.appendRow(dailyRowValues);

  // 2. Update Alias_Map strictly locally inside the Sheet (NEVER sent to Gemini).
  var aliasCount = 0;
  if (payload.alias_map && typeof payload.alias_map === "object" && !Array.isArray(payload.alias_map)) {
    aliasCount = upsertAliasMapLocally_(ss, payload.alias_map);
  }

  // 3. Maintain bounded Summary_Window (last 28 rows max) and compute compact baseline.
  var summarySheet = getOrCreateSheet_(ss, TELEMETRY_SHEET_SUMMARY_WINDOW_, TELEMETRY_DAILY_LOG_HEADERS_);
  summarySheet.appendRow(dailyRowValues);
  trimSheetToMaxDataRows_(summarySheet, TELEMETRY_SUMMARY_WINDOW_MAX_ROWS_);
  var baselineSummary = buildBaselineSummaryFromWindow_(summarySheet);

  // 4. Construct sanitized digest for Gemini (explicitly excludes alias_map & tokens).
  var sanitizedDigest = buildSanitizedGeminiDigest_(normalized.row, digestSource, nextDnsResult);

  // 5. Generate optional Gemini daily brief and append to read-only Suggestions tab.
  var briefResult = generateGeminiDailyBrief(sanitizedDigest, baselineSummary);

  return {
    ok: true,
    status: 200,
    date_iso: normalized.row.date_iso,
    aliases_updated: aliasCount,
    summary_window_rows: baselineSummary.window_days,
    nextdns_quota_warning: normalized.row.nextdns_quota_warning,
    nextdns_skipped: Boolean(nextDnsResult.skipped),
    gemini_brief: briefResult.skipped
      ? { skipped: true, reason: briefResult.reason }
      : { ok: Boolean(briefResult.ok), error: briefResult.error || null }
  };
}

/**
 * Optional NextDNS analytics helper.
 * Skips cleanly if `NEXTDNS_API_KEY` or `NEXTDNS_PROFILE_ID` is unset.
 * Returns root domain + count pairs only (zero full URLs or query strings)
 * and flags quota warning at >= 250,000 queries/month.
 *
 * @return {Object} `{ skipped, ok, domains, monthly_queries, quota_warning, error? }`
 */
function fetchNextDnsTopDomains() {
  var props = PropertiesService.getScriptProperties();
  var apiKey = String(props.getProperty("NEXTDNS_API_KEY") || "").trim();
  var profileId = String(props.getProperty("NEXTDNS_PROFILE_ID") || "").trim();

  if (!apiKey || !profileId) {
    return {
      skipped: true,
      ok: true,
      domains: [],
      monthly_queries: 0,
      quota_warning: false
    };
  }

  var safeProfileId = encodeURIComponent(profileId);
  var domainsUrl = "https://api.nextdns.io/profiles/" + safeProfileId +
    "/analytics/domains?root=true&from=-1d&limit=10";

  var fetchOpts = {
    method: "get",
    headers: {
      "X-Api-Key": apiKey,
      "Accept": "application/json"
    },
    muteHttpExceptions: true
  };

  try {
    var resp = UrlFetchApp.fetch(domainsUrl, fetchOpts);
    var code = resp.getResponseCode();
    if (code < 200 || code >= 300) {
      return {
        skipped: false,
        ok: false,
        domains: [],
        monthly_queries: 0,
        quota_warning: false,
        error: "nextdns_http_" + code
      };
    }

    var body = JSON.parse(resp.getContentText() || "{}");
    var rawItems = Array.isArray(body.data) ? body.data : [];
    var domains = [];
    for (var i = 0; i < rawItems.length && domains.length < 10; i++) {
      var item = rawItems[i];
      if (!item || typeof item !== "object") {
        continue;
      }
      var cleanRoot = sanitizeRootDomain_(item.domain || item.root || "");
      var count = toNonNegativeInt_(item.queries !== undefined ? item.queries : item.count, 0);
      if (cleanRoot) {
        domains.push({ domain: cleanRoot, count: count });
      }
    }

    var monthlyQueries = fetchNextDnsMonthlyQueryCount_(safeProfileId, fetchOpts);
    var quotaWarning = monthlyQueries >= TELEMETRY_NEXTDNS_QUOTA_WARN_THRESHOLD_;

    return {
      skipped: false,
      ok: true,
      domains: domains,
      monthly_queries: monthlyQueries,
      quota_warning: quotaWarning
    };
  } catch (err) {
    return {
      skipped: false,
      ok: false,
      domains: [],
      monthly_queries: 0,
      quota_warning: false,
      error: err && err.message ? String(err.message) : "nextdns_fetch_error"
    };
  }
}

/**
 * Generates a structured daily behavioral brief via Gemini REST API and appends
 * a human-in-the-loop row to the read-only `Suggestions` tab.
 *
 * Uses `x-goog-api-key` header (never URL query param) and validates all returned
 * JSON fields strictly in JS before writing.
 *
 * @param {Object|string} digestJson Sanitized daily digest object or JSON string.
 * @param {Object} baselineSummary Compact rolling baseline summary from Summary_Window.
 * @return {Object} `{ skipped, ok, brief?, error?, reason? }`
 */
function generateGeminiDailyBrief(digestJson, baselineSummary) {
  var props = PropertiesService.getScriptProperties();
  var apiKey = String(props.getProperty("GEMINI_API_KEY") || "").trim();
  if (!apiKey) {
    return { skipped: true, ok: false, reason: "GEMINI_API_KEY not configured" };
  }

  var model = String(props.getProperty("GEMINI_MODEL") || "").trim() || TELEMETRY_DEFAULT_GEMINI_MODEL_;
  var digestObj = typeof digestJson === "string" ? JSON.parse(digestJson) : (digestJson || {});

  // Defensive strip: ensure no alias_map or auth fields can ever reach Gemini.
  var safeDigest = stripSensitiveFields_(digestObj);
  var safeBaseline = (baselineSummary && typeof baselineSummary === "object") ? baselineSummary : {};

  var promptText = [
    "You are a concise digital-wellbeing analyst for FocusLock.",
    "Analyze the pseudonymized daily usage digest and 28-day rolling baseline below.",
    "Return ONLY valid JSON matching the requested schema.",
    "Do NOT invent package names or domains that are not in the input.",
    "Keep suggestions practical, reversible, and advisory only (human-in-the-loop).",
    "",
    "DAILY_DIGEST_JSON:",
    JSON.stringify(safeDigest),
    "",
    "ROLLING_BASELINE_SUMMARY:",
    JSON.stringify(safeBaseline)
  ].join("\n");

  var endpoint = "https://generativelanguage.googleapis.com/v1beta/models/" +
    encodeURIComponent(model) + ":generateContent";

  var requestBody = {
    contents: [
      {
        role: "user",
        parts: [{ text: promptText }]
      }
    ],
    generationConfig: {
      temperature: 0.2,
      maxOutputTokens: 768,
      responseMimeType: "application/json",
      responseSchema: {
        type: "OBJECT",
        propertyOrdering: [
          "reasoning_summary",
          "summary",
          "top_risk_window",
          "suggested_tweak",
          "confidence_level",
          "confidence_note"
        ],
        required: [
          "reasoning_summary",
          "summary",
          "top_risk_window",
          "suggested_tweak",
          "confidence_level",
          "confidence_note"
        ],
        properties: {
          reasoning_summary: {
            type: "STRING",
            description: "Concise evidence-first reasoning comparing today's metrics against the 28-day baseline before any verdict or suggestion."
          },
          summary: {
            type: "STRING",
            description: "1-2 sentence objective summary of today's focus usage vs baseline."
          },
          top_risk_window: {
            type: "STRING",
            description: "Primary distraction or dark-room risk window (e.g., 22:00-00:00 or None)."
          },
          suggested_tweak: {
            type: "STRING",
            description: "One concrete, optional FocusLock tweak for the user to review manually."
          },
          confidence_level: {
            type: "STRING",
            enum: ["LOW", "MEDIUM", "HIGH"],
            description: "Confidence tier based on baseline sample size and data completeness."
          },
          confidence_note: {
            type: "STRING",
            description: "Brief note on data completeness or baseline sample size."
          }
        }
      }
    }
  };

  if (/^gemini-4/i.test(model)) {
    // Explicit opt-out for single-shot daily digests on Gemini 4 (Jan 12, 2027 caching trap guard).
    requestBody.cache_control = { mode: "off" };
  }

  try {
    var resp = UrlFetchApp.fetch(endpoint, {
      method: "post",
      contentType: "application/json",
      headers: {
        "x-goog-api-key": apiKey
      },
      payload: JSON.stringify(requestBody),
      muteHttpExceptions: true
    });

    var statusCode = resp.getResponseCode();
    if (statusCode < 200 || statusCode >= 300) {
      return {
        skipped: false,
        ok: false,
        error: "gemini_http_" + statusCode
      };
    }

    var envelope = JSON.parse(resp.getContentText() || "{}");
    var text = extractGeminiCandidateText_(envelope);
    if (!text) {
      return { skipped: false, ok: false, error: "gemini_empty_response" };
    }

    var parsedBrief = JSON.parse(text);
    var validated = validateGeminiBriefObject_(parsedBrief);
    if (!validated.ok) {
      return { skipped: false, ok: false, error: validated.error };
    }

    var ss = SpreadsheetApp.getActiveSpreadsheet();
    if (ss) {
      var suggestionsSheet = getOrCreateSheet_(ss, TELEMETRY_SHEET_SUGGESTIONS_, TELEMETRY_SUGGESTIONS_HEADERS_);
      var dateIso = typeof safeDigest.date_iso === "string"
        ? safeDigest.date_iso
        : (typeof safeDigest.date === "string" ? safeDigest.date : "");
      suggestionsSheet.appendRow([
        new Date().toISOString(),
        sanitizeSheetCell_(dateIso),
        sanitizeSheetCell_(model),
        sanitizeSheetCell_(validated.brief.summary),
        sanitizeSheetCell_(validated.brief.top_risk_window),
        sanitizeSheetCell_(validated.brief.suggested_tweak),
        sanitizeSheetCell_(validated.brief.confidence_note),
        "PENDING_HUMAN_REVIEW"
      ]);
    }

    return {
      skipped: false,
      ok: true,
      brief: validated.brief
    };
  } catch (err) {
    return {
      skipped: false,
      ok: false,
      error: err && err.message ? String(err.message) : "gemini_request_error"
    };
  }
}

/* ==========================================================================
 * Internal Helpers (private to Apps Script via trailing underscore)
 * ========================================================================== */

/**
 * Extracts bearer token from `payload.token` or `payload.authorization`.
 *
 * @param {Object} payload
 * @return {string}
 */
function extractBearerToken_(payload) {
  if (typeof payload.token === "string") {
    return payload.token.trim();
  }
  if (typeof payload.authorization === "string") {
    var auth = payload.authorization.trim();
    if (auth.toLowerCase().indexOf("bearer ") === 0) {
      return auth.slice(7).trim();
    }
    return auth;
  }
  return "";
}

/**
 * Constant-time-safe string equality check.
 * Avoids early-exit timing leaks on mismatched prefixes or lengths.
 *
 * @param {string} a
 * @param {string} b
 * @return {boolean}
 */
function constantTimeEquals_(a, b) {
  if (typeof a !== "string" || typeof b !== "string") {
    return false;
  }
  if (a.length === 0 || b.length === 0) {
    return false;
  }
  var maxLen = a.length > b.length ? a.length : b.length;
  var diff = a.length ^ b.length;
  for (var i = 0; i < maxLen; i++) {
    var ca = i < a.length ? a.charCodeAt(i) : 0;
    var cb = i < b.length ? b.charCodeAt(i) : 0;
    diff |= (ca ^ cb);
  }
  return diff === 0;
}

/**
 * Validates and normalizes incoming digest fields from either `UsageDigestMath`
 * JSON keys (`date`, `total_active_min`, `reset_streak_days`, `nextdns_queries_month`)
 * or direct sheet column names (`date_iso`, `active_min`, `streak_days`, `nextdns_monthly_queries`).
 *
 * @param {Object} src
 * @return {Object} `{ ok: true, row }` or `{ ok: false, error }`
 */
function validateAndNormalizeDigest_(src) {
  if (!src || typeof src !== "object") {
    return { ok: false, error: "missing_digest" };
  }

  var dateIso = String(src.date_iso !== undefined ? src.date_iso : (src.date !== undefined ? src.date : "")).trim();
  if (!/^\d{4}-\d{2}-\d{2}$/.test(dateIso)) {
    return { ok: false, error: "invalid_date_iso" };
  }

  var activeRaw = src.active_min !== undefined ? src.active_min : src.total_active_min;
  var passiveRaw = src.passive_idle_min !== undefined ? src.passive_idle_min : src.total_passive_idle_min;
  var darkRoomRaw = src.dark_room_triggers;
  var quickBlocksRaw = src.quick_blocks;
  var streakRaw = src.streak_days !== undefined ? src.streak_days : src.reset_streak_days;
  var nextDnsQueriesRaw = src.nextdns_monthly_queries !== undefined
    ? src.nextdns_monthly_queries
    : src.nextdns_queries_month;

  if (!isValidNonNegativeNumber_(activeRaw)) {
    return { ok: false, error: "invalid_active_min" };
  }

  var activeMin = toNonNegativeInt_(activeRaw, 0);
  var passiveIdleMin = toNonNegativeInt_(passiveRaw, 0);
  var darkRoomTriggers = toNonNegativeInt_(darkRoomRaw, 0);
  var quickBlocks = toNonNegativeInt_(quickBlocksRaw, 0);
  var streakDays = toNonNegativeInt_(streakRaw, 0);
  var nextDnsMonthlyQueries = toNonNegativeInt_(nextDnsQueriesRaw, 0);
  var nextDnsQuotaWarning = Boolean(src.nextdns_quota_warning) ||
    (nextDnsMonthlyQueries >= TELEMETRY_NEXTDNS_QUOTA_WARN_THRESHOLD_);

  return {
    ok: true,
    row: {
      date_iso: dateIso,
      active_min: activeMin,
      passive_idle_min: passiveIdleMin,
      dark_room_triggers: darkRoomTriggers,
      quick_blocks: quickBlocks,
      streak_days: streakDays,
      nextdns_monthly_queries: nextDnsMonthlyQueries,
      nextdns_quota_warning: nextDnsQuotaWarning
    }
  };
}

/**
 * Fetches monthly NextDNS query count for quota warning checks.
 *
 * @param {string} safeProfileId URL-encoded NextDNS profile ID.
 * @param {Object} fetchOpts UrlFetchApp options with X-Api-Key header.
 * @return {number}
 */
function fetchNextDnsMonthlyQueryCount_(safeProfileId, fetchOpts) {
  try {
    var statusUrl = "https://api.nextdns.io/profiles/" + safeProfileId +
      "/analytics/status?from=-30d";
    var resp = UrlFetchApp.fetch(statusUrl, fetchOpts);
    if (resp.getResponseCode() < 200 || resp.getResponseCode() >= 300) {
      return 0;
    }
    var body = JSON.parse(resp.getContentText() || "{}");
    var items = Array.isArray(body.data) ? body.data : [];
    var total = 0;
    for (var i = 0; i < items.length; i++) {
      if (items[i] && typeof items[i] === "object") {
        total += toNonNegativeInt_(items[i].queries, 0);
      }
    }
    return total;
  } catch (err) {
    return 0;
  }
}

/**
 * Sanitizes a domain entry so only a lowercase root hostname is ever kept
 * (strips scheme, path, query string, and whitespace).
 *
 * @param {string} raw
 * @return {string}
 */
function sanitizeRootDomain_(raw) {
  var s = String(raw || "").trim().toLowerCase();
  if (!s) {
    return "";
  }
  s = s.replace(/^[a-z][a-z0-9+.-]*:\/\//, "");
  var slashIdx = s.indexOf("/");
  if (slashIdx !== -1) {
    s = s.slice(0, slashIdx);
  }
  var qIdx = s.indexOf("?");
  if (qIdx !== -1) {
    s = s.slice(0, qIdx);
  }
  var hIdx = s.indexOf("#");
  if (hIdx !== -1) {
    s = s.slice(0, hIdx);
  }
  if (!/^[a-z0-9.-]{1,253}$/.test(s) || s.indexOf(".") === -1) {
    return "";
  }
  return s;
}

/**
 * Gets an existing sheet tab or creates it with the given header row.
 *
 * @param {GoogleAppsScript.Spreadsheet.Spreadsheet} ss
 * @param {string} name
 * @param {Array<string>} headers
 * @return {GoogleAppsScript.Spreadsheet.Sheet}
 */
function getOrCreateSheet_(ss, name, headers) {
  var sheet = ss.getSheetByName(name);
  if (!sheet) {
    sheet = ss.insertSheet(name);
    sheet.appendRow(headers);
    sheet.setFrozenRows(1);
    return sheet;
  }
  if (sheet.getLastRow() === 0) {
    sheet.appendRow(headers);
    sheet.setFrozenRows(1);
  }
  return sheet;
}

/**
 * Upserts alias -> real_value mappings strictly locally inside the `Alias_Map` tab.
 *
 * @param {GoogleAppsScript.Spreadsheet.Spreadsheet} ss
 * @param {Object} aliasMap
 * @return {number} Number of alias entries written/updated.
 */
function upsertAliasMapLocally_(ss, aliasMap) {
  var sheet = getOrCreateSheet_(ss, TELEMETRY_SHEET_ALIAS_MAP_, TELEMETRY_ALIAS_MAP_HEADERS_);
  var keys = Object.keys(aliasMap);
  if (keys.length === 0) {
    return 0;
  }

  var existingRowByAlias = {};
  var lastRow = sheet.getLastRow();
  if (lastRow > 1) {
    var existingAliases = sheet.getRange(2, 1, lastRow - 1, 1).getValues();
    for (var i = 0; i < existingAliases.length; i++) {
      var existingKey = String(existingAliases[i][0] || "").trim();
      if (existingKey) {
        existingRowByAlias[existingKey] = i + 2;
      }
    }
  }

  var nowIso = new Date().toISOString();
  var updatedCount = 0;
  for (var k = 0; k < keys.length; k++) {
    var alias = String(keys[k] || "").trim();
    var realVal = String(aliasMap[keys[k]] || "").trim();
    if (!alias || !realVal || alias.length > 64 || realVal.length > 256) {
      continue;
    }
    var safeAlias = sanitizeSheetCell_(alias);
    var safeReal = sanitizeSheetCell_(realVal);
    if (existingRowByAlias[alias]) {
      sheet.getRange(existingRowByAlias[alias], 2, 1, 2).setValues([[safeReal, nowIso]]);
    } else {
      sheet.appendRow([safeAlias, safeReal, nowIso]);
      existingRowByAlias[alias] = sheet.getLastRow();
    }
    updatedCount++;
  }
  return updatedCount;
}

/**
 * Keeps a sheet bounded to at most `maxDataRows` data rows (excluding header row 1).
 *
 * @param {GoogleAppsScript.Spreadsheet.Sheet} sheet
 * @param {number} maxDataRows
 */
function trimSheetToMaxDataRows_(sheet, maxDataRows) {
  var dataRows = sheet.getLastRow() - 1;
  if (dataRows > maxDataRows) {
    var excess = dataRows - maxDataRows;
    sheet.deleteRows(2, excess);
  }
}

/**
 * Builds a compact rolling baseline summary from `Summary_Window` (<= 28 rows).
 *
 * @param {GoogleAppsScript.Spreadsheet.Sheet} summarySheet
 * @return {Object}
 */
function buildBaselineSummaryFromWindow_(summarySheet) {
  var lastRow = summarySheet.getLastRow();
  if (lastRow <= 1) {
    return {
      window_days: 0,
      avg_active_min_7d: 0,
      avg_active_min_28d: 0,
      avg_dark_room_triggers_7d: 0
    };
  }

  var rows = summarySheet.getRange(2, 1, lastRow - 1, TELEMETRY_DAILY_LOG_HEADERS_.length).getValues();
  var totalActive28 = 0;
  var totalActive7 = 0;
  var totalDark7 = 0;
  var count28 = rows.length;
  var start7 = Math.max(0, count28 - 7);
  var count7 = count28 - start7;

  for (var i = 0; i < count28; i++) {
    var activeMin = toNonNegativeInt_(rows[i][1], 0);
    totalActive28 += activeMin;
    if (i >= start7) {
      totalActive7 += activeMin;
      totalDark7 += toNonNegativeInt_(rows[i][3], 0);
    }
  }

  return {
    window_days: count28,
    avg_active_min_7d: count7 > 0 ? Math.round(totalActive7 / count7) : 0,
    avg_active_min_28d: count28 > 0 ? Math.round(totalActive28 / count28) : 0,
    avg_dark_room_triggers_7d: count7 > 0 ? Math.round((totalDark7 / count7) * 10) / 10 : 0
  };
}

/**
 * Builds a sanitized digest object safe to send to Gemini.
 * Explicitly excludes `alias_map`, `token`, and `authorization`.
 *
 * @param {Object} row
 * @param {Object} digestSource
 * @param {Object} nextDnsResult
 * @return {Object}
 */
function buildSanitizedGeminiDigest_(row, digestSource, nextDnsResult) {
  var out = {
    date_iso: row.date_iso,
    privacy: typeof digestSource.privacy === "string" ? digestSource.privacy : "PSEUDONYMIZED_FREE_TIER",
    active_min: row.active_min,
    passive_idle_min: row.passive_idle_min,
    dark_room_triggers: row.dark_room_triggers,
    quick_blocks: row.quick_blocks,
    streak_days: row.streak_days,
    nextdns_monthly_queries: row.nextdns_monthly_queries,
    nextdns_quota_warning: row.nextdns_quota_warning
  };

  if (Array.isArray(digestSource.hourly_risk) && digestSource.hourly_risk.length === 24) {
    out.hourly_risk = digestSource.hourly_risk.map(function (n) {
      return toNonNegativeInt_(n, 0);
    });
  }
  if (Array.isArray(digestSource.top_apps)) {
    out.top_apps = digestSource.top_apps.slice(0, 8);
  }
  if (Array.isArray(digestSource.top_domains)) {
    out.top_domains = digestSource.top_domains.slice(0, 10);
  } else if (nextDnsResult && !nextDnsResult.skipped && nextDnsResult.ok &&
      Array.isArray(nextDnsResult.domains) && nextDnsResult.domains.length > 0 &&
      out.privacy === "PLAINTEXT_PAID_TIER") {
    // Only attach raw NextDNS root domains when explicitly opted into PLAINTEXT_PAID_TIER.
    out.top_domains = nextDnsResult.domains.slice(0, 10);
  }

  return out;
}

/**
 * Returns a shallow copy of an object without sensitive keys.
 *
 * @param {Object} obj
 * @return {Object}
 */
function stripSensitiveFields_(obj) {
  var clean = {};
  if (!obj || typeof obj !== "object") {
    return clean;
  }
  var blocked = {
    alias_map: true,
    token: true,
    authorization: true,
    api_key: true,
    gemini_api_key: true,
    nextdns_api_key: true
  };
  var keys = Object.keys(obj);
  for (var i = 0; i < keys.length; i++) {
    var k = keys[i];
    if (!blocked[k.toLowerCase()]) {
      clean[k] = obj[k];
    }
  }
  return clean;
}

/**
 * Extracts text from Gemini `generateContent` response envelope.
 *
 * @param {Object} envelope
 * @return {string}
 */
function extractGeminiCandidateText_(envelope) {
  if (!envelope || !Array.isArray(envelope.candidates) || envelope.candidates.length === 0) {
    return "";
  }
  var candidate = envelope.candidates[0];
  if (!candidate || !candidate.content || !Array.isArray(candidate.content.parts)) {
    return "";
  }
  for (var i = 0; i < candidate.content.parts.length; i++) {
    var part = candidate.content.parts[i];
    if (part && typeof part.text === "string" && part.text.trim().length > 0) {
      return part.text.trim();
    }
  }
  return "";
}

/**
 * Strictly validates Gemini's returned structured JSON in JS (since Gemini Structured
 * Outputs silently strip minLength/maxLength/allOf/uniqueItems and enum constraints
 * must still be verified defensively on the parsed payload).
 *
 * @param {*} parsed
 * @return {Object} `{ ok: true, brief }` or `{ ok: false, error }`
 */
function validateGeminiBriefObject_(parsed) {
  if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
    return { ok: false, error: "gemini_brief_not_object" };
  }

  var specs = [
    { key: "reasoning_summary", min: 5, max: 600 },
    { key: "summary", min: 5, max: 600 },
    { key: "top_risk_window", min: 2, max: 120 },
    { key: "suggested_tweak", min: 5, max: 400 },
    { key: "confidence_level", min: 3, max: 6, enumValues: ["LOW", "MEDIUM", "HIGH"] },
    { key: "confidence_note", min: 3, max: 250 }
  ];

  var brief = {};
  for (var i = 0; i < specs.length; i++) {
    var spec = specs[i];
    var raw = parsed[spec.key];
    if (typeof raw !== "string") {
      return { ok: false, error: "gemini_missing_or_invalid_" + spec.key };
    }
    var trimmed = raw.replace(/[\r\n\t]+/g, " ").replace(/\s{2,}/g, " ").trim();
    if (spec.enumValues && spec.enumValues.indexOf(trimmed) === -1) {
      return { ok: false, error: "gemini_invalid_enum_" + spec.key };
    }
    if (trimmed.length < spec.min || trimmed.length > spec.max) {
      return { ok: false, error: "gemini_length_out_of_bounds_" + spec.key };
    }
    brief[spec.key] = trimmed;
  }

  return { ok: true, brief: brief };
}

/**
 * Neutralizes spreadsheet formula-injection prefixes on untrusted string cells.
 *
 * @param {string} value
 * @return {string}
 */
function sanitizeSheetCell_(value) {
  var s = String(value === undefined || value === null ? "" : value);
  if (/^[=+\-@]/.test(s)) {
    return "'" + s;
  }
  return s;
}

/**
 * Checks whether a value is a finite non-negative number (or numeric string).
 *
 * @param {*} val
 * @return {boolean}
 */
function isValidNonNegativeNumber_(val) {
  if (val === undefined || val === null || val === "" || typeof val === "boolean") {
    return false;
  }
  var n = Number(val);
  return typeof n === "number" && isFinite(n) && n >= 0;
}

/**
 * Converts a value to a clamped non-negative integer.
 *
 * @param {*} val
 * @param {number} fallback
 * @return {number}
 */
function toNonNegativeInt_(val, fallback) {
  if (!isValidNonNegativeNumber_(val)) {
    return fallback;
  }
  return Math.floor(Number(val));
}
