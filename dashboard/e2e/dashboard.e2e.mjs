// End-to-end test: the real dashboard in a real browser against the real backend.
//
//   backend running (uvicorn) + an admin account, then from dashboard/:
//   E2E_ADMIN_PHONE=+91... E2E_ADMIN_PASSWORD=... npm run build && npm run e2e
//   (E2E_TILES=1 loads real OpenStreetMap tiles for nicer screenshots; off by default)
//
// It serves dist/ with `vite preview` (which proxies /api to GT_BACKEND_URL),
// sends a signed SOS like a phone would, and checks that it appears live, that
// contact SMS are queued, and that acknowledge / resolve work. Screenshots go to
// e2e/screenshots/.
import { spawn } from "node:child_process";
import { createHmac, randomUUID } from "node:crypto";
import { mkdirSync, readFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { chromium } from "playwright";

const here = dirname(fileURLToPath(import.meta.url));
const BACKEND = process.env.GT_BACKEND_URL ?? "http://127.0.0.1:8000";
const PORT = 4173;
const APP = `http://127.0.0.1:${PORT}`;
const ADMIN_PHONE = process.env.E2E_ADMIN_PHONE;
const ADMIN_PASSWORD = process.env.E2E_ADMIN_PASSWORD;
const SHOTS = join(here, "screenshots");
mkdirSync(SHOTS, { recursive: true });

if (!ADMIN_PHONE || !ADMIN_PASSWORD) {
  console.error("Set E2E_ADMIN_PHONE and E2E_ADMIN_PASSWORD (create one with backend/scripts/create_admin.py)");
  process.exit(2);
}

// ---- SOS protocol v1 signer (third implementation; checked against shared/test_vectors.json) ----
const CODE = { SCREAM: "S", GLASS_BREAK: "G", GPS_STOPPAGE: "P", MANUAL: "M" };
const b64url = (buf) => Buffer.from(buf).toString("base64url");
const coord = (v) => {
  const n = Math.floor(v * 100000 + 0.5);
  const a = Math.abs(n);
  return `${n < 0 ? "-" : ""}${Math.floor(a / 100000)}.${String(a % 100000).padStart(5, "0")}`;
};
const uuidBytes = (u) => Buffer.from(u.replace(/-/g, ""), "hex");
function canonical(f) {
  return [
    "GT1", b64url(uuidBytes(f.sos_id)), f.user_id, coord(f.lat), coord(f.lon), String(f.accuracy_m),
    CODE[f.trigger], f.confidence === null ? "-" : String(f.confidence), String(f.risk), String(f.created_at),
  ].join(";");
}
const sign = (f, key) => b64url(createHmac("sha256", key).update(canonical(f)).digest().subarray(0, 12));

const vectors = JSON.parse(readFileSync(join(here, "../../shared/test_vectors.json"), "utf8"));
for (const v of vectors.vectors) {
  const got = sign(v.input, Buffer.from(vectors.device_key_hex, "hex"));
  if (got !== v.sig) throw new Error(`JS signer disagrees with test vector ${v.input.name}`);
}

// ---- tiny API helper ----
async function call(method, path, body, token) {
  const r = await fetch(BACKEND + path, {
    method,
    headers: { "Content-Type": "application/json", ...(token ? { Authorization: `Bearer ${token}` } : {}) },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const data = await r.json().catch(() => null);
  if (!r.ok) throw new Error(`${method} ${path} -> ${r.status} ${JSON.stringify(data)}`);
  return data;
}
const RUN = Math.random().toString(36).slice(2, 7);
const TOURIST = `Priya ${RUN}`;
const phone = () => `+9188${String(Math.floor(Math.random() * 1e8)).padStart(8, "0")}`;

function check(cond, what) {
  if (!cond) throw new Error(`FAILED: ${what}`);
  console.log(`  ok  ${what}`);
}

// ---- servers ----
const preview = spawn("npx", ["vite", "preview", "--port", String(PORT), "--strictPort", "--host", "127.0.0.1"], {
  cwd: join(here, ".."),
  env: { ...process.env, GT_BACKEND_URL: BACKEND },
  stdio: "ignore",
});
const stop = () => preview.kill("SIGTERM");
process.on("exit", stop);
for (let i = 0; ; i++) {
  try {
    if ((await fetch(APP)).ok) break;
  } catch {}
  if (i > 50) throw new Error("vite preview did not start");
  await new Promise((r) => setTimeout(r, 200));
}

const browser = await chromium.launch();
try {
  // tourist with a device and an emergency contact, made through the real API
  const tourist = await call("POST", "/api/v1/auth/register", { name: TOURIST, phone: phone(), password: "e2e-pass-123" });
  const key = Buffer.from((await call("POST", "/api/v1/devices", { label: "e2e" }, tourist.access_token)).device_key, "base64");
  await call("POST", "/api/v1/contacts", { name: "Mum", phone: phone(), relation: "mother" }, tourist.access_token);

  const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 }, deviceScaleFactor: 2 });
  const page = await ctx.newPage();
  // map tiles come from the public OSM server; not needed for the test
  if (!process.env.E2E_TILES) await page.route("**/tile.openstreetmap.org/**", (r) => r.abort());
  const consoleErrors = [];
  page.on("console", (m) => m.type() === "error" && !m.text().includes("ERR_FAILED") && consoleErrors.push(m.text()));

  console.log("login");
  await page.goto(APP);
  await page.getByLabel("Phone number").fill(ADMIN_PHONE);
  await page.getByLabel("Password").fill(ADMIN_PASSWORD);
  await page.getByRole("button", { name: "Sign in" }).click();
  await page.getByText("● Live").waitFor({ timeout: 10_000 });
  check(true, "signed in and live feed connected");

  console.log("live SOS");
  const f = {
    sos_id: randomUUID(), user_id: tourist.user.id, lat: 30.08691, lon: 78.26762, accuracy_m: 12,
    trigger: "SCREAM", confidence: 93, risk: 71, created_at: Math.floor(Date.now() / 1000),
  };
  await call("POST", "/api/v1/sos", { v: 1, ...f, sig: sign(f, key), battery_pct: 54 });
  const row = page.locator(".alert-row", { hasText: TOURIST });
  await row.waitFor({ timeout: 5_000 });
  check(true, "new SOS appeared without reloading the page");
  check(await row.evaluate((el) => el.classList.contains("fresh")), "new alert is highlighted");
  check((await page.title()).includes("New SOS"), "tab title signals a new SOS");
  await page.screenshot({ path: join(SHOTS, "01-live-new-alert.png") });

  await row.click();
  const drawer = page.getByRole("complementary", { name: "Alert details" });
  await drawer.getByText("Scream detected (93% confidence)").waitFor();
  await drawer.getByText(/Mum .* alert: waiting for gateway/).waitFor();
  check(true, "drawer shows trigger and the queued contact SMS");
  await page.screenshot({ path: join(SHOTS, "02-alert-details.png") });

  await drawer.getByPlaceholder(/Note/).fill("Ranger team dispatched");
  await drawer.getByRole("button", { name: /Acknowledge/ }).click();
  await drawer.locator(".badge[data-status=ACKNOWLEDGED]").waitFor();
  await drawer.getByText("Ranger team dispatched").waitFor();
  check(true, "acknowledge works and the note is logged");
  await drawer.getByRole("button", { name: "Resolve" }).click();
  await row.waitFor({ state: "detached", timeout: 5_000 });
  check(true, "resolved alert leaves the live list");

  console.log("mesh path");
  // a second tourist phone relayed the SOS through two more phones; each relay added itself to `route`
  const relay = await call("POST", "/api/v1/auth/register", { name: `Relay ${RUN}`, phone: phone(), password: "e2e-pass-123" });
  const now = Date.now();
  const m = {
    sos_id: randomUUID(), user_id: tourist.user.id, lat: 30.73521, lon: 79.06689, accuracy_m: 15,
    trigger: "MANUAL", confidence: null, risk: 64, created_at: Math.floor(now / 1000) - 40,
  };
  const route = [
    { node: "a91f02c4", lat: 30.7368, lon: 79.0702, at_ms: now - 33_000 },
    { node: "7c3e55d0", lat: 30.7391, lon: 79.0741, at_ms: now - 21_000 },
    { node: "e4b8190a", lat: 30.7420, lon: 79.0779, at_ms: now - 6_000 },
  ];
  await call("POST", "/api/v1/sos", { v: 1, ...m, sig: sign(m, key), tier: "MESH", hop_count: 3, route }, relay.access_token);
  const meshRow = page.locator(".alert-row", { hasText: "SOS button" }).filter({ hasText: TOURIST });
  await meshRow.waitFor({ timeout: 5_000 });
  check(await meshRow.getByText("(3 hops)").isVisible(), "live list shows the hop count of a mesh alert");
  await meshRow.click();
  await drawer.getByRole("heading", { name: "Mesh path" }).waitFor();
  check((await drawer.locator(".chain .hop-chip").count()) === 5, "drawer chain: tourist, 3 relays, server");
  check((await drawer.locator(".hop-table tbody tr").count()) === 5, "hop table has one row per point");
  check((await page.locator(".leaflet-marker-pane .hop-pin").count()) === 4, "map draws the tourist and the 3 relays");
  check((await page.locator("path.route-line").count()) === 1, "map draws the hop path line");
  await page.waitForTimeout(800); // let the map finish flying to the route
  await page.screenshot({ path: join(SHOTS, "02b-mesh-path.png") });

  console.log("history");
  await page.getByRole("link", { name: "History" }).click();
  await page.getByLabel("Search").fill(TOURIST);
  await page.locator("tbody tr", { hasText: TOURIST }).first().waitFor();
  check((await page.locator("tbody tr", { hasText: "Resolved" }).count()) === 1, "history lists the resolved alert");
  await page.screenshot({ path: join(SHOTS, "03-history.png") });
  await page.locator("tbody tr", { hasText: "SOS button" }).first().click();
  await page.locator(".route-map .hop-pin").first().waitFor();
  check((await page.locator(".route-map .hop-pin").count()) === 4, "history drawer shows the hop path on a small map");
  await page.waitForTimeout(500);
  await page.screenshot({ path: join(SHOTS, "03b-history-mesh-path.png") });
  await page.getByRole("button", { name: "Close details" }).click();

  console.log("zones");
  await page.getByRole("link", { name: "Risk zones" }).click();
  const map = page.locator(".leaflet-container");
  await map.waitFor();
  const box = await map.boundingBox();
  for (const [dx, dy] of [[0.4, 0.4], [0.6, 0.4], [0.55, 0.6]]) await page.mouse.click(box.x + box.width * dx, box.y + box.height * dy);
  await page.getByText("Points: 3").waitFor();
  check(true, "clicks inside existing zones add outline points while drawing");
  const zoneName = `E2E zone ${Date.now()}`;
  await page.getByLabel("Name").fill(zoneName);
  await page.getByRole("button", { name: "Create zone" }).click();
  await page.getByText(/Created “E2E zone/).waitFor();
  const zones = await call("GET", "/api/v1/zones?include_inactive=true", undefined, tourist.access_token);
  check(zones.some((z) => z.name === zoneName && z.polygon.coordinates[0].length === 4), "zone drawn on the map is saved");
  await page.getByText(/Current risk \d+/).waitFor({ timeout: 20_000 });
  check(true, "selected zone shows its current risk breakdown");
  await page.screenshot({ path: join(SHOTS, "04-zones.png") });

  console.log("stats");
  await page.getByRole("link", { name: "Statistics" }).click();
  await page.getByText("Open right now").waitFor();
  await page.getByRole("button", { name: "Last 7 days" }).click();
  await page.locator(".chart svg").waitFor();
  check((await page.locator(".chart path.col").count()) >= 1, "daily chart draws at least one column");
  const lastBand = page.locator(".chart rect").last();
  await lastBand.hover();
  check(await page.locator(".chart .tooltip").isVisible(), "hovering a day shows its tooltip");
  check(await page.getByText("Mesh hops of the first copy").isVisible(), "stats show the mesh hop chart");
  await page.screenshot({ path: join(SHOTS, "05-stats.png") });
  await page.locator(".grid3").last().scrollIntoViewIfNeeded();
  await page.screenshot({ path: join(SHOTS, "05b-stats-mesh.png") });
  await page.getByRole("button", { name: "Show table" }).click();
  check((await page.locator("table.compact tbody tr").count()) === 7, "table view has one row per day");

  console.log("staff");
  await page.getByRole("link", { name: "Staff" }).click();
  await page.getByLabel("Name").fill("Ravi Responder");
  await page.getByLabel("Phone (with country code)").fill(phone());
  await page.getByLabel(/Temporary password/).fill("responder-pass-1");
  await page.getByRole("button", { name: "Add" }).click();
  await page.getByText("Added Ravi Responder.").waitFor();
  check(true, "admin can add a responder");
  await page.screenshot({ path: join(SHOTS, "06-staff.png") });

  console.log("tourists are kept out");
  const p2 = await (await browser.newContext()).newPage();
  await p2.goto(APP);
  await p2.getByLabel("Phone number").fill(tourist.user.phone);
  await p2.getByLabel("Password").fill("e2e-pass-123");
  await p2.getByRole("button", { name: "Sign in" }).click();
  await p2.getByText(/for responders and admins/).waitFor();
  check(true, "tourist login is refused by the dashboard");

  check(consoleErrors.length === 0, `no console errors${consoleErrors.length ? ": " + consoleErrors.join(" | ") : ""}`);
  console.log("\nE2E PASSED");
} finally {
  await browser.close();
  stop();
}
