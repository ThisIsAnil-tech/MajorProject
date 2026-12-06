# Architecture

```
 ┌───────────────────────── MOBILE APP (Android) ─────────────────────────┐
 │ Audio detector ─┐                                                      │
 │                 ├─► SOS Decision Engine ─► Communication Controller ──┼─► Tier 1: Internet ─┐
 │ GPS analyzer ───┘        ▲                   (tier fallback + retry)  │   Tier 2: SMS ──────┤
 │                          │                                            │   Tier 3: Mesh ─────┤
 │                   Local risk cache ◄──── risk + zones sync ───────────┼──────────┐          │
 └────────────────────────────────────────────────────────────────────────┘          │          ▼
                                                                          ┌──────── BACKEND (FastAPI) ─────────┐
 ml/ (.tflite, bundled in app)                                            │ SOS API · SMS webhook · Risk engine│
                                                                          │ Notifications · MongoDB            │
 External: weather, news, SMS gateway, FCM ─────────────────────────────► └────────────────┬───────────────────┘
                                                                                           ▼
                                                                          WEB DASHBOARD (responders/admin)
```

## Components

### Mobile app (Android, Kotlin)
* **Audio detector** — 2.1 s windows → 64-bin log-Mel → MobileNetV2 `.tflite`.
* **GPS analyzer** — Haversine distance between fixes; consecutive-stoppage
  counter inside high-risk zones (paper Alg. 2).
* **SOS decision engine** — 2-of-3 windows ≥ θ, θ = 0.75 − 0.40·risk/100
  (paper Eq. 3–4); or GPS stoppage alert; or manual SOS.
* **Communication controller** — Tier(s) per paper Eq. 9 with per-tier
  timeouts; persistent retry queue; SMS send pacing.
* **Mesh module** — Google Nearby Connections; A*-guided relay (Eq. 10);
  store-and-forward; relays others' SOS.
* **Local risk cache** — zones and scores for offline use.

### Backend (FastAPI + MongoDB)
* Auth (JWT) for tourists, responders, admins; device registration issues the
  per-device HMAC key used to sign SOS messages.
* `POST /api/v1/sos` (internet + mesh upload), `POST /api/v1/sms/inbound`
  (SMS gateway webhook). Signature check, time-window check, de-duplication by
  `sos_id`, 10/min/user rate limit.
* Risk engine: r = 0.25·hist + 0.40·weather + 0.35·news, renormalised when a
  source is missing (paper Eq. 11).
* Notifications: SMS to emergency contacts, FCM push + WebSocket to responders.

### Dashboard (React)
Live SOS map, alert lifecycle (acknowledge → assign → resolve), risk heatmap,
zone editor, incident history.

## Key decisions

| Decision | Reason |
|---|---|
| One signed SOS format for all tiers (`docs/sos-protocol.md`) | SMS and mesh-relayed messages cannot carry a login token; HMAC with a per-device key lets the backend trust them. |
| `sos_id` generated on the device | The same SOS may arrive over several tiers or relays; the backend de-duplicates. |
| Android only | Mesh (Nearby Connections) and background SMS sending are not available to third-party iOS apps in the same way. |
| PyMongo async client (not Motor) | Motor is deprecated in favour of PyMongo's native async API. |
| No blockchain | Out of scope by project decision. |
