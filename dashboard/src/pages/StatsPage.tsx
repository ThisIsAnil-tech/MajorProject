import { useEffect, useLayoutEffect, useRef, useState } from "react";
import { api, type SosStatus, type Stats, type Tier, type Trigger } from "../api";
import { ErrorLine } from "../components";
import { duration, STATUS_LABEL, TIER_LABEL, TRIGGER_LABEL } from "../format";

const RANGES = [
  { days: 7, label: "Last 7 days" },
  { days: 30, label: "Last 30 days" },
  { days: 90, label: "Last 90 days" },
];
const nf = new Intl.NumberFormat("en-IN");
const dayFmt = new Intl.DateTimeFormat("en-IN", { day: "numeric", month: "short" });

function useWidth<T extends HTMLElement>() {
  const ref = useRef<T>(null);
  const [w, setW] = useState(600);
  useLayoutEffect(() => {
    if (!ref.current) return;
    const ro = new ResizeObserver(([e]) => setW(Math.max(280, Math.floor(e.contentRect.width))));
    ro.observe(ref.current);
    return () => ro.disconnect();
  }, []);
  return [ref, w] as const;
}

/** Clean axis ticks: steps of 1, 2 or 5 × 10^k, about four of them. */
function niceTicks(max: number): number[] {
  if (max <= 0) return [0, 1];
  const raw = max / 4;
  const mag = 10 ** Math.floor(Math.log10(raw));
  const step = Math.max(1, [1, 2, 5, 10].map((m) => m * mag).find((s) => s >= raw) ?? mag * 10);
  const top = Math.ceil(max / step) * step;
  return Array.from({ length: top / step + 1 }, (_, i) => i * step);
}

/** Column with a 4px rounded data-end and a square baseline. */
function columnPath(x: number, y: number, w: number, h: number) {
  const r = Math.min(4, w / 2, h);
  return `M${x},${y + h}V${y + r}Q${x},${y} ${x + r},${y}H${x + w - r}Q${x + w},${y} ${x + w},${y + r}V${y + h}Z`;
}

function DailyChart({ data }: { data: Stats["daily"] }) {
  const [ref, width] = useWidth<HTMLDivElement>();
  const [hover, setHover] = useState<number | null>(null);
  const H = 220;
  const pad = { l: 36, r: 8, t: 12, b: 28 };
  const ticks = niceTicks(Math.max(...data.map((d) => d.count)));
  const top = ticks[ticks.length - 1];
  const band = (width - pad.l - pad.r) / data.length;
  const colW = Math.min(24, Math.max(2, band - 2)); // capped; 2px gap between touching columns
  const y = (v: number) => pad.t + (H - pad.t - pad.b) * (1 - v / top);
  const every = Math.ceil(data.length / 7);
  const h = hover === null ? null : data[hover];

  return (
    <div ref={ref} className="chart">
      <svg width={width} height={H} role="img" aria-label="Alerts per day">
        {ticks.map((t) => (
          <g key={t}>
            <line x1={pad.l} x2={width - pad.r} y1={y(t)} y2={y(t)} className={t === 0 ? "axis" : "grid"} />
            <text x={pad.l - 6} y={y(t)} className="tick" textAnchor="end" dominantBaseline="middle">
              {nf.format(t)}
            </text>
          </g>
        ))}
        {data.map((d, i) => {
          const x = pad.l + i * band + (band - colW) / 2;
          const hh = y(0) - y(d.count);
          return (
            <g key={d.date}>
              {d.count > 0 && <path d={columnPath(x, y(d.count), colW, hh)} className={`col${hover === i ? " hot" : ""}`} />}
              {i % every === 0 && (
                <text x={pad.l + i * band + band / 2} y={H - 8} className="tick" textAnchor="middle">
                  {dayFmt.format(new Date(d.date))}
                </text>
              )}
              {/* hit target: the whole band, not just the painted column */}
              <rect
                x={pad.l + i * band}
                y={pad.t}
                width={band}
                height={H - pad.t - pad.b}
                fill="transparent"
                tabIndex={0}
                aria-label={`${d.date}: ${d.count} alerts`}
                onPointerEnter={() => setHover(i)}
                onPointerLeave={() => setHover(null)}
                onFocus={() => setHover(i)}
                onBlur={() => setHover(null)}
              />
            </g>
          );
        })}
      </svg>
      {h && hover !== null && (
        <div className="tooltip" style={{ left: Math.min(width - 120, pad.l + hover * band + band / 2 + 8), top: 8 }}>
          <strong>{nf.format(h.count)}</strong> alert{h.count === 1 ? "" : "s"}
          <div className="muted">{dayFmt.format(new Date(h.date))}</div>
        </div>
      )}
    </div>
  );
}

function BarList({
  title,
  rows,
  fmt = (v) => nf.format(v),
  share = true,
  note,
}: {
  title: string;
  rows: { label: string; value: number }[];
  fmt?: (v: number) => string;
  /** Show "x% of total" on hover (counts only, not for times). */
  share?: boolean;
  note?: string;
}) {
  const max = Math.max(1, ...rows.map((r) => r.value));
  const total = rows.reduce((s, r) => s + r.value, 0);
  const [hover, setHover] = useState<number | null>(null);
  return (
    <section className="card">
      <h2>{title}</h2>
      {rows.length === 0 && <p className="muted">No data in this range.</p>}
      <ul className="bars">
        {rows.map((r, i) => (
          <li
            key={r.label}
            tabIndex={0}
            onPointerEnter={() => setHover(i)}
            onPointerLeave={() => setHover(null)}
            onFocus={() => setHover(i)}
            onBlur={() => setHover(null)}
          >
            <span className="bar-label">{r.label}</span>
            <span className="bar-track">
              <span className={`bar${hover === i ? " hot" : ""}`} style={{ width: `${(r.value / max) * 100}%` }} />
              <span className="bar-value">{fmt(r.value)}</span>
            </span>
            {share && hover === i && (
              <span className="tooltip inline">
                <strong>{total ? Math.round((r.value / total) * 100) : 0}%</strong> of {nf.format(total)}
              </span>
            )}
          </li>
        ))}
      </ul>
      {note && <p className="muted small-text">{note}</p>}
    </section>
  );
}

const HOP_LABEL: Record<string, string> = { "0": "Direct (no relay)", "1": "1 hop", "2": "2 hops", "3+": "3 or more hops" };

function rowsOf<K extends string>(counts: Record<string, number>, labels: Record<K, string>) {
  return (Object.keys(labels) as K[])
    .map((k) => ({ label: labels[k], value: counts[k] ?? 0 }))
    .filter((r) => r.value > 0)
    .sort((a, b) => b.value - a.value);
}

export default function StatsPage() {
  const [days, setDays] = useState(30);
  const [stats, setStats] = useState<Stats | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [showTable, setShowTable] = useState(false);

  useEffect(() => {
    setLoading(true);
    api
      .stats(days)
      .then((s) => {
        setStats(s);
        setError(null);
      })
      .catch((e) => setError(String(e.message ?? e)))
      .finally(() => setLoading(false));
  }, [days]);

  const sms = stats?.sms_outbound ?? {};
  return (
    <main className="page stats viz-root">
      <h1>Statistics</h1>
      <div className="filters" role="group" aria-label="Date range">
        {RANGES.map((r) => (
          <button key={r.days} className={`chip${days === r.days ? " on" : ""}`} aria-pressed={days === r.days} onClick={() => setDays(r.days)}>
            {days === r.days && <span aria-hidden>✓ </span>}
            {r.label}
          </button>
        ))}
      </div>
      <ErrorLine error={error} />
      {stats && (
        <div style={{ opacity: loading ? 0.5 : 1, transition: "opacity .15s" }}>
          <div className="tiles">
            <div className="tile hero">
              <span className="tile-label">Open right now</span>
              <span className="tile-value">{nf.format(stats.open)}</span>
            </div>
            <div className="tile">
              <span className="tile-label">Alerts in range</span>
              <span className="tile-value">{nf.format(stats.total)}</span>
            </div>
            <div className="tile">
              <span className="tile-label">Median time to acknowledge</span>
              <span className="tile-value">{duration(stats.median_ack_s)}</span>
            </div>
            <div className="tile">
              <span className="tile-label">Median time to resolve</span>
              <span className="tile-value">{duration(stats.median_resolve_s)}</span>
            </div>
            <div className="tile">
              <span className="tile-label">Contact SMS sent</span>
              <span className="tile-value">{nf.format(sms.sent ?? 0)}</span>
              <span className="tile-sub">
                {nf.format(sms.failed ?? 0)} failed · {nf.format((sms.pending ?? 0) + (sms.claimed ?? 0))} waiting
              </span>
            </div>
          </div>

          <section className="card">
            <div className="card-head">
              <h2>Alerts per day</h2>
              <button className="ghost small" onClick={() => setShowTable((v) => !v)}>
                {showTable ? "Show chart" : "Show table"}
              </button>
            </div>
            {showTable ? (
              <table className="table compact">
                <thead>
                  <tr>
                    <th>Date</th>
                    <th className="num">Alerts</th>
                  </tr>
                </thead>
                <tbody>
                  {stats.daily.map((d) => (
                    <tr key={d.date}>
                      <td>{d.date}</td>
                      <td className="num">{d.count}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            ) : (
              <DailyChart data={stats.daily} />
            )}
          </section>

          <div className="grid3">
            <BarList title="What triggered the alert" rows={rowsOf(stats.by_trigger, TRIGGER_LABEL as Record<Trigger, string>)} />
            <BarList title="First channel to arrive" rows={rowsOf(stats.by_tier, TIER_LABEL as Record<Tier, string>)} />
            <BarList title="Outcome" rows={rowsOf(stats.by_status, STATUS_LABEL as Record<SosStatus, string>)} />
          </div>
          <div className="grid3">
            <BarList
              title="Mesh hops of the first copy"
              rows={Object.keys(HOP_LABEL)
                .map((k) => ({ label: HOP_LABEL[k], value: stats.by_hops?.[k] ?? 0 }))
                .filter((r) => r.value > 0)}
              note="How many phones relayed each alert before it reached the server."
            />
            <BarList
              title="Median time from phone to server"
              rows={(Object.keys(TIER_LABEL) as Tier[])
                .filter((t) => stats.median_delivery_s?.[t] !== undefined)
                .map((t) => ({ label: TIER_LABEL[t], value: stats.median_delivery_s[t] }))}
              fmt={(v) => duration(v)}
              share={false}
              note="SOS created on the phone → received by the server, by the channel that arrived first. Phone clocks can be off by a few seconds."
            />
          </div>
        </div>
      )}
    </main>
  );
}
