import type { SosStatus, Tier, Trigger } from "./api";

const dt = new Intl.DateTimeFormat("en-IN", { dateStyle: "medium", timeStyle: "short" });
const tm = new Intl.DateTimeFormat("en-IN", { timeStyle: "short" });

export const fmtDateTime = (iso: string) => dt.format(new Date(iso));
export const fmtTime = (iso: string) => tm.format(new Date(iso));
const clock = new Intl.DateTimeFormat("en-IN", { hour: "2-digit", minute: "2-digit", second: "2-digit", hourCycle: "h23" });
/** Time with seconds, for per-hop timings. */
export const fmtClock = (ms: number) => clock.format(new Date(ms));

export function ago(iso: string, now = Date.now()): string {
  const s = Math.max(0, Math.round((now - new Date(iso).getTime()) / 1000));
  if (s < 60) return `${s}s ago`;
  if (s < 3600) return `${Math.floor(s / 60)} min ago`;
  if (s < 86400) return `${Math.floor(s / 3600)} h ago`;
  return `${Math.floor(s / 86400)} d ago`;
}

export function duration(seconds: number | null): string {
  if (seconds === null) return "—";
  if (seconds < 60) return `${Math.round(seconds)} s`;
  if (seconds < 3600) return `${(seconds / 60).toFixed(seconds < 600 ? 1 : 0)} min`;
  return `${(seconds / 3600).toFixed(1)} h`;
}

export const TRIGGER_LABEL: Record<Trigger, string> = {
  SCREAM: "Scream detected",
  GLASS_BREAK: "Glass breaking",
  GPS_STOPPAGE: "Not moving (GPS)",
  MANUAL: "SOS button",
};

export const TIER_LABEL: Record<Tier, string> = { INTERNET: "Internet", SMS: "SMS", MESH: "Mesh relay" };

export const STATUS_LABEL: Record<SosStatus, string> = {
  OPEN: "Open",
  ACKNOWLEDGED: "Acknowledged",
  RESOLVED: "Resolved",
  FALSE_ALARM: "False alarm",
  CANCELLED: "Cancelled by tourist",
};

/** Status colours are reserved for state and always shown with an icon + label. */
export const STATUS_STYLE: Record<SosStatus, { color: string; icon: string }> = {
  OPEN: { color: "var(--critical)", icon: "●" },
  ACKNOWLEDGED: { color: "var(--warning)", icon: "◆" },
  RESOLVED: { color: "var(--good)", icon: "✓" },
  FALSE_ALARM: { color: "var(--muted-mark)", icon: "○" },
  CANCELLED: { color: "var(--muted-mark)", icon: "○" },
};

export const UNKNOWN_ACCURACY = 1_000_000;
export const hasLocation = (accuracy: number) => accuracy < UNKNOWN_ACCURACY;
