/** Typed client for the GuardianTour backend (docs/api.md). */

export const API_BASE: string = import.meta.env.VITE_API_URL ?? "";

export type Role = "tourist" | "responder" | "admin";
export type SosStatus = "OPEN" | "ACKNOWLEDGED" | "RESOLVED" | "FALSE_ALARM" | "CANCELLED";
export type Trigger = "SCREAM" | "GLASS_BREAK" | "GPS_STOPPAGE" | "MANUAL";
export type Tier = "INTERNET" | "SMS" | "MESH";

export interface User {
  id: string;
  name: string;
  phone: string;
  role: Role;
  created_at: string;
}

export interface Staff extends User {
  disabled: boolean;
}

/** One mesh relay a copy passed through (unsigned, informational; docs/sos-protocol.md §4.3). */
export interface RouteHop {
  node: string;
  lat: number | null;
  lon: number | null;
  at_ms: number;
}

export interface Delivery {
  tier: Tier;
  hop_count: number;
  relayed_by: string | null;
  received_at: string;
  route?: RouteHop[] | null;
}

export interface Note {
  by: string;
  at: string;
  text: string;
}

export interface SosEvent {
  id: string;
  sos_id: string;
  user_id: string;
  user_name: string | null;
  user_phone: string | null;
  lat: number;
  lon: number;
  accuracy_m: number;
  trigger: Trigger;
  confidence: number | null;
  risk: number;
  created_at: string;
  received_at: string;
  first_tier: Tier;
  deliveries: Delivery[];
  battery_pct: number | null;
  status: SosStatus;
  assigned_to: string | null;
  notes: Note[];
}

export interface SmsLog {
  id: string;
  kind: "sos" | "update";
  to: string;
  contact_name: string;
  body: string;
  status: "pending" | "claimed" | "sent" | "failed" | "logged";
  attempts: number;
  error: string | null;
  created_at: string;
  updated_at: string;
}

export interface Zone {
  id: string;
  name: string;
  description: string;
  polygon: { type: "Polygon"; coordinates: number[][][] };
  min_risk: number;
  active: boolean;
  updated_at: string;
}

export type ZoneIn = Omit<Zone, "id" | "updated_at">;

export interface Stats {
  since: string;
  total: number;
  open: number;
  by_status: Record<string, number>;
  by_trigger: Record<string, number>;
  by_tier: Record<string, number>;
  daily: { date: string; count: number }[];
  median_ack_s: number | null;
  median_resolve_s: number | null;
  sms_outbound: Record<string, number>;
  by_hops: Record<string, number>;
  median_delivery_s: Record<string, number>;
}

export interface Risk {
  risk: number;
  components: { hist: number | null; weather: number | null; news: number | null };
  weights_used: Record<string, number>;
  zone: { id: string; name: string; min_risk: number } | null;
  news:
    | {
        place: { district: string; state: string | null };
        status?: "pending";
        articles?: number;
        window_hours?: number;
        headlines?: { title: string; url: string; domain: string }[];
      }
    | null;
  computed_at: string;
}

export class ApiError extends Error {
  constructor(
    public status: number,
    message: string,
  ) {
    super(message);
  }
}

const TOKEN_KEY = "gt_token";
let onUnauthorized: () => void = () => {};

export const auth = {
  get token(): string | null {
    return localStorage.getItem(TOKEN_KEY);
  },
  set(token: string | null) {
    if (token) localStorage.setItem(TOKEN_KEY, token);
    else localStorage.removeItem(TOKEN_KEY);
  },
  onUnauthorized(fn: () => void) {
    onUnauthorized = fn;
  },
};

function detail(body: unknown, status: number): string {
  if (body && typeof body === "object" && "detail" in body) {
    const d = (body as { detail: unknown }).detail;
    if (typeof d === "string") return d;
    if (Array.isArray(d) && d[0] && typeof d[0] === "object" && "msg" in d[0]) return String(d[0].msg);
  }
  return `Request failed (HTTP ${status})`;
}

async function req<T>(method: string, path: string, body?: unknown): Promise<T> {
  const headers: Record<string, string> = {};
  if (body !== undefined) headers["Content-Type"] = "application/json";
  const token = auth.token;
  if (token) headers.Authorization = `Bearer ${token}`;
  let res: Response;
  try {
    res = await fetch(API_BASE + path, { method, headers, body: body === undefined ? undefined : JSON.stringify(body) });
  } catch {
    throw new ApiError(0, "Cannot reach the server");
  }
  if (res.status === 204) return undefined as T;
  const data: unknown = await res.json().catch(() => null);
  if (!res.ok) {
    if (res.status === 401 && token) onUnauthorized();
    throw new ApiError(res.status, detail(data, res.status));
  }
  return data as T;
}

export const api = {
  login: (phone: string, password: string) =>
    req<{ access_token: string; user: User }>("POST", "/api/v1/auth/login", { phone, password }),
  me: () => req<User>("GET", "/api/v1/auth/me"),

  events: (statuses: SosStatus[] = [], limit = 200) => {
    const q = new URLSearchParams({ limit: String(limit) });
    statuses.forEach((s) => q.append("status", s));
    return req<SosEvent[]>("GET", `/api/v1/sos?${q}`);
  },
  event: (id: string) => req<SosEvent>("GET", `/api/v1/sos/${id}`),
  eventSms: (id: string) => req<SmsLog[]>("GET", `/api/v1/sos/${id}/sms`),
  setStatus: (id: string, status: "ACKNOWLEDGED" | "RESOLVED" | "FALSE_ALARM", note: string, assignToMe: boolean) =>
    req<SosEvent>("PATCH", `/api/v1/sos/${id}/status`, { status, note, assign_to_me: assignToMe }),

  zones: () => req<Zone[]>("GET", "/api/v1/zones?include_inactive=true"),
  createZone: (z: ZoneIn) => req<Zone>("POST", "/api/v1/zones", z),
  updateZone: (id: string, z: ZoneIn) => req<Zone>("PUT", `/api/v1/zones/${id}`, z),
  deleteZone: (id: string) => req<void>("DELETE", `/api/v1/zones/${id}`),

  risk: (lat: number, lon: number) => req<Risk>("GET", `/api/v1/risk?lat=${lat}&lon=${lon}`),
  stats: (days: number) => req<Stats>("GET", `/api/v1/stats?days=${days}`),

  staff: () => req<Staff[]>("GET", "/api/v1/auth/staff"),
  createStaff: (s: { name: string; phone: string; password: string; role: "responder" | "admin" }) =>
    req<User>("POST", "/api/v1/auth/staff", s),
  updateStaff: (id: string, change: { disabled?: boolean; role?: "responder" | "admin" }) =>
    req<Staff>("PATCH", `/api/v1/auth/staff/${id}`, change),
};

export function wsUrl(token: string): string {
  const base = API_BASE || window.location.origin;
  const u = new URL("/api/v1/ws", base);
  u.protocol = u.protocol === "https:" ? "wss:" : "ws:";
  u.searchParams.set("token", token);
  return u.toString();
}
