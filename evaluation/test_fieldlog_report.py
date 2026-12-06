"""Run: python -m pytest evaluation -q   (or python evaluation/test_fieldlog_report.py)"""

import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))
import fieldlog_report as fr  # noqa: E402


def ev(k, m, **kw):
    return {"t": 1_765_000_000_000 + m, "m": m, "k": k, **kw}


def test_percentile_matches_numpy_linear():
    xs = [1, 2, 3, 4, 5, 6, 7, 8, 9, 10]
    assert fr.percentile(xs, 95) == 9.55  # numpy.percentile(xs, 95) == 9.55
    assert fr.percentile([4.0], 95) == 4.0


def test_latency_per_tier_and_battery_and_mesh(tmp_path):
    events = [ev("device", 0, model="Pixel 7", android=36, app="0.1.0")]
    for i, (via, dt) in enumerate([("INTERNET", 1200), ("INTERNET", 2800), ("SMS", 9000)]):
        base = 100_000 * (i + 1)
        events += [
            ev("countdown_start", base - 10_000),
            ev("sos_created", base, sos=f"s{i}"),
            ev("sos_confirmed", base + dt, sos=f"s{i}", via=via),
        ]
    events.append(ev("countdown_cancelled", 50_000))
    hour = 3_600_000
    # 2 h idle: 100 -> 98 ; then 2 h audio+gps: 98 -> 90 ; then charging
    for j in range(5):
        events.append(
            ev("battery", j * 30 * 60_000, pct=100 - j * 0.5, charging=False, audio=False, gps=False, mesh=False)
        )
    for j in range(5):
        events.append(
            ev(
                "battery",
                2 * hour + j * 30 * 60_000 + 1,
                pct=98 - j * 2,
                charging=False,
                audio=True,
                gps=True,
                mesh=False,
            )
        )
    events.append(ev("battery", 5 * hour, pct=91, charging=True))
    events += [ev("mesh_handoff", 900_000, sos="m1"), ev("mesh_ack", 912_500, sos="m1"), ev("mesh_connected", 899_000)]
    events += [ev("inference", 1000 + i, ms=40 + i) for i in range(10)]
    p = tmp_path / "a.jsonl"
    p.write_text("\n".join(json.dumps(e) for e in events) + "\nnot json\n")

    r = fr.analyse(fr.load([p]))
    assert r["devices"] == ["Pixel 7"]
    assert r["latency"]["INTERNET"]["n"] == 2 and r["latency"]["INTERNET"]["mean"] == 2.0
    assert r["latency"]["SMS"]["median"] == 9.0
    assert r["latency_all"]["n"] == 3
    assert r["detections"] == 3 and r["cancelled"] == 1
    assert abs(r["battery"]["Pixel 7 / idle"]["pct_per_hour"] - 1.0) < 1e-9
    assert abs(r["battery"]["Pixel 7 / audio+gps"]["pct_per_hour"] - 4.0) < 1e-9
    assert r["mesh"]["ack_latency_s"]["mean"] == 12.5 and r["mesh"]["connections"] == 1
    assert r["inference_ms"]["n"] == 10
    text = fr.render(r, markdown=True)
    assert "| INTERNET | 2 |" in text and "%/h" in text


if __name__ == "__main__":
    import tempfile

    test_percentile_matches_numpy_linear()
    with tempfile.TemporaryDirectory() as d:
        test_latency_per_tier_and_battery_and_mesh(Path(d))
    print("ok")
