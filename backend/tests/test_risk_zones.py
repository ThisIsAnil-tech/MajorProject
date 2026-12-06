from datetime import UTC, datetime, timedelta

from app.services.risk import combine
from app.services.weather import score_weather
from tests.conftest import WEATHER, make_sos, register, staff_headers, tourist_with_device

SQUARE = {
    "type": "Polygon",
    "coordinates": [[[77.60, 12.90], [77.70, 12.90], [77.70, 13.00], [77.60, 13.00], [77.60, 12.90]]],
}


def test_combine_renormalises_missing_components():
    # paper weights 0.25 / 0.40 / 0.35
    assert combine({"hist": 100, "weather": 100, "news": 100})[0] == 100
    score, w = combine({"hist": 40, "weather": 80, "news": None})
    assert w == {"hist": round(0.25 / 0.65, 4), "weather": round(0.40 / 0.65, 4)}
    assert score == round((0.25 * 40 + 0.40 * 80) / 0.65)
    assert combine({"hist": None, "weather": None, "news": None}) == (0, {})


def test_weather_bands():
    assert score_weather(10, 0, 20000) == 0
    assert score_weather(70, 0, 20000) == 80  # cyclonic-storm winds
    assert score_weather(10, 20, 20000) == 80  # very heavy rain
    assert score_weather(10, 0, 150) == 100  # dense fog
    assert score_weather(None, None, None) is None


async def test_risk_endpoint_calm_weather_no_history(client):
    t = await register(client)
    r = await client.get("/api/v1/risk", params={"lat": 12.95, "lon": 77.65}, headers=t["headers"])
    assert r.status_code == 200
    data = r.json()
    assert data["components"] == {"hist": 0, "weather": 0, "news": None}
    assert data["risk"] == 0 and data["in_high_risk_zone"] is False


async def test_risk_storm_history_and_zone_floor(client):
    WEATHER["12.95"] = {"wind_speed_10m": 95.0, "precipitation": 0.0, "visibility": 20000.0}
    try:
        t, key = await tourist_with_device(client)
        admin = await staff_headers(client, "admin")
        # two past SOS events nearby
        for _ in range(2):
            body, _ = make_sos(t["user"]["id"], key, lat=12.951, lon=77.651)
            await client.post("/api/v1/sos", json=body)
        r = (await client.get("/api/v1/risk", params={"lat": 12.95, "lon": 77.65}, headers=t["headers"])).json()
        assert r["components"]["weather"] == 100 and r["components"]["hist"] == 40
        assert r["risk"] == round((0.25 * 40 + 0.40 * 100) / 0.65)

        await client.post("/api/v1/zones", json={"name": "Forest", "polygon": SQUARE, "min_risk": 95}, headers=admin)
        r = (await client.get("/api/v1/risk", params={"lat": 12.95, "lon": 77.65}, headers=t["headers"])).json()
        assert r["in_high_risk_zone"] and r["zone"]["name"] == "Forest" and r["risk"] == 95
    finally:
        WEATHER.pop("12.95")


async def test_weather_outage_falls_back_to_history(client):
    t = await register(client)
    r = (await client.get("/api/v1/risk", params={"lat": 11.11, "lon": 76.0}, headers=t["headers"])).json()
    assert r["components"]["weather"] is None
    assert r["weights_used"] == {"hist": 1.0}


async def test_imported_incidents_feed_history(client):
    t = await register(client)
    admin = await staff_headers(client, "admin")
    now = datetime.now(UTC)
    incidents = [
        {"lat": 30.0, "lon": 79.0, "occurred_at": (now - timedelta(days=10)).isoformat(), "kind": "landslide"},
        {"lat": 30.01, "lon": 79.01, "occurred_at": (now - timedelta(days=400)).isoformat(), "kind": "flood"},
    ]
    assert (await client.post("/api/v1/incidents", json=incidents, headers=t["headers"])).status_code == 403
    assert (await client.post("/api/v1/incidents", json=incidents, headers=admin)).json() == {"inserted": 2}
    r = (await client.get("/api/v1/risk", params={"lat": 30.0, "lon": 79.0}, headers=t["headers"])).json()
    assert r["components"]["hist"] == 20  # the 400-day-old one is outside the window


async def test_zones_crud_bbox_and_permissions(client):
    t = await register(client)
    admin = await staff_headers(client, "admin")
    assert (
        await client.post("/api/v1/zones", json={"name": "X", "polygon": SQUARE}, headers=t["headers"])
    ).status_code == 403
    z = (await client.post("/api/v1/zones", json={"name": "Forest", "polygon": SQUARE}, headers=admin)).json()

    inside = await client.get("/api/v1/zones", params={"bbox": "77.5,12.8,77.65,12.95"}, headers=t["headers"])
    outside = await client.get("/api/v1/zones", params={"bbox": "70,10,71,11"}, headers=t["headers"])
    assert [x["id"] for x in inside.json()] == [z["id"]] and outside.json() == []

    upd = await client.put(
        f"/api/v1/zones/{z['id']}", json={"name": "Forest", "polygon": SQUARE, "active": False}, headers=admin
    )
    assert upd.json()["active"] is False
    assert (await client.get("/api/v1/zones", headers=t["headers"])).json() == []
    assert (await client.delete(f"/api/v1/zones/{z['id']}", headers=admin)).status_code == 204


async def test_invalid_polygons_rejected(client):
    admin = await staff_headers(client, "admin")
    open_ring = {"type": "Polygon", "coordinates": [[[0, 0], [1, 0], [1, 1], [0, 1]]]}
    bowtie = {"type": "Polygon", "coordinates": [[[0, 0], [1, 1], [1, 0], [0, 1], [0, 0]]]}
    assert (
        await client.post("/api/v1/zones", json={"name": "a", "polygon": open_ring}, headers=admin)
    ).status_code == 422
    assert (await client.post("/api/v1/zones", json={"name": "b", "polygon": bowtie}, headers=admin)).status_code == 422


async def test_rain_converted_to_hourly_rate(client):
    # 3 mm in a 15-minute interval = 12 mm/h -> "heavy" band (60)
    WEATHER["13.55"] = {"wind_speed_10m": 5.0, "precipitation": 3.0, "visibility": 20000.0, "interval": 900}
    try:
        t = await register(client)
        r = (await client.get("/api/v1/risk", params={"lat": 13.55, "lon": 75.0}, headers=t["headers"])).json()
        assert r["components"]["weather"] == 60
    finally:
        WEATHER.pop("13.55")
