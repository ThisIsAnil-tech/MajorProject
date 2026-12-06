# Backend API (v1)

Interactive docs: run the backend and open `http://localhost:8000/docs`.
Auth: `Authorization: Bearer <token>` from register/login.

| Method | Path | Who | Purpose |
|---|---|---|---|
| GET | `/api/v1/config` | anyone | Public settings the app caches (SMS gateway number) |
| POST | `/api/v1/auth/register` | anyone | Tourist sign-up → token |
| POST | `/api/v1/auth/login` | anyone | Login with phone + password → token |
| GET | `/api/v1/auth/me` | logged in | Current user |
| POST | `/api/v1/auth/staff` | admin | Create responder/admin account |
| POST | `/api/v1/devices` | logged in | Register phone → **device_key (shown once)** for signing SOS |
| GET | `/api/v1/devices` | logged in | List own devices |
| DELETE | `/api/v1/devices/{id}` | logged in | Revoke a lost phone (its SOS signatures stop being accepted) |
| GET/POST | `/api/v1/contacts` | logged in | Emergency contacts (max 5) |
| PUT/DELETE | `/api/v1/contacts/{id}` | logged in | Edit / remove contact |
| POST | `/api/v1/sos` | **no login needed** (signed) | Internet tier + mesh upload. A different logged-in uploader is recorded as mesh relay |
| POST | `/api/v1/sos/{sos_id}/cancel` | owner | Tourist cancels a false alarm |
| GET | `/api/v1/sos/mine` | logged in | Own SOS history |
| GET | `/api/v1/sos?status=OPEN` | responder/admin | Alert list for the dashboard |
| GET | `/api/v1/sos/{event_id}` | staff or owner | One alert with all deliveries |
| PATCH | `/api/v1/sos/{event_id}/status` | responder/admin | ACKNOWLEDGED → RESOLVED / FALSE_ALARM, notes, assign |
| GET | `/api/v1/sos/{event_id}/sms` | responder/admin | Contact SMS for this alert and their delivery state |
| WS | `/api/v1/ws?token=<jwt>` | responder/admin | Live feed: `{"type": "sos.new" \| "sos.updated", "event": {...}}`; send `ping` → `pong` |
| GET | `/api/v1/stats?days=30` | responder/admin | Counts by status/trigger/tier, per day, median ack/resolve time, contact-SMS outcomes |
| GET | `/api/v1/auth/staff` | admin | List responders and admins |
| PATCH | `/api/v1/auth/staff/{id}` | admin | `{"disabled": true}` blocks sign-in at once; change role |
| GET | `/api/v1/sms/outbound` | SMS gateway | Claim up to 10 contact SMS to send (claims expire after 5 min) |
| POST | `/api/v1/sms/outbound/{id}/result` | SMS gateway | `{"ok": bool, "error": "..."}`; failures retried, max 3 attempts |
| POST | `/api/v1/sms/inbound` | SMS gateway (`X-Gateway-Token`) | SMS tier webhook: `{"from": "...", "body": "GT1;..."}` |
| GET | `/api/v1/risk?lat=&lon=` | logged in | Risk score + components + zone |
| GET | `/api/v1/zones?bbox=` | logged in | High-risk zone polygons (GeoJSON) for offline cache |
| POST/PUT/DELETE | `/api/v1/zones[/{id}]` | admin | Manage zones |
| POST | `/api/v1/incidents` | admin | Bulk-import historical incidents (risk history signal) |

## SOS acceptance (all tiers)
Signature check with the device key → time window (≤ 5 min future, ≤ 24 h
old) → rate limit 10 new SOS/min/user → de-duplicate by `sos_id` (later
arrivals are added as extra deliveries on the same event).

## Risk score
`risk = 0.25·hist + 0.40·weather + 0.35·news`, weights renormalised over
available components (a missing component is left out, not counted as 0).
Inside an active high-risk zone the zone's `min_risk` is a floor.

* **weather** — Open-Meteo current wind, precipitation, visibility; worst band
  wins; cached 30 min per 0.1° cell.
* **hist** — non-cancelled SOS events + imported incidents within 5 km in the
  last 365 days, 20 points each, capped at 100.
* **news** — the point is reverse-geocoded with Nominatim (OpenStreetMap,
  district level, cached 30 days per 0.1° cell). GDELT DOC 2.0 is then searched
  for hazard/crime keywords (landslide, flood, cloudburst, accident, missing,
  stranded, robbery, …) naming that district in the last 72 h. Each distinct
  headline scores 10 points, capped at 100. Results are cached per district for
  60 min; older than 6 h counts as unavailable. GDELT allows one request per
  5 s, so fetches run in the background (the first `/risk` for a new district
  returns `news.status = "pending"`), and a loop refreshes every active zone's
  district every 30 min.

`GET /risk` returns `components`, `weather` (`{wind_kmh, rain_mm, visibility_m}` or null) and `news`:
`{place: {district, state}, articles, window_hours, headlines: [{title, url,
domain, seen}] (up to 5), fetched_at}` or `{place, status: "pending"}`.

News settings (`.env`): `NEWS_ENABLED`, `NEWS_WINDOW_HOURS`,
`NEWS_CACHE_MINUTES`, `GDELT_MIN_INTERVAL_S`, `ZONE_REFRESH_MINUTES` (0 = off).
Keyword news counting is a coarse signal: it measures how much is being
reported, not verified danger, and a district with heavy media coverage
scores higher.

## Emergency-contact SMS
On the **first** delivery of a new SOS (any tier) the server queues one SMS per
emergency contact, e.g.:

> SOS from Asha (+91…) at 14:59 IST: a scream was detected. Location:
> https://maps.google.com/?q=12.97160,77.59460 (+-10 m). Responders have been
> alerted. Try calling them. Emergency services: 112.

Follow-up SMS go out when the tourist cancels, or a responder marks the alert
resolved or a false alarm. The gateway phone sends them from its SIM (no paid
provider). `NOTIFY_PROVIDER=console` only logs them (development).

## Live updates
The WebSocket hub lives in the API process, so run **one** uvicorn worker (the
default). Several workers would need a shared broker such as Redis pub/sub.
The JWT is passed in the query string because browsers cannot set WebSocket
headers — always use `wss://` (TLS) in production.
