import "leaflet/dist/leaflet.css";
import { type LatLngBoundsExpression, latLngBounds } from "leaflet";
import { type ReactNode, useEffect, useRef } from "react";
import { Circle, CircleMarker, MapContainer, Polygon, TileLayer, Tooltip, useMap } from "react-leaflet";
import type { SosEvent, Zone } from "./api";
import { hasLocation, STATUS_STYLE, TRIGGER_LABEL } from "./format";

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
export function FitTo({ points, keyOf }: { points: [number, number][]; keyOf: string }) {
  const map = useMap();
  const last = useRef("");
  useEffect(() => {
    if (!points.length || keyOf === last.current) return;
    last.current = keyOf;
    const b: LatLngBoundsExpression = latLngBounds(points);
    map.fitBounds(b, { padding: [40, 40], maxZoom: 14 });
  }, [map, points, keyOf]);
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
