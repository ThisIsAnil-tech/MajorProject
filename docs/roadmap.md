# Roadmap

| Phase | Scope | Status |
|---|---|---|
| 0 | Repo structure, SOS protocol + test vectors, CI | ✅ done |
| 1 | ML model: `.tflite` + preprocessing spec + evaluation | ❌ uploaded model fails the input-sensitivity check (see `ml/README.md`) |
| 2 | Backend core: auth, devices, contacts, SOS intake, SMS webhook, risk (weather), zones | ✅ done |
| 3 | Android MVP: audio detection, decision engine, internet tier, manual SOS | ✅ done (audio waits for a working model) |
| 4 | GPS analyzer, offline zones, SMS tier + pacing, gateway mode | ✅ done |
| 5 | Responder dashboard, notifications (SMS to contacts, FCM, WebSocket) | ⬜ |
| 6 | Mesh tier (Nearby Connections, A* relay, store-and-forward) | ⬜ |
| 7 | Full risk engine (news + history), real-device evaluation, polish | ⬜ |
| — | Deployment, report, demo | ⬜ |

Each phase ends with something that runs and is tested on real hardware where
applicable.
