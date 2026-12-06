import { useEffect, useMemo, useState } from "react";
import { api, type SosEvent, type SosStatus, type Trigger, type User } from "../api";
import { ErrorLine, EventDrawer, StatusBadge } from "../components";
import { fmtDateTime, STATUS_LABEL, TIER_LABEL, TRIGGER_LABEL } from "../format";

export default function HistoryPage({ me }: { me: User }) {
  const [events, setEvents] = useState<SosEvent[] | null>(null);
  const [status, setStatus] = useState<SosStatus | "">("");
  const [trigger, setTrigger] = useState<Trigger | "">("");
  const [q, setQ] = useState("");
  const [selected, setSelected] = useState<SosEvent | null>(null);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    api
      .events(status ? [status] : [], 500)
      .then(setEvents)
      .catch((e) => setError(String(e.message ?? e)));
  }, [status]);

  const rows = useMemo(() => {
    const needle = q.trim().toLowerCase();
    return (events ?? []).filter(
      (e) =>
        (!trigger || e.trigger === trigger) &&
        (!needle || (e.user_name ?? "").toLowerCase().includes(needle) || (e.user_phone ?? "").includes(needle)),
    );
  }, [events, trigger, q]);

  return (
    <main className="page">
      <h1>History</h1>
      <div className="filters">
        <select value={status} onChange={(e) => setStatus(e.target.value as SosStatus | "")} aria-label="Status">
          <option value="">All statuses</option>
          {(Object.keys(STATUS_LABEL) as SosStatus[]).map((s) => (
            <option key={s} value={s}>
              {STATUS_LABEL[s]}
            </option>
          ))}
        </select>
        <select value={trigger} onChange={(e) => setTrigger(e.target.value as Trigger | "")} aria-label="Trigger">
          <option value="">All triggers</option>
          {(Object.keys(TRIGGER_LABEL) as Trigger[]).map((t) => (
            <option key={t} value={t}>
              {TRIGGER_LABEL[t]}
            </option>
          ))}
        </select>
        <input placeholder="Search name or phone" value={q} onChange={(e) => setQ(e.target.value)} aria-label="Search" />
        <span className="muted">{rows.length} alerts (latest 500)</span>
      </div>
      <ErrorLine error={error} />
      <table className="table">
        <thead>
          <tr>
            <th>Received</th>
            <th>Tourist</th>
            <th>What happened</th>
            <th>Channel</th>
            <th className="num">Risk</th>
            <th>Status</th>
          </tr>
        </thead>
        <tbody>
          {rows.map((e) => (
            <tr key={e.id} onClick={() => setSelected(e)} tabIndex={0} onKeyDown={(k) => k.key === "Enter" && setSelected(e)}>
              <td>{fmtDateTime(e.received_at)}</td>
              <td>
                {e.user_name ?? "—"} <span className="muted">{e.user_phone}</span>
              </td>
              <td>{TRIGGER_LABEL[e.trigger]}</td>
              <td>{TIER_LABEL[e.first_tier]}</td>
              <td className="num">{e.risk}</td>
              <td>
                <StatusBadge status={e.status} />
              </td>
            </tr>
          ))}
          {events && rows.length === 0 && (
            <tr>
              <td colSpan={6} className="muted">
                No alerts match.
              </td>
            </tr>
          )}
        </tbody>
      </table>
      {selected && (
        <EventDrawer
          event={selected}
          me={me}
          onClose={() => setSelected(null)}
          onChanged={(e) => {
            setSelected(e);
            setEvents((list) => list && list.map((x) => (x.id === e.id ? e : x)));
          }}
        />
      )}
    </main>
  );
}
