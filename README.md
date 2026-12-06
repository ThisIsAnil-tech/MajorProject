# GuardianTour — Connectivity-Independent Edge-AI Tourist Safety

Autonomous distress detection on the phone (audio + GPS) with a multi-tier
**Internet → SMS → mesh** emergency fallback. Implementation of the paper in
`Documentation/EdgeAI_IEE_Conference.pdf` (blockchain layer out of scope).

## Repository layout

| Folder | What it is | Status |
|---|---|---|
| `ml/` | The trained `.tflite` distress classifier and its preprocessing spec | retrained, passes self-test (see `ml/README.md`) |
| `backend/` | FastAPI + MongoDB: SOS intake (all tiers), risk engine (history + weather + news), zones ([API](docs/api.md)) | done through Phase 7 |
| `mobile/` | Android app (Kotlin): detection, decision engine, signed SOS, SMS tier, gateway phone, mesh tier, field-test logging ([guide](mobile/README.md)) | done through Phase 7 |
| `dashboard/` | Responder/admin web dashboard: live map, alert actions, zones, statistics ([guide](dashboard/README.md)) | done |
| `evaluation/` | Turns exported field-test logs into latency / battery / mesh tables ([guide](docs/evaluation.md)) | done |
| `shared/` | Cross-language contract files (SOS test vectors) | done |
| `docs/` | Architecture, SOS protocol, mesh, evaluation, roadmap | done |
| `Documentation/` | Conference paper and patent draft | — |
| `Prototype/` | Early static UI mock-up (not functional, kept for reference) | legacy |

Start with [`docs/architecture.md`](docs/architecture.md), [`docs/mesh.md`](docs/mesh.md),
[`docs/sos-protocol.md`](docs/sos-protocol.md), [`docs/evaluation.md`](docs/evaluation.md) and
[`docs/roadmap.md`](docs/roadmap.md).

## Run everything with Docker (easiest)

Needs Docker Desktop (Windows/macOS) or Docker Engine (Linux).

```bash
docker compose up -d --build
docker compose exec backend python -m scripts.create_admin "Admin" +919900000000
```

* Phones (app → Settings → Server URL): `http://<laptop-ip>:8000`
* Dashboard: http://localhost:8080 (log in with the admin)
* Logs: `docker compose logs -f backend` · Stop: `docker compose down` (data is kept in the `mongo-data` volume)

Uses safe-for-testing defaults. For a real deployment copy `backend/.env.example` to
`backend/.env` and set real secrets and `APP_ENV=production`.

## Backend quick start

```bash
cd backend
python3 -m venv .venv && .venv/bin/pip install -r requirements-dev.txt
cp .env.example .env            # then edit secrets
.venv/bin/python -m scripts.create_admin "Admin" +919900000000
docker run -d --name gt-mongo -p 27017:27017 mongo:7
.venv/bin/uvicorn app.main:app --reload
.venv/bin/pytest
```

## Dashboard quick start

```bash
cd dashboard && npm install && npm run dev     # http://localhost:5173, backend on :8000
```

## Safety notice

This system supplements, and does not replace, official emergency services.
In India, call **112**.
