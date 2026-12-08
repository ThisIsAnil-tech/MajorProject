import { Fragment, useEffect, useState } from "react";
import { api, ApiError, type Delivery, type SmsLog, type SosEvent, type SosStatus, type User } from "./api";
import { fmtClock, fmtDateTime, hasLocation, STATUS_LABEL, STATUS_STYLE, TIER_LABEL, TRIGGER_LABEL } from "./format";
import { BaseMap, FitTo, RouteLayer } from "./map";
import { buildRoute, fmtDistance, fmtGap, located, meshDeliveries, totalDistanceM } from "./route";

export function StatusBadge({ status }: { status: SosStatus }) {
  const s = STATUS_STYLE[status];
  return (
    <span className="badge" data-status={status}>
      <span aria-hidden style={{ color: s.color }}>
        {s.icon}
      </span>{" "}
      {STATUS_LABEL[status]}
    </span>
  );
}

export function ErrorLine({ error }: { error: string | null }) {
  return error ? (
    <p className="error" role="alert">
      {error}
    </p>
  ) : null;
}

const SMS_STATUS: Record<SmsLog["status"], string> = {
  pending: "waiting for gateway",
  claimed: "sending…",
  sent: "sent",
  failed: "failed",
  logged: "logged (console mode)",
};

const HOP_ICON = { sender: "SOS", relay: "", uploader: "", server: "" } as const;

/** How one mesh copy travelled: chain, optional mini map and a per-hop table. */
function MeshPath({ event, delivery, showMap }: { event: SosEvent; delivery: Delivery; showMap: boolean }) {
  if (!delivery.route || delivery.route.length === 0) {
    return (
      <p className="muted small-text">
        Arrived after {delivery.hop_count} hop{delivery.hop_count === 1 ? "" : "s"}. The phones in between were not recorded (the relay
        phone runs an older app version).
      </p>
    );
  }
  const points = buildRoute(event, delivery);
  const total = points[points.length - 1].at - points[0].at;
  const dist = totalDistanceM(points);
  const onMap = located(points).map((p) => p.pos);
  const relays = points.length - 2;
  return (
    <div className="mesh-path">
      <div className="path-summary">
        <span className="kpi">
          <strong>{relays}</strong> hop{relays === 1 ? "" : "s"}
        </span>
        <span className="kpi">
          <strong>{fmtGap(total).replace("+", "")}</strong> phone → server
        </span>
        {dist !== null && (
          <span className="kpi">
            <strong>{fmtDistance(dist)}</strong> covered
          </span>
        )}
      </div>
      <ol className="chain" aria-label="Path from the tourist's phone to the server">
        {points.map((p, i) => (
          <Fragment key={p.index}>
            {i > 0 && (
              <li className="chain-arrow" aria-hidden>
                →
              </li>
            )}
            <li className={`hop-chip hop-${p.kind}`}>
              {p.kind !== "server" && <span className="hop-dot">{HOP_ICON[p.kind] || p.index}</span>}
              {p.kind === "sender" ? "Tourist" : p.label}
            </li>
          </Fragment>
        ))}
      </ol>
      {showMap && onMap.length > 0 && (
        <BaseMap className="map route-map">
          <RouteLayer points={points} />
          <FitTo points={onMap} keyOf={delivery.received_at} maxZoom={16} />
        </BaseMap>
      )}
      <table className="table compact hop-table">
        <thead>
          <tr>
            <th className="num">Hop</th>
            <th>Device</th>
            <th>Position</th>
            <th className="num">Time</th>
            <th className="num">Gap</th>
          </tr>
        </thead>
        <tbody>
          {points.map((p, i) => (
            <tr key={p.index}>
              <td className="num">{p.kind === "server" ? "↑" : p.index}</td>
              <td>
                {p.kind === "sender" ? "Tourist (SOS)" : p.label}
                {p.kind === "uploader" && <span className="muted"> · uploaded</span>}
              </td>
              <td className="muted">{p.lat !== null && p.lon !== null ? `${p.lat.toFixed(3)}, ${p.lon.toFixed(3)}` : p.kind === "server" ? "—" : "no GPS fix"}</td>
              <td className="num">{fmtClock(p.at)}</td>
              <td className="num">{i === 0 ? "—" : fmtGap(p.at - points[i - 1].at)}</td>
            </tr>
          ))}
        </tbody>
      </table>
      <p className="muted small-text">
        Relay positions are rounded to about 100 m. Times come from each phone's own clock, so single gaps can be off by a few seconds. The
        path is reported by the relays and is not signed (the SOS itself is).
      </p>
    </div>
  );
}

/** Side panel with everything about one alert, plus the responder actions. */
export function EventDrawer({
  event,
  me,
  onClose,
  onChanged,
  routeMap = true,
}: {
  event: SosEvent;
  me: User;
  onClose: () => void;
  onChanged: (e: SosEvent) => void;
  /** Draw the mesh path in a small map inside the drawer (off where the page map already shows it). */
  routeMap?: boolean;
}) {
  const [note, setNote] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [sms, setSms] = useState<SmsLog[] | null>(null);

  useEffect(() => {
    let live = true;
    setSms(null);
    api
      .eventSms(event.id)
      .then((s) => live && setSms(s))
      .catch(() => live && setSms([]));
    return () => {
      live = false;
    };
    // reload the SMS log whenever the event changes status (follow-up texts)
  }, [event.id, event.status]);

  const act = async (status: "ACKNOWLEDGED" | "RESOLVED" | "FALSE_ALARM") => {
    setBusy(true);
    setError(null);
    try {
      onChanged(await api.setStatus(event.id, status, note.trim(), status === "ACKNOWLEDGED"));
      setNote("");
    } catch (e) {
      setError(e instanceof ApiError ? e.message : String(e));
    } finally {
      setBusy(false);
    }
  };

  const open = event.status === "OPEN" || event.status === "ACKNOWLEDGED";
  const located = hasLocation(event.accuracy_m);
  return (
    <aside className="drawer" aria-label="Alert details">
      <header className="drawer-head">
        <div>
          <h2>{event.user_name ?? "Unknown tourist"}</h2>
          <StatusBadge status={event.status} />
        </div>
        <button className="ghost" onClick={onClose} aria-label="Close details">
          ✕
        </button>
      </header>

      {event.user_phone && (
        <a className="call" href={`tel:${event.user_phone}`}>
          Call {event.user_phone}
        </a>
      )}

      <dl className="facts">
        <dt>What happened</dt>
        <dd>
          {TRIGGER_LABEL[event.trigger]}
          {event.confidence !== null && ` (${event.confidence}% confidence)`}
        </dd>
        <dt>Location</dt>
        <dd>
          {located ? (
            <>
              <a href={`https://www.openstreetmap.org/?mlat=${event.lat}&mlon=${event.lon}#map=17/${event.lat}/${event.lon}`} target="_blank" rel="noreferrer">
                {event.lat.toFixed(5)}, {event.lon.toFixed(5)}
              </a>{" "}
              ±{event.accuracy_m} m
            </>
          ) : (
            "Unknown (no GPS fix)"
          )}
        </dd>
        <dt>Area risk</dt>
        <dd>{event.risk} / 100</dd>
        <dt>Raised on phone</dt>
        <dd>{fmtDateTime(event.created_at)}</dd>
        <dt>Received</dt>
        <dd>
          {fmtDateTime(event.received_at)} via {TIER_LABEL[event.first_tier]}
        </dd>
        {event.battery_pct !== null && (
          <>
            <dt>Battery</dt>
            <dd>{event.battery_pct}%</dd>
          </>
        )}
      </dl>

      {meshDeliveries(event).length > 0 && (
        <section>
          <h3>Mesh path</h3>
          {meshDeliveries(event).map((d, i) => (
            <MeshPath key={i} event={event} delivery={d} showMap={routeMap && i === 0} />
          ))}
        </section>
      )}

      {event.deliveries.length > 1 && (
        <section>
          <h3>Deliveries ({event.deliveries.length})</h3>
          <ul className="plain">
            {event.deliveries.map((d, i) => (
              <li key={i}>
                {TIER_LABEL[d.tier]}
                {d.tier === "MESH" && ` · ${d.hop_count} hop${d.hop_count === 1 ? "" : "s"}`} · {fmtDateTime(d.received_at)}
              </li>
            ))}
          </ul>
        </section>
      )}

      <section>
        <h3>Emergency contacts</h3>
        {sms === null ? (
          <p className="muted">Loading…</p>
        ) : sms.length === 0 ? (
          <p className="muted">No contacts on file — no SMS sent.</p>
        ) : (
          <ul className="plain">
            {sms.map((m) => (
              <li key={m.id}>
                <strong>{m.contact_name}</strong> {m.to} — {m.kind === "sos" ? "alert" : "update"}: {SMS_STATUS[m.status]}
                {m.error && ` (${m.error})`}
              </li>
            ))}
          </ul>
        )}
      </section>

      {event.notes.length > 0 && (
        <section>
          <h3>Log</h3>
          <ul className="plain">
            {event.notes.map((n, i) => (
              <li key={i}>
                <span className="muted">{fmtDateTime(n.at)}</span> {n.text}
              </li>
            ))}
          </ul>
        </section>
      )}

      {open && (
        <section className="actions">
          <h3>Respond</h3>
          <textarea
            placeholder="Note (optional) — e.g. team dispatched, tourist reached by phone"
            value={note}
            maxLength={500}
            onChange={(e) => setNote(e.target.value)}
          />
          <div className="row">
            {event.status === "OPEN" && (
              <button disabled={busy} onClick={() => act("ACKNOWLEDGED")}>
                Acknowledge — I'm on it
              </button>
            )}
            <button disabled={busy} className="secondary" onClick={() => act("RESOLVED")}>
              Resolve
            </button>
            <button disabled={busy} className="secondary" onClick={() => act("FALSE_ALARM")}>
              False alarm
            </button>
          </div>
          {event.assigned_to && (
            <p className="muted">{event.assigned_to === me.id ? "Assigned to you" : "Assigned to another responder"}</p>
          )}
          <ErrorLine error={error} />
        </section>
      )}
    </aside>
  );
}
