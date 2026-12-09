<div align="center">

<img src="docs/images/logo.png" alt="GuardianTour logo" width="110" />

# GuardianTour

### Smart Tourist Safety & Incident Response System

**Edge-AI distress detection on the phone · Internet → SMS → mesh alert delivery**

[![CI](https://github.com/ThisIsAnil-Tech/MajorProject/actions/workflows/ci.yml/badge.svg)](https://github.com/ThisIsAnil-Tech/MajorProject/actions/workflows/ci.yml)
![Android](https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?logo=kotlin&logoColor=white)
![TensorFlow Lite](https://img.shields.io/badge/On--device%20AI-TensorFlow%20Lite-FF6F00?logo=tensorflow&logoColor=white)
![FastAPI](https://img.shields.io/badge/Backend-FastAPI%20%2B%20MongoDB-009688?logo=fastapi&logoColor=white)
![React](https://img.shields.io/badge/Dashboard-React%20%2B%20TypeScript-61DAFB?logo=react&logoColor=black)

*When the network goes quiet, GuardianTour keeps listening — and keeps trying.*

[Brochure (PDF)](docs/brochure/GuardianTour_Brochure.pdf) ·
[Architecture](docs/architecture.md) ·
[SOS protocol](docs/sos-protocol.md) ·
[Mesh](docs/mesh.md) ·
[API](docs/api.md)

</div>

---

## 💡 The problem

A trekker slips into a ravine in the Western Ghats. They are hurt, maybe unconscious, and there is no mobile data.
Most safety apps need **a button press** and **a live network**, and both are missing exactly when help is needed most.

## ✅ What GuardianTour does

GuardianTour is an Android app, backend and responder dashboard that:

1. **Notices danger on its own.** An on-device TensorFlow Lite model listens for **screams and breaking glass**. The GPS spots an **abnormal long stop** in a risky zone.
2. **Judges the place.** A risk engine scores every zone from 0 to 100 using **weather, news and past incidents**. The riskier the zone, the more sensitive the phone becomes.
3. **Gets the word out.** A confirmed SOS goes out over the first channel that works: **internet**, then **SMS**, then a **phone-to-phone mesh** that hops through nearby phones (A\*-guided) until one has signal.

> Audio never leaves the phone. Only the decision (trigger, confidence, location, risk) is sent, in a signed message.

## 🧭 How it works

```mermaid
flowchart LR
    A[🎙️ Mic + 📍 GPS] --> B[Edge AI on the phone<br/>log-Mel → TFLite<br/>GPS stop counter]
    R[(Risk engine<br/>weather · news · history)] -. "risk → threshold θa" .-> C
    B --> C{2 of last 3 windows ≥ θa<br/>or stop limit reached<br/>or 3 s SOS hold}
    C -->|10 s to cancel| D[Signed SOS]
    D --> T1[Tier 1 · Internet]
    D -.->|timeout| T2[Tier 2 · SMS]
    D -.->|no signal| T3[Tier 3 · Mesh relay]
    T1 --> S[Backend · FastAPI + MongoDB]
    T2 --> S
    T3 --> S
    S --> W[🖥️ Responder dashboard]
    S --> E[📱 Emergency contacts]
```

**Adaptive threshold:** θa = 0.75 − 0.40 × risk / 100. A safe zone (risk 0) needs a score of 0.75. A very risky zone (risk 100) reacts at 0.35.

<details>
<summary><b>Architecture diagram</b></summary>
<br/>
<img src="docs/images/architecture.png" alt="Three-layer architecture: device, communication, backend" width="640" />
</details>

## 📱 Screenshots

| Safety Hub | Risk score | Mesh network | SOS countdown | Login | Settings |
|:---:|:---:|:---:|:---:|:---:|:---:|
| <img src="docs/images/app-hub.jpg" width="130" /> | <img src="docs/images/app-risk.jpg" width="130" /> | <img src="docs/images/app-mesh.jpg" width="130" /> | <img src="docs/images/app-countdown.jpg" width="130" /> | <img src="docs/images/app-login.jpg" width="130" /> | <img src="docs/images/app-settings.jpg" width="130" /> |

**Responder dashboard: a relayed SOS, hop by hop**

<img src="docs/images/dashboard-mesh.jpg" alt="Dashboard showing the mesh path of a relayed SOS" width="100%" />

| Live alerts | Statistics |
|:---:|:---:|
| <img src="docs/images/dashboard-live.jpg" width="420" /> | <img src="docs/images/dashboard-stats.jpg" width="420" /> |

<sub>Sample data from the automated end-to-end run. The map is an illustrative map of Bengaluru.</sub>

## 📊 Results (project report)

| What we measured | Result |
|---|---|
| Audio window accuracy (leakage-free test split) | **86.8 %** · ROC-AUC 0.856 (energy detector: 0.674) |
| False alarms, single window → 2-of-3 confirmation | **18.8 % → 6.2 %** |
| GPS stop detector vs. fixed 20-min timer | **77.7 %** vs 68.5 % accuracy · 100 % recall on stops ≥ 25 min |
| Time per audio window on real phones | **25–31 ms** |
| Scream → alert on the dashboard | **5.49 s** mean (30 runs) |
| Delivery with no direct signal: mesh vs SMS only | **41.4 %** vs 18.4 % |
| Battery, audio + GPS on | **≈ 4.3 % per hour** |
| Functional test cases | **9 of 11** passed (2 shown live at the demo) |

> **Audio model status:** a new **loudness-aware** model is being trained with
> [`ml/retrain_distress_model.py`](ml/retrain_distress_model.py) ([Colab notebook](ml/retrain_colab.ipynb)), so that silence,
> fans and beeps are no longer mistaken for screams. See [`ml/README.md`](ml/README.md).

## 🧰 Tech stack

| Part | Built with |
|---|---|
| 📱 Android app | Kotlin, Jetpack Compose, foreground service, osmdroid maps, WorkManager |
| 🧠 On-device AI | LiteRT (TensorFlow Lite), 64-band log-Mel features in Kotlin, loudness gate, 2-of-3 rule |
| 📡 Communication | Google Nearby Connections (mesh), Android SMS + gateway phone, HMAC-signed SOS |
| ⚙️ Backend | Python, FastAPI, MongoDB 7, JWT + bcrypt, WebSocket live feed |
| 🌦️ Risk data | Open-Meteo weather, GDELT news, incident history |
| 🖥️ Dashboard | React, TypeScript, Vite, Leaflet + OpenStreetMap |
| 🧪 ML & testing | TensorFlow / Keras, librosa, ESC-50, pytest, JUnit, Robolectric, Playwright |

## 🗂️ Repository layout

| Folder | What's inside |
|---|---|
| [`mobile/`](mobile/README.md) | Android app: detection, decision engine, signed SOS, SMS tier, gateway phone, mesh tier, field-test log |
| [`backend/`](backend) | FastAPI + MongoDB: SOS intake for all tiers, risk engine, zones ([API](docs/api.md)) |
| [`dashboard/`](dashboard/README.md) | Responder / admin web dashboard: live map, triage, mesh path, zones, statistics |
| [`ml/`](ml/README.md) | Audio model (`.tflite` + config), training scripts and Colab notebook |
| [`evaluation/`](docs/evaluation.md) | Turns field-test logs into latency, battery and mesh tables |
| [`shared/`](shared) | Cross-language contract files (SOS test vectors) |
| [`docs/`](docs) | Architecture, SOS protocol, mesh, SMS gateway, evaluation, roadmap, brochure |
| `Documentation/` | Conference paper and patent draft |

## 🚀 Quick start

### 1 · Backend + dashboard with Docker (easiest)

Needs Docker Desktop (Windows / macOS) or Docker Engine (Linux).

```bash
docker compose up -d --build
docker compose exec backend python -m scripts.create_admin "Admin" +919900000000
```

- **Dashboard:** http://localhost:8080 (log in with the admin you just created)
- **Phones:** in the app, open **Custom** and set the server to `http://<your-laptop-ip>:8000`
- **Logs:** `docker compose logs -f backend` · **Stop:** `docker compose down` (data stays in the `mongo-data` volume)

These are safe defaults for testing. For a real deployment, copy `backend/.env.example` to `backend/.env`, set real secrets and `APP_ENV=production`.

### 2 · Android app

```bash
cd mobile
./gradlew assembleDebug        # → app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest    # unit + feature-match tests
```

Every CI run also uploads a ready-to-install `app-debug-apk` artifact.

### 3 · Backend without Docker

```bash
cd backend
python3 -m venv .venv && .venv/bin/pip install -r requirements-dev.txt
cp .env.example .env
docker run -d --name gt-mongo -p 27017:27017 mongo:7
.venv/bin/python -m scripts.create_admin "Admin" +919900000000
.venv/bin/uvicorn app.main:app --reload
.venv/bin/pytest
```

### 4 · Dashboard dev server

```bash
cd dashboard && npm install && npm run dev     # http://localhost:5173 (backend on :8000)
```

### 5 · Retrain the audio model

Open [`ml/retrain_colab.ipynb`](ml/retrain_colab.ipynb) in Google Colab, or:

```bash
pip install librosa soundfile scikit-learn tensorflow
python ml/retrain_distress_model.py --data dataset/ --out out/ --esc50
python ml/retrain_distress_model.py --try out/ my_recording.wav    # what the app would do, second by second
```

## 🎓 Team

Project Phase II (22AIM74) · Department of Artificial Intelligence & Machine Learning,
**New Horizon College of Engineering**, Bengaluru

| Name | USN |
|---|---|
| Anil. A | 1NH23AI019 |
| Bhuvana. G | 1NH24AI400 |
| Tanish Furqan | 1NH24AI414 |

**Guide:** Dr. Sanjeev P Kaulgud, Associate Professor · **HOD:** Dr. Vandana C P

📄 Paper accepted at **ICOIICS 2026** (NCIT, Lalitpur, Nepal) · 📜 Patent filed (Aug 2026)

**Creator contact:** ✉️ thisisaniltech@gmail.com · 🐙 [github.com/ThisIsAnil-Tech](https://github.com/ThisIsAnil-Tech/) · 💼 [linkedin.com/in/anil-a-tech](https://linkedin.com/in/anil-a-tech/)

## ⚠️ Safety notice

GuardianTour **supports, and does not replace**, official emergency services.
In India, always call **112** in an emergency.
