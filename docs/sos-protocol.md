# SOS Protocol (v1)

The single contract shared by the Android app, the backend, the SMS gateway and
mesh relays. Every SOS, whichever channel carries it, describes the same event
and carries the same signature, so the backend can verify and de-duplicate it
no matter how it arrived.

Reference implementation: `backend/app/protocol/sos_codec.py`.
Cross-language test vectors: `shared/test_vectors.json` (the Kotlin codec must
reproduce every vector byte-for-byte).

---

## 1. Fields

| Field | Type | Signed | Description |
|---|---|---|---|
| `v` | int | yes | Protocol version. Always `1`. |
| `sos_id` | UUID v4 | yes | Generated on the device when the SOS is created. Same ID on every tier and every retry. Used for de-duplication. |
| `user_id` | 24 hex chars | yes | The tourist's account ID (MongoDB ObjectId). |
| `lat`, `lon` | float | yes | WGS-84 degrees, **rounded to 5 decimals** (~1.1 m) before signing. |
| `accuracy_m` | int ≥ 0 | yes | GPS accuracy radius in metres (rounded). |
| `trigger` | enum | yes | `SCREAM`, `GLASS_BREAK`, `GPS_STOPPAGE`, `MANUAL`. |
| `confidence` | int 0–100 or null | yes | Model confidence ×100 for audio triggers; `null` for `GPS_STOPPAGE` and `MANUAL`. |
| `risk` | int 0–100 | yes | Zone risk score the device used when deciding. |
| `created_at` | int | yes | Unix time in **seconds** when the SOS was created on the device. |
| `sig` | string (16 chars) | — | Truncated HMAC, see §3. |
| `tier` | enum | no | `INTERNET`, `SMS`, `MESH` — the channel it arrived on. Set by the sender (internet/mesh) or by the backend (SMS). |
| `hop_count` | int ≥ 0 | no | Number of mesh relays the packet passed through. `0` when sent directly. |
| `relayed_by` | user_id or null | no | Account ID of the phone that uploaded a mesh-relayed packet. |
| `battery_pct` | int 0–100 or null | no | Optional, informational. |
| `route` | list or null | no | Mesh relays the copy passed through, in order: `{"node": "<per-session hex id>", "lat": .., "lon": .., "at_ms": <phone time, ms>}`. Informational; see §4.3. |

Unsigned fields can be changed by relays; signed fields cannot.

## 2. Canonical string

All signed fields joined with `;` in this exact order:

```
GT1;<id>;<user_id>;<lat>;<lon>;<acc>;<trig>;<conf>;<risk>;<ts>
```

| Part | Encoding |
|---|---|
| `GT1` | Literal: magic + protocol version 1. |
| `<id>` | The 16 UUID bytes, base64url, no padding → 22 chars. |
| `<user_id>` | 24 lower-case hex chars. |
| `<lat>`, `<lon>` | `n = floor(deg × 100000 + 0.5)` on IEEE-754 doubles (integer arithmetic from here, so every language agrees), then written as `[-]<abs(n) div 100000>.<abs(n) mod 100000, 5 digits>`, e.g. `12.93456`, `-0.50000`. Devices should send the already-rounded value in JSON. |
| `<acc>` | Decimal integer. |
| `<trig>` | One char: `S`=SCREAM, `G`=GLASS_BREAK, `P`=GPS_STOPPAGE, `M`=MANUAL. |
| `<conf>` | Decimal integer 0–100, or `-` when null. |
| `<risk>` | Decimal integer 0–100. |
| `<ts>` | Decimal integer unix seconds. |

All characters are in the GSM-7 basic set, so one SMS (160 chars) is enough.

## 3. Signature

```
sig = base64url_nopad( HMAC-SHA256(device_key, utf8(canonical)) [0:12] )   → 16 chars
```

* `device_key` is 32 random bytes issued by the backend when the phone is
  registered (`POST /devices`), stored on the phone in Android Keystore-backed
  encrypted storage, and stored server-side to verify signatures.
* The signature lets the backend trust an SOS even when it arrives through an
  SMS gateway or a stranger's phone (mesh), which cannot attach a login token.
* 96-bit truncated HMAC: forging one is computationally infeasible.

## 4. Wire formats

### 4.1 Internet (Tier 1) and mesh upload — JSON

`POST /api/v1/sos`

```json
{
  "v": 1,
  "sos_id": "6f1c2a9e-5b7d-4c3e-9a10-2b3c4d5e6f70",
  "user_id": "65f1a2b3c4d5e6f708192a3b",
  "lat": 12.93456, "lon": 77.69123, "accuracy_m": 8,
  "trigger": "SCREAM", "confidence": 91, "risk": 62,
  "created_at": 1765000000,
  "sig": "UDSpt7McED9pYgVu",
  "tier": "INTERNET", "hop_count": 0, "relayed_by": null, "battery_pct": 54
}
```

### 4.2 SMS (Tier 2)

```
<canonical>;<sig>
```

Example (117 chars; vector `scream_bengaluru` from `shared/test_vectors.json`):

```
GT1;bxwqnlt9TD6aECs8TV5vcA;65f1a2b3c4d5e6f708192a3b;12.93456;77.69123;8;S;91;62;1765000000;UDSpt7McED9pYgVu
```

The SMS goes to the gateway number; the gateway forwards it to
`POST /api/v1/sms/inbound`. The backend parses it, sets `tier=SMS`,
`hop_count=0`.

### 4.3 Mesh (Tier 3)

Mesh packets carry the JSON of §4.1 plus a relay header:

```json
{ "type": "SOS", "ttl": 8, "path": ["a1b2", "c3d4"], "sos": { ...§4.1... } }
```

* `ttl` starts at 8 and is decremented per hop; the packet is dropped at 0.
* `path` holds short per-session relay IDs (not account IDs) to prevent loops.
* Each relay increments `sos.hop_count` and sets `sos.tier = "MESH"` (so a packet
  uploaded by the second phone it reached has `hop_count = 2`).
* A relay that has internet uploads the `sos` object to `POST /api/v1/sos`
  with its own login token and sets `relayed_by` to its own user ID; if it has
  only cellular, it sends the §4.2 SMS.
* Each relay also appends itself to `sos.route` (`node` = its per-session ID, its
  position rounded to 3 decimals ≈ 100 m or `null` without a fix, `at_ms` = when it
  received the packet). The dashboard draws this as the hop path.
  `route` is **not signed**: a relay could fake entries, so it is for visualisation
  and evaluation only. `at_ms` comes from each phone's own clock, so per-hop times
  can be off by the clock difference between phones. The server keeps `route` only
  for mesh uploads, rounds positions again, and drops a malformed `route` rather than
  rejecting the SOS.
* Relays never modify signed fields.

Delivery acknowledgement, sent back along the mesh by the relay that uploaded it
(and by anyone who already knows), so relays stop carrying it:

```json
{ "type": "ACK", "sos_id": "6f1c2a9e-..." }
```

ACKs are not authenticated: they only stop relaying. The originating phone keeps the
SOS pending until it gets the server's own confirmation.

Neighbour advertisement (for A*-guided relay choice, paper Eq. 10):

```json
{ "type": "HELLO", "has_connectivity": false, "hops_to_gateway": 2 }
```

Relay cost for neighbour `n`: `cost(n) = hop_count + h(n)`, where
`h(n) = 0` if `n.has_connectivity`, else `n.hops_to_gateway + 1`. Unknown →
treated as `8` (the TTL).

## 5. Backend acceptance rules

1. Parse and validate ranges. Reject malformed input with `422`.
2. Look up the device key(s) of `user_id`; verify `sig` against the
   canonical string with a constant-time comparison. Reject with `401`.
3. `created_at` must be at most **5 minutes in the future** and at most
   **24 hours old** (mesh store-and-forward can delay delivery). Reject `422`.
4. De-duplicate on `sos_id`: the first arrival creates the event; later
   arrivals (other tiers, retries, other relays) are recorded as extra
   deliveries on the same event and return `200` with `"duplicate": true`.
5. Rate limit: 10 SOS per minute per `user_id` (paper §IV-G).
