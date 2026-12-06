import { useEffect, useState } from "react";
import { CircleMarker, Polygon, Polyline, useMapEvents } from "react-leaflet";
import { api, ApiError, type User, type Zone, type ZoneIn } from "../api";
import { ErrorLine } from "../components";
import { BaseMap, FitTo, ZoneShapes } from "../map";

type LatLng = [number, number];

function ClickToAdd({ onAdd }: { onAdd: (p: LatLng) => void }) {
  useMapEvents({ click: (e) => onAdd([e.latlng.lat, e.latlng.lng]) });
  return null;
}

const EMPTY = { name: "", description: "", min_risk: 60, active: true };

export default function ZonesPage({ me }: { me: User }) {
  const admin = me.role === "admin";
  const [zones, setZones] = useState<Zone[]>([]);
  const [selected, setSelected] = useState<Zone | null>(null);
  const [points, setPoints] = useState<LatLng[]>([]);
  const [form, setForm] = useState(EMPTY);
  const [error, setError] = useState<string | null>(null);
  const [msg, setMsg] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [redraw, setRedraw] = useState(false);
  // Drawing: clicks add outline points and pass through existing zones.
  const drawing = admin && (selected === null || redraw);

  const load = () => api.zones().then(setZones).catch((e) => setError(String(e.message ?? e)));
  useEffect(() => {
    load();
  }, []);

  const pick = (z: Zone | null) => {
    setSelected(z);
    setRedraw(false);
    setPoints([]);
    setError(null);
    setMsg(null);
    setForm(z ? { name: z.name, description: z.description, min_risk: z.min_risk, active: z.active } : EMPTY);
  };

  const ring = (): number[][] => {
    const r = points.map(([lat, lon]) => [lon, lat]);
    return [...r, r[0]];
  };

  const save = async () => {
    setBusy(true);
    setError(null);
    setMsg(null);
    try {
      if (selected) {
        const polygon = points.length >= 3 ? { type: "Polygon" as const, coordinates: [ring()] } : selected.polygon;
        const z = await api.updateZone(selected.id, { ...form, polygon });
        setMsg(`Saved “${z.name}”.`);
        setSelected(z);
        setRedraw(false);
      } else {
        if (points.length < 3) throw new ApiError(422, "Click at least 3 points on the map to outline the zone.");
        const body: ZoneIn = { ...form, polygon: { type: "Polygon", coordinates: [ring()] } };
        const z = await api.createZone(body);
        setMsg(`Created “${z.name}”. Phones download it at their next risk refresh.`);
        setSelected(z);
      }
      setPoints([]);
      await load();
    } catch (e) {
      setError(e instanceof ApiError ? e.message : String(e));
    } finally {
      setBusy(false);
    }
  };

  const remove = async () => {
    if (!selected || !window.confirm(`Delete zone “${selected.name}”?`)) return;
    try {
      await api.deleteZone(selected.id);
      pick(null);
      await load();
    } catch (e) {
      setError(e instanceof ApiError ? e.message : String(e));
    }
  };

  const allPoints = zones.flatMap((z) => z.polygon.coordinates[0].map(([lon, lat]) => [lat, lon] as LatLng));

  return (
    <main className="zones">
      <section className="list-pane">
        <h1>High-risk zones</h1>
        <p className="muted small-text">
          Inside an active zone the app's risk score never drops below the zone's floor, and GPS-stoppage detection is switched on.
          Phones keep a copy for offline use.
        </p>
        <ul className="plain zone-list">
          {zones.map((z) => (
            <li key={z.id}>
              <button className={`alert-row${selected?.id === z.id ? " selected" : ""}`} onClick={() => pick(z)}>
                <strong>{z.name}</strong>
                <span className="muted small-text">
                  risk floor {z.min_risk}
                  {z.active ? "" : " · inactive"}
                </span>
              </button>
            </li>
          ))}
          {zones.length === 0 && <li className="muted">No zones yet.</li>}
        </ul>

        {admin ? (
          <div className="card zone-form">
            <h2>{selected ? "Edit zone" : "New zone"}</h2>
            <p className="muted small-text">
              {selected && !redraw
                ? "Change the details, or redraw the outline."
                : `Click the map to outline the zone (3 or more points). Points: ${points.length}`}
            </p>
            <div className="row">
              {selected && !redraw && (
                <button className="secondary small" onClick={() => setRedraw(true)}>
                  Redraw outline
                </button>
              )}
              <button className="secondary small" disabled={!points.length} onClick={() => setPoints((p) => p.slice(0, -1))}>
                Undo point
              </button>
              <button className="secondary small" disabled={!points.length} onClick={() => setPoints([])}>
                Clear outline
              </button>
              {selected && (
                <button className="secondary small" onClick={() => pick(null)}>
                  + New zone
                </button>
              )}
            </div>
            <label>
              Name
              <input value={form.name} maxLength={80} onChange={(e) => setForm({ ...form, name: e.target.value })} />
            </label>
            <label>
              Description
              <input value={form.description} maxLength={500} onChange={(e) => setForm({ ...form, description: e.target.value })} />
            </label>
            <label>
              Risk floor: {form.min_risk}
              <input type="range" min={0} max={100} value={form.min_risk} onChange={(e) => setForm({ ...form, min_risk: Number(e.target.value) })} />
            </label>
            <label className="check">
              <input type="checkbox" checked={form.active} onChange={(e) => setForm({ ...form, active: e.target.checked })} /> Active
            </label>
            <div className="row">
              <button disabled={busy || !form.name.trim()} onClick={save}>
                {selected ? "Save changes" : "Create zone"}
              </button>
              {selected && (
                <button className="danger" onClick={remove}>
                  Delete
                </button>
              )}
            </div>
            <ErrorLine error={error} />
            {msg && <p className="ok">{msg}</p>}
          </div>
        ) : (
          <p className="muted">Only admins can change zones.</p>
        )}
      </section>
      <BaseMap className="map map-live">
        <ZoneShapes zones={zones} selectedId={selected?.id} onSelect={pick} interactive={!drawing} />
        <FitTo points={allPoints} keyOf={zones.length ? "init" : ""} />
        {drawing && <ClickToAdd onAdd={(p) => setPoints((ps) => [...ps, p])} />}
        {points.length >= 3 && <Polygon positions={points} pathOptions={{ color: "#dc3c3d", weight: 2, fillOpacity: 0.15 }} />}
        {points.length === 2 && <Polyline positions={points} pathOptions={{ color: "#dc3c3d", weight: 2 }} />}
        {points.map((p, i) => (
          <CircleMarker key={i} center={p} radius={5} pathOptions={{ color: "#ffffff", weight: 2, fillColor: "#dc3c3d", fillOpacity: 1 }} />
        ))}
      </BaseMap>
    </main>
  );
}
