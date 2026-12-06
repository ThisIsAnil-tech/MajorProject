# Roadmap

| Phase | Scope | Status |
|---|---|---|
| 0 | Repo structure, SOS protocol + test vectors, CI | ✅ done |
| 1 | ML model: `.tflite` + preprocessing spec + evaluation | ❌ uploaded model fails the input-sensitivity check (see `ml/README.md`) |
| 2 | Backend core: auth, devices, contacts, SOS intake, SMS webhook, risk (weather), zones | ✅ done |
| 3 | Android MVP: audio detection, decision engine, internet tier, manual SOS | ✅ done (audio waits for a working model) |
| 4 | GPS analyzer, offline zones, SMS tier + pacing, gateway mode | ✅ done |
| 5 | Responder dashboard, live updates (WebSocket), SMS to emergency contacts via the gateway phone, statistics, staff admin | ✅ done (FCM push not used: responders use the web dashboard) |
| 6 | Mesh tier (Nearby Connections, A* relay, store-and-forward) — see [mesh.md](mesh.md) | ✅ done in code + simulation + real-backend test; real multi-phone test in Phase 7 |
| 7 | Full risk engine (news + history), field-test logging + analysis, zone risk panel — see [evaluation.md](evaluation.md) | ✅ done in code + tests; real-device field test is run by the team |
| — | Deployment, report, demo | ⬜ |

Each phase ends with something that runs and is tested on real hardware where
applicable.
