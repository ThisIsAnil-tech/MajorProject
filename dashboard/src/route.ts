import type { Delivery, SosEvent } from "./api";
import { hasLocation } from "./format";

/** One point on the way from the tourist's phone to the server. */
export interface HopPoint {
  kind: "sender" | "relay" | "uploader" | "server";
  /** 0 = the tourist's phone, 1..n = relays, n+1 = server. */
  index: number;
  label: string;
  node: string | null;
  lat: number | null;
  lon: number | null;
  /** Epoch ms. Each phone uses its own clock, so neighbouring times can be off by a few seconds. */
  at: number;
}

export const meshDeliveries = (e: SosEvent) => e.deliveries.filter((d) => d.tier === "MESH");

/** The mesh copy to draw: the first one that carries a recorded route. */
export function routedDelivery(e: SosEvent): Delivery | null {
  return meshDeliveries(e).find((d) => d.route && d.route.length > 0) ?? null;
}

const phoneName = (node: string) => `Phone ${node.slice(0, 4).toUpperCase()}`;

export function buildRoute(e: SosEvent, d: Delivery): HopPoint[] {
  const located = hasLocation(e.accuracy_m);
  const hops = d.route ?? [];
  const points: HopPoint[] = [
    {
      kind: "sender",
      index: 0,
      label: e.user_name ? `${e.user_name}'s phone` : "Tourist's phone",
      node: null,
      lat: located ? e.lat : null,
      lon: located ? e.lon : null,
      at: new Date(e.created_at).getTime(),
    },
  ];
  hops.forEach((h, i) =>
    points.push({
      kind: i === hops.length - 1 ? "uploader" : "relay",
      index: i + 1,
      label: phoneName(h.node),
      node: h.node,
      lat: h.lat,
      lon: h.lon,
      at: h.at_ms,
    }),
  );
  points.push({ kind: "server", index: hops.length + 1, label: "Server", node: null, lat: null, lon: null, at: new Date(d.received_at).getTime() });
  return points;
}

/** Great-circle distance in metres. */
export function distanceM(a: [number, number], b: [number, number]): number {
  const R = 6_371_000;
  const rad = Math.PI / 180;
  const dLat = (b[0] - a[0]) * rad;
  const dLon = (b[1] - a[1]) * rad;
  const s = Math.sin(dLat / 2) ** 2 + Math.cos(a[0] * rad) * Math.cos(b[0] * rad) * Math.sin(dLon / 2) ** 2;
  return 2 * R * Math.asin(Math.sqrt(s));
}

/** Points that have a position, in order (relays without a GPS fix are skipped on the map). */
export const located = (points: HopPoint[]) =>
  points.filter((p) => p.lat !== null && p.lon !== null).map((p) => ({ ...p, pos: [p.lat!, p.lon!] as [number, number] }));

export function totalDistanceM(points: HopPoint[]): number | null {
  const l = located(points);
  if (l.length < 2) return null;
  let d = 0;
  for (let i = 1; i < l.length; i++) d += distanceM(l[i - 1].pos, l[i].pos);
  return d;
}

export function fmtDistance(m: number): string {
  return m < 1000 ? `${Math.round(m)} m` : `${(m / 1000).toFixed(m < 10_000 ? 1 : 0)} km`;
}

/** "+4 s"; phone clocks differ, so a small negative gap is shown as "≈0 s". */
export function fmtGap(ms: number): string {
  if (ms < 0) return "≈0 s";
  const s = ms / 1000;
  if (s < 60) return `+${s < 10 ? s.toFixed(1) : Math.round(s)} s`;
  if (s < 3600) return `+${(s / 60).toFixed(1)} min`;
  return `+${(s / 3600).toFixed(1)} h`;
}

/** Compass bearing a -> b in degrees, for the direction arrows on the map. */
export function bearing(a: [number, number], b: [number, number]): number {
  const rad = Math.PI / 180;
  const y = Math.sin((b[1] - a[1]) * rad) * Math.cos(b[0] * rad);
  const x = Math.cos(a[0] * rad) * Math.sin(b[0] * rad) - Math.sin(a[0] * rad) * Math.cos(b[0] * rad) * Math.cos((b[1] - a[1]) * rad);
  return (Math.atan2(y, x) / rad + 360) % 360;
}
