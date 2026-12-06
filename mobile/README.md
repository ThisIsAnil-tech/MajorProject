# GuardianTour Android app

Kotlin + Jetpack Compose, minSdk 26 (Android 8), target 36, compileSdk 37.2.

## What works (Phase 3)

| Feature | Where |
|---|---|
| Onboarding with privacy + "not a replacement for 112" notice | `ui/OnboardingScreen.kt` |
| Register / log in; phone registration → SOS signing key in Android Keystore-encrypted storage | `ui/AuthScreen.kt`, `data/Session.kt`, `data/SecureStore.kt` |
| Emergency contacts | `ui/ContactsScreen.kt` |
| Background monitoring (foreground service, mic + location) | `service/MonitoringService.kt` |
| Audio: 1 Hz windows → log-Mel (matches librosa) → `.tflite` | `audio/` |
| Model self-test: refuses a model whose output ignores its input | `audio/DistressClassifier.kt` |
| Decision rule: 2 of last 3 windows ≥ θ, θ = 0.75 − 0.40·risk/100, 60 s cooldown | `detection/DecisionEngine.kt` |
| 10 s cancellable countdown (full screen + lock screen + notification button) | `sos/SosManager.kt`, `ui/CountdownOverlay.kt` |
| Long-press SOS button, one-tap 112 dialer | `ui/HomeScreen.kt` |
| Signed SOS (protocol v1), persistent outbox, internet delivery with retries (WorkManager) | `protocol/`, `sos/` |
| Risk score refresh every 15 min (adaptive threshold) | `GuardianApp.kt` |
| "I'm safe" cancels a sent SOS | `sos/SosManager.kt` |
| GPS abnormal stoppage (paper Alg. 2): 60 s fixes, < 25 m moved, 20 checks (~20 min) inside a high-risk zone, 30 s countdown | `detection/GpsAnalyzer.kt` |
| High-risk zones cached on the phone (±0.5° around the user) for offline use | `geo/ZoneRepository.kt` |
| Tier selection internet → SMS (paper Eq. 9), SMS pacing, resend policy | `sos/CommunicationController.kt` |
| SMS gateway mode: forwards received SOS SMS to the server and sends emergency-contact SMS | `gateway/`, [guide](../docs/sms-gateway.md) |
| Tier 3 mesh: Nearby Connections, A*-guided next hop (paper Alg. 3 / Eq. 10), store-and-forward, ACKs, relaying for others | `mesh/`, [guide](../docs/mesh.md) |
| Field-test logging (latency, tiers, battery, inference, mesh) + export | `eval/`, [guide](../docs/evaluation.md) |

## Build

Needs JDK 17+ and the Android SDK (platform 37.2). In Android Studio just open `mobile/`.

```bash
cd mobile
./gradlew assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest    # unit tests
```

The trained model and its preprocessing config are bundled from `../ml/models/`.

## Try it on a real phone

1. Run the backend on your laptop so the phone can reach it (same Wi-Fi):
   ```bash
   cd backend && .venv/bin/uvicorn app.main:app --host 0.0.0.0 --port 8000
   ```
2. Install the APK: `adb install app/build/outputs/apk/debug/app-debug.apk`
3. In the app: **Settings → Server URL** = `http://<laptop-ip>:8000` (or build with
   `./gradlew assembleDebug -PapiBaseUrl=http://<laptop-ip>:8000`).
4. Create an account, add a contact, turn on **Automatic protection**, allow the permissions.
5. Settings → **Allow background running** (important on Xiaomi / OPPO / realme).

Plain `http://` is allowed so you can test against a laptop. Use `https://` for the deployed server.

## End-to-end test against a real backend

```bash
GT_BACKEND_URL=http://127.0.0.1:8000 ./gradlew testDebugUnitTest
```

`BackendIntegrationTest` registers a user, gets a device key, sends a Kotlin-signed SOS through the
real outbox/sender while logged out, sends the same SOS as SMS through the gateway webhook (must be
recognised as the same event), checks a tampered SOS is refused, cancels it, and reads the risk score.
`smsTierThroughGatewayAgainstRealBackend` runs the SMS chain: phone offline → SMS → gateway forward →
server stores it as an SMS-tier event → internet returns → the phone gets its confirmation, one event only.

## Audio model status

The bundled model (retrained 2026-12-06) passes the self-test, so audio detection switches on
with **Automatic protection**. Test results are in `ml/models/report.md`. `ModelFeaturesTest` checks
that the phone computes the same features as training. To replace the model, copy the new
`.tflite` + `model_config.json` into `ml/models/`, run `python ml/tools/gen_model_fixture.py`, rebuild.
