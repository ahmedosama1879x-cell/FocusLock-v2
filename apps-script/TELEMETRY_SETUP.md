# FocusLock-v2 Telemetry Digest — Google Apps Script Setup

This companion Apps Script module (`TelemetryDigest.gs`) ingests daily FocusLock usage digests into Google Sheets, optionally pulls top root domains and monthly query volume from NextDNS, and writes a structured **read-only** daily brief from Gemini 3.5 Flash-Lite into a `Suggestions` tab (human-in-the-loop only — zero automated lock or DNS mutations).

## 1. Files & Compatibility with Existing `Code.gs`

- `apps-script/TelemetryDigest.gs` — self-contained telemetry ledger, NextDNS helper, and Gemini brief generator.
- `apps-script/Code.gs` — minimal `doGet`/`doPost` router wiring `payload.action === "telemetry_digest"` to `handleTelemetryDigestPost(payload)`.

> **Existing `Code.gs` routes remain intact:** If you already have an Apps Script project deployed for the FocusLock PC Portal or recovery endpoints, keep your existing `Code.gs` routes untouched. Add `TelemetryDigest.gs` as a new script file in the same Apps Script project, and add only the `if (payload.action === "telemetry_digest")` dispatch branch inside your existing `doPost(e)`.

## 2. Configure Script Properties (Never Hardcode Secrets)

In Google Sheets, open **Extensions → Apps Script → Project Settings (gear icon) → Script Properties** and add:

| Property Key | Required | Default | Description |
| --- | --- | --- | --- |
| `FOCUSLOCK_INGEST_TOKEN` | **Yes** | *(none)* | High-entropy shared bearer token used by the phone to authenticate `POST` requests (verified via constant-time string comparison). |
| `GEMINI_API_KEY` | Optional (for briefs) | *(none)* | Google AI Studio / Gemini API key. Sent exclusively in the `x-goog-api-key` HTTP header (never in URL query params). If unset, daily logging still succeeds and Gemini brief generation is skipped cleanly. |
| `GEMINI_MODEL` | Optional | `gemini-3.5-flash-lite` | Gemini model ID for `generateContent`. |
| `NEXTDNS_API_KEY` | Optional | *(none)* | NextDNS API key (sent via `X-Api-Key`). If unset, NextDNS pull is skipped cleanly. |
| `NEXTDNS_PROFILE_ID` | Optional | *(none)* | NextDNS 6-char profile ID. Fetches root domains + counts only (`root=true&from=-1d&limit=10`, zero full URLs/queries) and flags a quota warning at `>= 250,000` queries/month. |

## 3. Deploy as a Web App

1. Click **Deploy → New deployment → Web app**.
2. Set **Execute as**: `Me`.
3. Set **Who has access**: `Anyone` (authentication is enforced via `FOCUSLOCK_INGEST_TOKEN`).
4. Copy the Web App URL (`https://script.google.com/macros/s/<DEPLOYMENT_ID>/exec`).

The script auto-creates these 4 tabs on first ingest if absent:
- `Daily_Log` — full append-only daily ledger (`date_iso`, `active_min`, `passive_idle_min`, `dark_room_triggers`, `quick_blocks`, `streak_days`, `nextdns_monthly_queries`, `nextdns_quota_warning`).
- `Alias_Map` — local-only lookup table (`alias`, `real_value`, `updated_at_iso`). **Never sent to Gemini.**
- `Summary_Window` — bounded rolling window (automatically trimmed to the **last 28 rows max**) so Gemini prompts never bloat.
- `Suggestions` — read-only human-in-the-loop briefs (`generated_at_iso`, `date_iso`, `model`, `summary`, `top_risk_window`, `suggested_tweak`, `confidence_note`, `status`).

## 4. Privacy Note (Gemini API Free Tier vs. Paid Tier)

- **Free Tier outside EEA/UK/CH:** Keep FocusLock in its default `PSEUDONYMIZED_FREE_TIER` mode so all app package names and domains are replaced with opaque aliases (`APP_01`, `DOM_01`) before leaving the phone. The `Alias_Map` tab stays strictly local inside your private Google Sheet and is stripped before any Gemini API call.
- **Paid Tier (Tier 1 billing):** If you prefer sending plaintext app/domain labels (`PLAINTEXT_PAID_TIER`), link a Tier 1 Google Cloud Billing account to your Gemini API project so your prompts fall under Paid-tier **No** training / data-use terms.

## 5. Test with `curl`

Replace `<WEB_APP_URL>` and `<YOUR_INGEST_TOKEN>` with your deployment values:

```bash
curl -sS -L -X POST "<WEB_APP_URL>" \
  -H "Content-Type: application/json" \
  -d '{
    "action": "telemetry_digest",
    "token": "<YOUR_INGEST_TOKEN>",
    "digest": {
      "date": "2026-12-24",
      "privacy": "PSEUDONYMIZED_FREE_TIER",
      "total_active_min": 95,
      "total_passive_idle_min": 18,
      "dark_room_triggers": 1,
      "quick_blocks": 2,
      "reset_streak_days": 6,
      "nextdns_queries_month": 42100,
      "nextdns_quota_warning": false,
      "hourly_risk": [0,0,0,0,0,0,0,0,1,0,0,0,0,0,0,0,0,0,0,0,0,1,2,1],
      "top_apps": [
        {"app": "APP_01", "active_min": 42, "passive_idle_min": 5, "sessions": 9}
      ],
      "top_domains": [
        {"domain": "DOM_01", "hits": 34}
      ]
    },
    "alias_map": {
      "APP_01": "com.example.video",
      "DOM_01": "example.com"
    }
  }'
```

Expected response (`200 OK`):

```json
{
  "ok": true,
  "status": 200,
  "date_iso": "2026-12-24",
  "aliases_updated": 2,
  "summary_window_rows": 1,
  "nextdns_quota_warning": false,
  "nextdns_skipped": true,
  "gemini_brief": { "ok": true, "error": null }
}
```
