import { useEffect, useRef, useState } from "react";
import { auth, type SosEvent, wsUrl } from "./api";

export type LiveMessage = { type: "sos.new" | "sos.updated"; event: SosEvent };
export type LiveState = "connecting" | "live" | "offline";

/**
 * Live feed from /api/v1/ws. Reconnects with backoff (1 s → 30 s). `onReconnect`
 * fires after every successful (re)connection so the caller can reload anything
 * it may have missed while offline.
 */
export function useLive(onMessage: (m: LiveMessage) => void, onReconnect: () => void): LiveState {
  const [state, setState] = useState<LiveState>("connecting");
  const handlers = useRef({ onMessage, onReconnect });
  handlers.current = { onMessage, onReconnect };

  useEffect(() => {
    let ws: WebSocket | null = null;
    let retry = 0;
    let timer: number | undefined;
    let ping: number | undefined;
    let stopped = false;

    const connect = () => {
      const token = auth.token;
      if (!token || stopped) return;
      setState("connecting");
      ws = new WebSocket(wsUrl(token));
      ws.onopen = () => {
        retry = 0;
        setState("live");
        handlers.current.onReconnect();
        ping = window.setInterval(() => ws?.readyState === WebSocket.OPEN && ws.send("ping"), 25_000);
      };
      ws.onmessage = (e) => {
        try {
          const m = JSON.parse(String(e.data));
          if (m.type === "sos.new" || m.type === "sos.updated") handlers.current.onMessage(m as LiveMessage);
        } catch {
          /* ignore malformed frames */
        }
      };
      ws.onclose = () => {
        window.clearInterval(ping);
        if (stopped) return;
        setState("offline");
        const delay = Math.min(30_000, 1_000 * 2 ** retry++);
        timer = window.setTimeout(connect, delay);
      };
    };
    connect();
    return () => {
      stopped = true;
      window.clearTimeout(timer);
      window.clearInterval(ping);
      ws?.close();
    };
  }, []);

  return state;
}

/** Short two-tone alarm via Web Audio (no audio file to ship). */
export function playAlarm() {
  try {
    const ctx = new AudioContext();
    [0, 0.35, 0.7].forEach((t, i) => {
      const o = ctx.createOscillator();
      const g = ctx.createGain();
      o.frequency.value = i % 2 ? 660 : 880;
      g.gain.setValueAtTime(0.2, ctx.currentTime + t);
      g.gain.exponentialRampToValueAtTime(0.001, ctx.currentTime + t + 0.3);
      o.connect(g).connect(ctx.destination);
      o.start(ctx.currentTime + t);
      o.stop(ctx.currentTime + t + 0.3);
    });
    window.setTimeout(() => ctx.close(), 1500);
  } catch {
    /* browsers block audio until the page has been clicked once */
  }
}

export function notifyBrowser(ev: SosEvent) {
  if (!("Notification" in window) || Notification.permission !== "granted") return;
  new Notification("New SOS", {
    body: `${ev.user_name ?? "Tourist"} — ${ev.trigger.replace("_", " ").toLowerCase()}`,
    tag: ev.id,
    requireInteraction: true,
  });
}
