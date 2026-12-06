"""Turn exported GuardianTour field-test logs into evaluation numbers.

    python evaluation/fieldlog_report.py phoneA.jsonl phoneB.jsonl ... [--markdown]

Reads the JSON-lines logs the app exports (Settings -> Field test -> Export log) and
prints: SOS delivery latency per tier (mean / median / p95, n), detection and
countdown counts, battery drain per operating mode (%/h), on-device inference time,
and mesh activity. Python standard library only.

Percentiles use linear interpolation between closest ranks (numpy's default), the
same convention as the paper's "linearly-interpolated 95th percentile".
"""

from __future__ import annotations

import argparse
import json
import statistics
import sys
from collections import Counter, defaultdict
from pathlib import Path


def percentile(values: list[float], q: float) -> float:
    xs = sorted(values)
    if not xs:
        raise ValueError("no values")
    pos = (len(xs) - 1) * q / 100
    lo = int(pos)
    hi = min(lo + 1, len(xs) - 1)
    return xs[lo] + (xs[hi] - xs[lo]) * (pos - lo)


def summary(values: list[float]) -> dict:
    if not values:
        return {"n": 0}
    return {
        "n": len(values),
        "mean": statistics.fmean(values),
        "median": statistics.median(values),
        "p95": percentile(values, 95),
        "min": min(values),
        "max": max(values),
    }


def load(paths: list[Path]) -> list[list[dict]]:
    """One list of events per file (per phone); unparsable lines are skipped."""
    logs = []
    for p in paths:
        events = []
        for line in p.read_text(encoding="utf-8").splitlines():
            try:
                events.append(json.loads(line))
            except json.JSONDecodeError:
                continue
        events.sort(key=lambda e: e.get("t", 0))
        logs.append(events)
    return logs


def sos_latency(events: list[dict]) -> dict[str, list[float]]:
    """sos_created -> first sos_confirmed, per tier, in seconds (monotonic clock: immune to clock changes)."""
    created = {}
    out: dict[str, list[float]] = defaultdict(list)
    for e in events:
        if e["k"] == "sos_created":
            created[e["sos"]] = e
        elif e["k"] == "sos_confirmed" and e.get("sos") in created:
            c = created.pop(e["sos"])
            if e["m"] >= c["m"]:  # same boot
                out[e.get("via", "?")].append((e["m"] - c["m"]) / 1000)
    return out


def mesh_ack_latency(events: list[dict]) -> list[float]:
    handoff = {}
    out = []
    for e in events:
        if e["k"] == "mesh_handoff":
            handoff[e["sos"]] = e["m"]
        elif e["k"] == "mesh_ack" and e.get("sos") in handoff:
            out.append((e["m"] - handoff.pop(e["sos"])) / 1000)
    return out


def mode_of(e: dict) -> str:
    if e.get("audio") and e.get("gps"):
        mode = "audio+gps"
    elif e.get("audio"):
        mode = "audio"
    elif e.get("gps"):
        mode = "gps"
    else:
        mode = "idle"
    return mode + ("+mesh" if e.get("mesh") else "")


def battery_drain(events: list[dict], min_hours: float = 0.5) -> dict[str, dict]:
    """%/h per mode over unplugged stretches where the mode did not change."""
    samples = [e for e in events if e["k"] == "battery" and e.get("pct") is not None]
    segments: list[tuple[str, dict, dict]] = []
    start = prev = None
    for s in samples:
        broken = (
            start is None
            or s.get("charging")
            or mode_of(s) != mode_of(start)
            or s["m"] < prev["m"]  # reboot
            or s["pct"] > prev["pct"]  # charged in between
        )
        if broken:
            if start is not None and prev is not start:
                segments.append((mode_of(start), start, prev))
            start = None if s.get("charging") else s
        prev = s
    if start is not None and prev is not start:
        segments.append((mode_of(start), start, prev))

    per_mode: dict[str, dict] = defaultdict(lambda: {"pct": 0.0, "hours": 0.0, "segments": 0})
    for mode, a, b in segments:
        hours = (b["m"] - a["m"]) / 3_600_000
        if hours < min_hours:
            continue
        m = per_mode[mode]
        m["pct"] += a["pct"] - b["pct"]
        m["hours"] += hours
        m["segments"] += 1
    return {k: {**v, "pct_per_hour": v["pct"] / v["hours"]} for k, v in per_mode.items() if v["hours"] > 0}


def analyse(logs: list[list[dict]]) -> dict:
    latency: dict[str, list[float]] = defaultdict(list)
    battery: dict[str, dict] = {}
    counts: Counter = Counter()
    inference: list[float] = []
    mesh_ack: list[float] = []
    devices = []
    for events in logs:
        for k, v in sos_latency(events).items():
            latency[k] += v
        mesh_ack += mesh_ack_latency(events)
        counts.update(e["k"] for e in events)
        inference += [e["ms"] for e in events if e["k"] == "inference" and e.get("ms") is not None]
        dev = next((e for e in events if e["k"] == "device"), None)
        name = dev["model"] if dev else f"phone {len(devices) + 1}"
        devices.append(name)
        for mode, v in battery_drain(events).items():
            battery[f"{name} / {mode}"] = v
    detections = counts["countdown_start"]
    return {
        "devices": devices,
        "latency": {k: summary(v) for k, v in sorted(latency.items())},
        "latency_all": summary([x for v in latency.values() for x in v]),
        "detections": detections,
        "cancelled": counts["countdown_cancelled"],
        "inference_ms": summary(inference),
        "battery": battery,
        "mesh": {
            "connections": counts["mesh_connected"],
            "forwards": counts["mesh_forward"],
            "received": counts["mesh_received"],
            "uploaded_for_others": counts["mesh_uploaded"],
            "ack_latency_s": summary(mesh_ack),
        },
        "sms_sent": counts["sms_sent"],
        "internet_failures": counts["internet_failed"],
    }


def fmt(s: dict, unit: str = "s") -> str:
    if not s.get("n"):
        return "no data"
    return f"mean {s['mean']:.2f} {unit} · median {s['median']:.2f} · p95 {s['p95']:.2f} · n = {s['n']}"


def render(r: dict, markdown: bool) -> str:
    out = []
    h = (lambda t: f"\n### {t}\n") if markdown else (lambda t: f"\n{t}\n" + "-" * len(t))
    out.append(
        ("## " if markdown else "") + f"Field test report — {len(r['devices'])} phone(s): {', '.join(r['devices'])}"
    )
    out.append(h("SOS delivery latency (SOS created on phone -> server confirmation)"))
    if markdown:
        out.append("| First tier | n | mean (s) | median (s) | p95 (s) |\n|---|---|---|---|---|")
        for tier, s in r["latency"].items():
            if s["n"]:
                out.append(f"| {tier} | {s['n']} | {s['mean']:.2f} | {s['median']:.2f} | {s['p95']:.2f} |")
    else:
        for tier, s in r["latency"].items():
            out.append(f"  {tier:<9} {fmt(s)}")
    out.append(f"  all tiers: {fmt(r['latency_all'])}")
    out.append(h("Detection"))
    out.append(f"  countdowns started: {r['detections']} · cancelled by the user: {r['cancelled']}")
    out.append(f"  on-device inference: {fmt(r['inference_ms'], 'ms')}")
    out.append(h("Battery drain (unplugged, mode unchanged, stretches >= 30 min)"))
    if not r["battery"]:
        out.append("  no data")
    for name, b in sorted(r["battery"].items()):
        out.append(f"  {name:<40} {b['pct_per_hour']:.2f} %/h over {b['hours']:.1f} h ({b['segments']} stretch(es))")
    m = r["mesh"]
    out.append(h("Mesh"))
    out.append(
        f"  connections {m['connections']} · packets forwarded {m['forwards']} · received {m['received']} · "
        f"uploaded for others {m['uploaded_for_others']}"
    )
    out.append(f"  own SOS hand-off -> ACK: {fmt(m['ack_latency_s'])}")
    out.append(h("Fallback"))
    out.append(f"  internet attempts failed: {r['internet_failures']} · SMS copies sent: {r['sms_sent']}")
    return "\n".join(out)


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("logs", nargs="+", type=Path)
    ap.add_argument("--markdown", action="store_true", help="Markdown tables for the report")
    ap.add_argument("--json", action="store_true", help="raw numbers as JSON")
    a = ap.parse_args(argv)
    r = analyse(load(a.logs))
    print(json.dumps(r, indent=2) if a.json else render(r, a.markdown))
    return 0


if __name__ == "__main__":
    sys.exit(main())
