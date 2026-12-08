import { useCallback, useEffect, useMemo, useState } from "react";
import { api, type SosEvent, type User, type Zone } from "../api";
import { ErrorLine, EventDrawer, StatusBadge } from "../components";
import { ago, hasLocation, TIER_LABEL, TRIGGER_LABEL } from "../format";
import { type LiveMessage, notifyBrowser, playAlarm, useLive } from "../live";
import { BaseMap, EventMarkers, FitTo, FlyTo, RouteLayer, ZoneShapes } from "../map";
import { buildRoute, located, routedDelivery } from "../route";

const ACTIVE = ["OPEN", "ACKNOWLEDGED"] as const;
const isActive = (e: SosEvent) => (ACTIVE as readonly string[]).includes(e.status);

export default function LivePage({ me }: { me: User }) {
  const [events, setEvents] = useState<SosEvent[]>([]);
  const [zones, setZones] = useState<Zone[]>([]);
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [flyTo, setFlyTo] = useState<[number, number] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [fresh, setFresh] = useState<Set<string>>(new Set());
  const [, tick] = useState(0);
  const [notifPerm, setNotifPerm] = useState(() => ("Notification" in window ? Notification.permission : "denied"));

  const reload = useCallback(() => {
    api
      .events([...ACTIVE])
      .then((list) => {
        setEvents(list);
        setError(null);
      })
      .catch((e) => setError(String(e.message ?? e)));
  }, []);

  useEffect(() => {
    api.zones().then(setZones).catch(() => {});
    const t = window.setInterval(() => tick((n) => n + 1), 15_000); // refresh "x min ago"
    return () => window.clearInterval(t);
  }, []);

  const onMessage = useCallback((m: LiveMessage) => {
    setEvents((list) => {
      const others = list.filter((e) => e.id !== m.event.id);
      return isActive(m.event) ? [m.event, ...others] : others;
    });
    if (m.type === "sos.new") {
      playAlarm();
      notifyBrowser(m.event);
      setFresh((s) => new Set(s).add(m.event.id));
      document.title = "🔴 New SOS — GuardianTour";
    }
  }, []);
  const live = useLive(onMessage, reload);

  const sorted = useMemo(
    () =>
      [...events].sort((a, b) => {
        if (a.status !== b.status) return a.status === "OPEN" ? -1 : 1; // unhandled first
        return b.received_at.localeCompare(a.received_at);
      }),
    [events],
  );
  const selected = events.find((e) => e.id === selectedId) ?? null;
  const points = events.filter((e) => hasLocation(e.accuracy_m)).map((e) => [e.lat, e.lon] as [number, number]);
  const open = events.filter((e) => e.status === "OPEN").length;
  const acked = events.filter((e) => e.status === "ACKNOWLEDGED").length;
  const viaMesh = events.filter((e) => e.first_tier === "MESH").length;
  const oldestOpen = events.filter((e) => e.status === "OPEN").map((e) => e.received_at).sort()[0];
  const routed = selected ? routedDelivery(selected) : null;
  const routePoints = selected && routed ? buildRoute(selected, routed) : null;
  const routePos = routePoints ? located(routePoints).map((p) => p.pos) : [];

  const select = (e: SosEvent) => {
    setSelectedId(e.id);
    // a mesh alert with a recorded path is framed by <FitTo> on its route instead
    const r = routedDelivery(e);
    if (hasLocation(e.accuracy_m) && !(r && located(buildRoute(e, r)).length > 1)) setFlyTo([e.lat, e.lon]);
    setFresh((s) => {
      const n = new Set(s);
      n.delete(e.id);
      if (n.size === 0) document.title = "GuardianTour — Responder dashboard";
      return n;
    });
  };

  return (
    <main className="live">
      <section className="list-pane">
        <div className="pane-head">
          <h1>
            Live alerts
          </h1>
          <span className={`conn conn-${live}`} title="Live connection to the server">
            {live === "live" ? "● Live" : live === "connecting" ? "◌ Connecting…" : "○ Offline — retrying"}
          </span>
        </div>
        <div className="kpis" aria-label="Summary">
          <div className={`kpi-tile${open ? " alarm" : ""}`}>
            <span className="kpi-value">{open}</span>
            <span className="kpi-label">Open</span>
          </div>
          <div className="kpi-tile">
            <span className="kpi-value">{acked}</span>
            <span className="kpi-label">In progress</span>
          </div>
          <div className="kpi-tile">
            <span className="kpi-value">{viaMesh}</span>
            <span className="kpi-label">Via mesh</span>
          </div>
          <div className="kpi-tile">
            <span className="kpi-value kpi-text">{oldestOpen ? ago(oldestOpen) : "—"}</span>
            <span className="kpi-label">Oldest open</span>
          </div>
        </div>
        {notifPerm === "default" && (
          <button className="secondary small" onClick={() => Notification.requestPermission().then(setNotifPerm)}>
            Enable desktop notifications for new SOS
          </button>
        )}
        <ErrorLine error={error} />
        {sorted.length === 0 && <p className="muted empty">No active alerts. New SOS appear here instantly with a sound.</p>}
        <ul className="alerts">
          {sorted.map((e) => (
            <li key={e.id}>
              <button
                className={`alert-row${e.id === selectedId ? " selected" : ""}${fresh.has(e.id) ? " fresh" : ""}`}
                onClick={() => select(e)}
              >
                <span className="alert-top">
                  <strong>{e.user_name ?? "Tourist"}</strong>
                  <StatusBadge status={e.status} />
                </span>
                <span>{TRIGGER_LABEL[e.trigger]}</span>
                <span className="muted small-text">
                  {ago(e.received_at)} · via {TIER_LABEL[e.first_tier]}
                  {e.first_tier === "MESH" && ` (${e.deliveries[0]?.hop_count ?? 0} hops)`} · risk {e.risk}
                  {!hasLocation(e.accuracy_m) && " · no location"}
                </span>
              </button>
            </li>
          ))}
        </ul>
      </section>
      <BaseMap className="map map-live">
        <ZoneShapes zones={zones.filter((z) => z.active)} />
        <EventMarkers events={events} selectedId={selectedId} onSelect={select} />
        <FitTo points={points} keyOf={points.length ? "init" : ""} />
        <FlyTo to={flyTo} />
        {routePoints && <RouteLayer points={routePoints} />}
        {routePos.length > 1 && <FitTo points={routePos} keyOf={`route-${selectedId}`} padRight={440} maxZoom={16} />}
      </BaseMap>
      {selected && (
        <EventDrawer
          event={selected}
          me={me}
          routeMap={false}
          onClose={() => setSelectedId(null)}
          onChanged={(e) => setEvents((list) => (isActive(e) ? list.map((x) => (x.id === e.id ? e : x)) : list.filter((x) => x.id !== e.id)))}
        />
      )}
    </main>
  );
}
