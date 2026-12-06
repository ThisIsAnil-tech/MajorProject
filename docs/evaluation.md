# Field evaluation guide

How to collect the numbers for the paper's evaluation on **real phones**, and how
to turn the logs into tables. Everything below comes from the app's own logs, so
the numbers are measured, not estimated.

> Safety: never test by sending an SOS to real emergency contacts or calling 112.
> Use test contacts (team members' phones), tell your responders it is a test, and
> mark every test event **False alarm** on the dashboard afterwards.

## 1. Turn logging on

On every test phone: **Settings → Field test (evaluation) → Record field-test log**.

The app then appends one JSON line per event to a private file (rotated at 10 MB):

| `k` | When |
|---|---|
| `device` | logging switched on (model, Android version, app version) |
| `battery` | every 5 min while monitoring, and every 15 min otherwise (%, charging, audio/GPS/mesh on, screen on) |
| `inference` | each audio window: inference time in ms, distress probability |
| `detection` | the decision rule fired (audio) or GPS stoppage fired |
| `countdown_start` / `countdown_cancelled` | countdown shown / user cancelled |
| `sos_created` | SOS signed and put in the outbox (start of the latency clock) |
| `internet_failed`, `sms_sent`, `mesh_handoff` | tier failover steps |
| `sos_confirmed` | the server confirmed the SOS (end of the latency clock), with the tier |
| `mesh_*` | mesh connections, packets received, forwarded, uploaded, ACKs |
| `monitoring_start` / `monitoring_stop` | background monitoring on/off |

Every line has `t` (wall clock, ms) and `m` (`elapsedRealtime`, ms). Latencies use
`m`, so a clock change during the test does not distort them.

To collect: **Export log** (share to Drive, email or `adb pull`), then **Clear log**
before the next experiment.

## 2. Experiments (match the paper's protocols)

Record the phone model, Android version, network operator, and place for each run.

### E1 — SOS delivery latency per tier (n ≥ 30 each)
1. Internet tier: mobile data on. Long-press SOS 30 times, at least 1 minute apart.
   Mark each one False alarm on the dashboard.
2. SMS tier: turn mobile data and Wi-Fi off (airplane mode, then SIM back on), with
   a gateway phone running ([sms-gateway.md](sms-gateway.md)). 30 SOS.
   Re-enable data afterwards so the phone receives its confirmations.
3. Mesh tier: see E4.

Latency = `sos_created` → `sos_confirmed` on the same phone. For the SMS tier this
includes the time until the phone is back online and fetches its confirmation.
For the time the **server** received an SMS-tier SOS, use the event's `received_at`
minus `created_at` from the dashboard export.

### E2 — tier failover
Start an SOS with data on, then switch data off before it is confirmed (or use a
SIM with no data balance). The log should show `internet_failed` → `sms_sent`,
and with no SIM/signal → `mesh_handoff`. Count how often each step happened as
designed.

### E3 — battery drain per operating mode
At least 3 hours per mode, unplugged, screen mostly off, same phone:
* monitoring off (baseline)
* monitoring on (audio + GPS)
* monitoring on + mesh relay on

The report uses only unplugged stretches of at least 30 minutes and gives %/hour
per mode. Start each run above 80 % and keep other apps the same between runs.

### E4 — mesh pilot (2–3 phones)
* Phone A: no SIM / airplane mode with Bluetooth on (the tourist).
* Phone B: relay only, also offline, placed between A and C.
* Phone C: online (internet).

All three: logged in, **Relay SOS for others** on, Nearby permissions granted.
Place them so A cannot reach C directly (test outdoors; Bluetooth range is
typically tens of metres but varies a lot). Send SOS from A. Expect on the
dashboard: tier MESH, `hop_count` 2, `relayed_by` C. Record the success rate, and the
end-to-end time as the event's `received_at` − `created_at` (the two come from
different phones' clocks, so this is accurate to about a second). The report also gives
the `mesh_handoff` → `mesh_ack` time measured on A alone.

The mesh code has passed simulation and a real-backend test, but
it has **not yet been tried on real phones**. Its Android permissions and
Nearby behaviour must be confirmed in this pilot.

### E5 — GPS stoppage false alarms
Create a test high-risk zone around a place you will be (dashboard → Zones), carry
the phone through it normally for several hours. Every `detection` with
`trigger: GPS_STOPPAGE` while you were actually moving is a false alarm. Then stand still
inside the zone for 20+ minutes to confirm a true trigger shows the 30 s countdown.

### E6 — audio detection
Only after the retrained model passes the app's self-test (home screen shows
"Listening"). Play the held-out test clips from a speaker at fixed distances
(0.5 m, 2 m, 5 m) and record true/false positives; leave the phone in a pocket in
normal surroundings for several hours to count false alarms per hour.
`inference` lines give on-device inference time.

## 3. Analysis

```bash
python evaluation/fieldlog_report.py phoneA.jsonl phoneB.jsonl phoneC.jsonl --markdown
```

Python 3.10+, standard library only. Outputs:
* SOS latency per tier: n, mean, median, p95 (linear interpolation, same as numpy's
  default), max
* mesh hand-off → ACK latency
* battery drain %/h per mode
* inference time; counts of detections, countdowns and cancellations

`--json` prints the raw numbers for your own plots.

Report results with n and the conditions (phone, network, place). With n = 30 a p95
is a rough estimate, so say so.
