# Responder dashboard (React)

Web app for responders and admins: live alert map, alert actions, history,
high-risk zone editor, statistics and staff management. Tourists use the mobile app
and are refused here.

Stack: React 19 + TypeScript + Vite, Leaflet with OpenStreetMap tiles. No chart
library — the statistics charts are plain SVG.

## Run (development)

Backend running on `http://127.0.0.1:8000` (see `backend/README.md`), and an admin:

```bash
cd backend && python -m scripts.create_admin "Your Name" +919900000000
```

```bash
cd dashboard && npm install && npm run dev
```

Open http://localhost:5173. The dev server proxies `/api` (HTTP + WebSocket) to the
backend; point it elsewhere with `GT_BACKEND_URL=http://host:8000 npm run dev`.

## Pages

| Page | What it does |
|---|---|
| Live alerts | Summary tiles (open, in progress, via mesh, oldest open). Open/acknowledged alerts on a map, newest first. A new SOS appears instantly (WebSocket), plays an alarm, flashes, changes the tab title and shows a desktop notification (if allowed). Click → details: call button, trigger + confidence, location ± accuracy, risk, battery, every delivery (internet/SMS/mesh), contact SMS state, log. **Mesh path**: for an alert relayed by other phones, the map draws tourist (SOS) → numbered relays → the phone that uploaded it, with direction arrows, and the panel lists every hop with position (≈100 m), time, gap and total time/distance (History shows the same path on a small map). Actions: Acknowledge (assigns to you), Resolve, False alarm, with a note. Reconnects automatically and reloads anything missed. |
| History | Latest 500 alerts, filter by status/trigger, search name/phone. |
| Risk zones | Draw a zone by clicking the map; set its risk floor and active flag. Admins edit; responders view. Phones download zones for offline use. |
| Statistics | Open now, totals, median time to acknowledge/resolve, contact-SMS outcomes, alerts per day (hover for values, or table view), breakdown by trigger, first channel and outcome, mesh hops of the first copy (0/1/2/3+), median time from phone to server per channel. 7/30/90-day range. |
| Staff (admin) | Add responders/admins, disable or re-enable accounts (takes effect immediately). |

## Production build

```bash
npm run build          # → dist/
```

Serve `dist/` from any static host. If the API is on another origin, build with
`VITE_API_URL=https://api.example.org npm run build` and add the dashboard origin to
the backend's `CORS_ORIGINS`. Use HTTPS/WSS: the WebSocket carries the login token.

Map tiles come from the public OpenStreetMap server, which is fine for a project or
demo; heavy use needs your own tile server or a tile provider (OSM tile usage policy).

## Browser end-to-end test

Runs the built dashboard in headless Chromium against the real backend: logs in,
sends a signed SOS like a phone, checks it appears live with its contact SMS,
acknowledges and resolves it, draws a zone, checks the statistics and adds a staff member.

```bash
npm run build
E2E_ADMIN_PHONE=+919900000000 E2E_ADMIN_PASSWORD=... npm run e2e
```

Screenshots are written to `e2e/screenshots/`. CI runs this on every push.

## Third-party assets

* Inter font (`public/fonts/`) — SIL Open Font License 1.1, © The Inter Project Authors.
* Leaflet (BSD-2-Clause) and OpenStreetMap tiles (ODbL data, attribution shown on every map). The public OSM tile server is for light use; use your own tile server or a provider for a real deployment.
* Logo (`public/logo.png`, `public/favicon.png`) — the project's own logo, also used as the app icon.
