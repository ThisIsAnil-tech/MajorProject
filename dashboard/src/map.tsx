import "leaflet/dist/leaflet.css";
import { divIcon, type LatLngBoundsExpression, latLngBounds } from "leaflet";
import { type ReactNode, useEffect, useRef } from "react";
import { Circle, CircleMarker, MapContainer, Marker, Polygon, Polyline, TileLayer, Tooltip, useMap } from "react-leaflet";
import type { SosEvent, Zone } from "./api";
import { fmtClock, hasLocation, STATUS_STYLE, TRIGGER_LABEL } from "./format";
import { bearing, distanceM, fmtDistance, type HopPoint, located } from "./route";

const INDIA_CENTER: [number, number] = [20.6, 78.9];

/** OpenStreetMap tiles. The public tile server is fine for a project/demo; heavy
 *  production use needs your own tile server or a provider (OSM tile usage policy). */
export function BaseMap({ children, className }: { children?: ReactNode; className?: string }) {
  return (
    <MapContainer center={INDIA_CENTER} zoom={5} className={className ?? "map"} scrollWheelZoom>
      <TileLayer
        url="https://tile.openstreetmap.org/{z}/{x}/{y}.png"
        attribution='&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> contributors'
        maxZoom={19}
      />
      {children}
    </MapContainer>
  );
}

/** Fits the view to the given points once, and again when the set of ids changes. */
export function FitTo({
  points,
  keyOf,
  padRight = 40,
  maxZoom = 14,
}: {
  points: [number, number][];
  keyOf: string;
  /** Extra room on the right, e.g. for the details drawer that covers the map. */
  padRight?: number;
  maxZoom?: number;
}) {
  const map = useMap();
  const last = useRef("");
  useEffect(() => {
    if (!points.length || keyOf === last.current) return;
    last.current = keyOf;
    const b: LatLngBoundsExpression = latLngBounds(points);
    map.fitBounds(b, { paddingTopLeft: [40, 40], paddingBottomRight: [padRight, 40], maxZoom });
  }, [map, points, keyOf, padRight, maxZoom]);
  return null;
}

export function FlyTo({ to }: { to: [number, number] | null }) {
  const map = useMap();
  useEffect(() => {
    if (to) map.flyTo(to, Math.max(map.getZoom(), 14), { duration: 0.6 });
  }, [map, to]);
  return null;
}

export function ZoneShapes({
  zones,
  selectedId,
  onSelect,
  interactive = true,
}: {
  zones: Zone[];
  selectedId?: string | null;
  onSelect?: (z: Zone) => void;
  interactive?: boolean;
}) {
  return (
    <>
      {zones.map((z) => (
        <Polygon
          // Leaflet reads `interactive` only when the layer is created, so remount on change
          key={`${z.id}-${interactive}`}
          positions={z.polygon.coordinates[0].map(([lon, lat]) => [lat, lon] as [number, number])}
          pathOptions={{
            color: z.active ? "#1b64be" : "#8a8a8a",
            weight: z.id === selectedId ? 3 : 1.5,
            fillOpacity: z.id === selectedId ? 0.2 : 0.08,
            dashArray: z.active ? undefined : "4 4",
          }}
          interactive={interactive}
          eventHandlers={onSelect && interactive ? { click: () => onSelect(z) } : undefined}
        >
          {interactive && (
          <Tooltip sticky>
            {z.name} · risk floor {z.min_risk}
            {z.active ? "" : " · inactive"}
          </Tooltip>
          )}
        </Polygon>
      ))}
    </>
  );
}

export function EventMarkers({ events, selectedId, onSelect }: { events: SosEvent[]; selectedId: string | null; onSelect: (e: SosEvent) => void }) {
  return (
    <>
      {events.filter((e) => hasLocation(e.accuracy_m)).map((e) => {
        const selected = e.id === selectedId;
        const color = STATUS_STYLE[e.status].color.replace(/var\((--[a-z-]+)\)/, (_, v: string) =>
          getComputedStyle(document.documentElement).getPropertyValue(v).trim() || "#dc3c3d",
        );
        return (
          <span key={e.id}>
            {selected && e.accuracy_m > 0 && (
              <Circle center={[e.lat, e.lon]} radius={e.accuracy_m} pathOptions={{ color, weight: 1, fillOpacity: 0.1 }} />
            )}
            <CircleMarker
              center={[e.lat, e.lon]}
              radius={selected ? 11 : 8}
              pathOptions={{ color: "#ffffff", weight: 2, fillColor: color, fillOpacity: 1 }}
              eventHandlers={{ click: () => onSelect(e) }}
              className={e.status === "OPEN" ? "pulse" : undefined}
            >
              <Tooltip>
                {e.user_name ?? "Tourist"} — {TRIGGER_LABEL[e.trigger]}
              </Tooltip>
            </CircleMarker>
          </span>
        );
      })}
    </>
  );
}

const HOP_COLOR: Record<HopPoint["kind"], string> = {
  sender: "var(--critical)",
  relay: "var(--accent)",
  uploader: "var(--good)",
  server: "var(--ink-2)",
};

const hopIcon = (p: HopPoint) =>
  divIcon({
    className: "",
    html: `<span class="hop-pin hop-${p.kind}">${p.kind === "sender" ? "SOS" : p.index}</span>`,
    iconSize: [30, 30],
    iconAnchor: [15, 15],
  });

const arrowIcon = (deg: number) =>
  divIcon({
    className: "",
    html: `<span class="hop-arrow" style="transform: rotate(${deg - 90}deg)">➤</span>`,
    iconSize: [18, 18],
    iconAnchor: [9, 9],
  });

/** The mesh path of one SOS: tourist (SOS) -> numbered relays -> the phone that uploaded it. */
export function RouteLayer({ points }: { points: HopPoint[] }) {
  const pts = located(points);
  if (pts.length === 0) return null;
  const line = pts.map((p) => p.pos);
  return (
    <>
      {line.length > 1 && (
        <>
          <Polyline positions={line} pathOptions={{ color: "#ffffff", weight: 8, opacity: 0.9 }} interactive={false} />
          <Polyline positions={line} className="route-line" pathOptions={{ weight: 4 }} interactive={false} />
        </>
      )}
      {pts.slice(1).map((p, i) => {
        const a = pts[i].pos;
        const b = p.pos;
        if (distanceM(a, b) < 1) return null;
        return (
          <Marker
            key={`arrow-${p.index}`}
            position={[(a[0] + b[0]) / 2, (a[1] + b[1]) / 2]}
            icon={arrowIcon(bearing(a, b))}
            interactive={false}
            keyboard={false}
          />
        );
      })}
      {pts.map((p, i) => (
        <Marker key={`hop-${p.index}`} position={p.pos} icon={hopIcon(p)} zIndexOffset={1000 + p.index} alt={p.label}>
          <Tooltip direction="top" offset={[0, -14]}>
            <strong>{p.kind === "sender" ? "Hop 0 · SOS raised" : `Hop ${p.index} · ${p.kind === "uploader" ? "uploaded to server" : "relay"}`}</strong>
            <br />
            {p.label} · {fmtClock(p.at)}
            {i > 0 && (
              <>
                <br />
                {fmtDistance(distanceM(pts[i - 1].pos, p.pos))} from previous point
              </>
            )}
          </Tooltip>
        </Marker>
      ))}
    </>
  );
}

export { HOP_COLOR };
