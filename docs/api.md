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
available components (news arrives in Phase 7). Inside an active high-risk
zone the zone's `min_risk` is a floor.

* **weather** — Open-Meteo current wind, precipitation, visibility; worst band
  wins; cached 30 min per 0.1° cell.
* **hist** — non-cancelled SOS events + imported incidents within 5 km in the
  last 365 days, 20 points each, capped at 100.
