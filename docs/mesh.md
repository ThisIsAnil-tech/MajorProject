# Mesh tier (Tier 3)

When a tourist's phone has **no internet and no SMS** (no signal, or no gateway number),
the SOS hops from phone to phone over Bluetooth/Wi-Fi until it reaches a phone that has
internet, which uploads it. Implementation: `mobile/.../mesh/`.

```
 Tourist A (no signal) ──BT/Wi-Fi──► Hiker B (no signal) ──BT/Wi-Fi──► Ranger C (4G) ──HTTPS──► server
      originate()                       relay, hop 1                     relay, hop 2, uploads
      ◄────────────────────────────── ACK ◄─────────────────────────────── ACK
```

## How it works

| Part | What it does |
|---|---|
| `NearbyMesh` | Google Nearby Connections, strategy `P2P_CLUSTER`: every phone advertises and discovers at once; no internet or pairing needed. Only the phone with the smaller node id dials, so two phones do not race. Connections are accepted automatically (packets are signed SOS). |
| `MeshRouter` | Pure Kotlin, unit-tested. HELLO / SOS / ACK packets (`docs/sos-protocol.md` §4.3). |
| `MeshService` | Foreground service (type `connectedDevice`) that keeps the radio on while monitoring runs with **Help nearby tourists** on, and while this phone still holds an undelivered SOS. |

**Next hop — paper Algorithm 3 / Eq. 10.** Each phone advertises `has_connectivity`
and `hops_to_gateway` (distance-vector: 0 with internet, else best neighbour + 1). A
packet goes to the neighbour with the lowest `cost(n) = hop_count + ĥ(n)`, where
`ĥ(n) = 0` if `n` has internet, else `n.hops_to_gateway + 1` (unknown = TTL = 8).

**Store-and-forward.** Every phone keeps the packets it carries on disk (they survive
restarts) until an ACK arrives or the SOS is 24 h old (the server's acceptance window).
If the chosen neighbour does not answer with an ACK within 60 s, the next-best untried
neighbour gets it. A phone that walks into signal later uploads what it carries.

**Safety rules.** TTL 8 and the `path` list stop loops; relays never change signed
fields (the server rejects anything forged); a phone holds at most 200 packets
(finished ones are evicted first, never its own); packets over 4 KB are ignored.

**Tier choice (Eq. 9).** The phone tries internet → SMS → mesh in that order. It hands
its own SOS to the mesh only when no SMS copy could be sent. A mesh ACK is shown
("a nearby phone reports it delivered your SOS") but the SOS stays pending until the
phone itself gets the server's confirmation, because an ACK from a stranger cannot be verified.

**Relaying via SMS.** A relay without internet but with a gateway number also sends the
SOS by SMS (once), and keeps carrying it until someone uploads it over the internet.

## Results

### Simulation — `MeshSimulationTest` (real `MeshRouter`, simulated radio)

500 random deployments per row, seed 42, 1.5 km × 1.5 km area, 80 m phone-to-phone
range, ~20 % of the area with signal, people walk up to 50 m/min for 30 min, the
person in distress does not move. **These are our assumptions, not the paper's**, so
the numbers are not directly comparable to the paper's 41.4 % / 18.4 %.

| Phones with the app | SMS/internet alone | + mesh, immediately | + mesh, within 30 min |
|---|---|---|---|
| 40  | 8.8 % | 9.6 %  | 17.0 % |
| 100 | 7.6 % | 9.6 %  | 34.0 % |
| 200 | 9.4 % | 13.8 % | 65.8 % |

Reading: with few phones around, an immediate multi-hop path is rare; most of the gain
comes from **store-and-forward** — someone walks past, carries the SOS, and uploads it
when they reach signal. The mesh only helps where other app users are.

### Real backend — `BackendIntegrationTest.meshRelayUploadsToRealBackend`

Three simulated phones (A → B → C) with the real backend: the event is stored as tier
`MESH`, `hop_count` 2, `relayed_by` = the relay's account, and A receives the ACK.

### Still to do on real phones (Phase 7)

The radio layer (`NearbyMesh`) compiles against Play services Nearby 19.5.1 but has not
been run here: this build machine has no phones or emulator. Test with 2–3 Android
phones: turn Wi-Fi/data off on A and B, keep C online, raise an SOS on A, and measure
discovery time, connection time and delivery latency for the report.

## Permissions

Android 12+: Nearby devices (Bluetooth scan/advertise/connect); Android 13+: also
Nearby Wi-Fi devices; Android 11 and older: location. They are asked together with the
other permissions when monitoring is switched on. Bluetooth must be on. Relaying costs
extra battery; it can be switched off in Settings ("Relay SOS for others").
