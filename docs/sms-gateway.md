# SMS tier (Tier 2) and the gateway phone

When a tourist's phone has **no internet but has cellular signal**, the app sends the SOS
as one SMS (≈110–120 characters, signed — see `sos-protocol.md` §4.2) to the
**gateway number**. A spare Android phone with that SIM runs GuardianTour in
**gateway mode** and forwards every SOS SMS to the server. The same phone also **sends**
the alert SMS to tourists' emergency contacts. No paid SMS provider is needed.

```
Tourist phone ──SMS──► Gateway phone (SIM, has internet) ──HTTPS──► POST /api/v1/sms/inbound
 (no internet)          GuardianTour, gateway mode on        X-Gateway-Token: <SMS_GATEWAY_TOKEN>
```

## Set up

1. **Server** `.env`:
   ```
   SMS_GATEWAY_TOKEN=<long random string>
   SMS_GATEWAY_NUMBER=+91XXXXXXXXXX     # the gateway phone's SIM number
   ```
   Apps fetch the number from `GET /api/v1/config` and cache it for offline use.
2. **Gateway phone** (Android 8+, SIM with SMS, Wi-Fi or data, kept on charge):
   install the APK → Settings → server URL → **"This phone is the SMS gateway"** →
   allow SMS permission → paste the gateway token → Save token →
   **Allow background running**. You do not need to log in on the gateway phone.
3. Test: on another phone turn mobile data and Wi-Fi off (keep cellular), hold the SOS button.
   The gateway's Settings screen shows "forwarded SOS from …" and the alert appears on the server.

## Outbound: SMS to emergency contacts

```
Server queue (sms_outbound) ◄──GET /api/v1/sms/outbound── Gateway phone ──SMS──► contact
                           ──POST …/{id}/result (ok / error)──►
```

In gateway mode a foreground service ("GuardianTour SMS gateway" notification) polls every
15 s, sends each message (long texts as multipart SMS), and reports the result. A failed
message is offered again, up to 3 attempts; the dashboard shows each contact's state
(waiting / sent / failed). The phone keeps ≥ 3 s between sends and ≤ 25 per 30 min, under
Android's default limit. Turning gateway mode on asks for both SEND_SMS and RECEIVE_SMS.

Cost note: contact SMS are sent from the gateway SIM, so use a plan with enough SMS
(Indian prepaid plans typically include 100 SMS/day; check yours).

## How the tourist's phone decides (paper Eq. 9)

| Situation | What happens |
|---|---|
| Internet works | Sent over HTTPS (6 s timeout so a dead connection fails over fast). |
| No internet / server unreachable / server error | One SMS copy to the gateway number. |
| Still no internet confirmation | SMS copy re-sent every 15 min, at most 3 copies. |
| Internet returns | Sent over HTTPS too; the server recognises the duplicate and the app shows "Delivered (first via sms)". |
| Bad signature (401) / invalid (422) | Marked rejected; never re-sent. |

**SMS pacing.** Android limits how many SMS one app may send (default 30 per 30 min; the paper
saw 10 of 31 rapid sends held back). The app keeps ≥ 5 s between sends and ≤ 20 per 30 min.

**Gateway reliability.** Received SOS SMS are written to disk first and forwarded by a
WorkManager job that retries until the server answers. A wrong gateway token is detected and
shown in Settings; the queued SMS are kept until it is fixed.

## Limits (be honest in the report)

* The tourist's phone cannot know whether the SMS reached the server until it has internet again.
* SMS needs cellular coverage; with none at all the mesh tier (Phase 6) is the fallback.
* Google Play restricts SMS permissions; distribute the APK directly for the project.
