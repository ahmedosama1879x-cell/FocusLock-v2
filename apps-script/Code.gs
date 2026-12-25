/**
 * FocusLock-v2 Google Apps Script Web App Entrypoint (Code.gs)
 *
 * Minimal router for FocusLock Web App requests.
 * If you already have an existing PC Portal / recovery Code.gs deployed in
 * Google Apps Script, keep your existing handlers intact and add only the
 * `payload.action === "telemetry_digest"` branch inside `doPost(e)`.
 */

/**
 * HTTP GET health endpoint.
 * Existing PC Portal / recovery GET routes should remain above or alongside this fallback.
 *
 * @param {GoogleAppsScript.Events.DoGet} e
 * @return {GoogleAppsScript.Content.TextOutput}
 */
function doGet(e) {
  var action = (e && e.parameter && e.parameter.action) ? String(e.parameter.action) : "health";
  if (action === "health") {
    return jsonResponse_({
      ok: true,
      service: "focuslock-apps-script",
      endpoints: ["telemetry_digest"]
    });
  }

  return jsonResponse_({
    ok: false,
    error: "unknown_get_action"
  });
}

/**
 * HTTP POST router.
 * Dispatches `action: "telemetry_digest"` to `handleTelemetryDigestPost(payload)`
 * in `TelemetryDigest.gs` without disturbing other PC Portal / recovery actions.
 *
 * @param {GoogleAppsScript.Events.DoPost} e
 * @return {GoogleAppsScript.Content.TextOutput}
 */
function doPost(e) {
  try {
    var rawBody = (e && e.postData && typeof e.postData.contents === "string")
      ? e.postData.contents
      : "";
    if (!rawBody) {
      return jsonResponse_({ ok: false, error: "empty_body" });
    }

    var payload = JSON.parse(rawBody);
    if (!payload || typeof payload !== "object" || Array.isArray(payload)) {
      return jsonResponse_({ ok: false, error: "invalid_json_object" });
    }

    // Allow optional query-parameter fallback for ingest token if not in body.
    if (!payload.token && e && e.parameter && e.parameter.token) {
      payload.token = String(e.parameter.token);
    }

    if (payload.action === "telemetry_digest") {
      return jsonResponse_(handleTelemetryDigestPost(payload));
    }

    // Existing PC Portal / recovery POST actions can be handled here.
    return jsonResponse_({
      ok: false,
      error: "unknown_action"
    });
  } catch (err) {
    return jsonResponse_({
      ok: false,
      error: "bad_request",
      detail: err && err.message ? String(err.message) : String(err)
    });
  }
}

/**
 * Serializes a plain JS object as a JSON ContentService response.
 *
 * @param {Object} data
 * @return {GoogleAppsScript.Content.TextOutput}
 */
function jsonResponse_(data) {
  return ContentService
    .createTextOutput(JSON.stringify(data))
    .setMimeType(ContentService.MimeType.JSON);
}
