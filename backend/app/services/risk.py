"""Environmental risk score, paper Eq. (11):

    r(z) = w_h * R_hist + w_w * R_weather + w_n * R_news,   w = (0.25, 0.40, 0.35)

Weights are renormalised over the components that are available (e.g. news while
GDELT has not answered yet).
A high-risk zone's `min_risk` acts as a floor inside that zone.
"""

from __future__ import annotations

from datetime import UTC, datetime, timedelta

import httpx
from pymongo.asynchronous.database import AsyncDatabase

from app.core.config import get_settings
from app.services.news import news_component
from app.services.weather import weather_component

WEIGHTS = {"hist": 0.25, "weather": 0.40, "news": 0.35}
HIST_POINTS_PER_INCIDENT = 20  # 5 incidents nearby in the window saturate the component
EARTH_RADIUS_KM = 6378.1


def combine(components: dict[str, int | None]) -> tuple[int, dict[str, float]]:
    available = {k: v for k, v in components.items() if v is not None}
    if not available:
        return 0, {}
    total_w = sum(WEIGHTS[k] for k in available)
    weights = {k: round(WEIGHTS[k] / total_w, 4) for k in available}
    score = sum(weights[k] * v for k, v in available.items())
    return max(0, min(100, round(score))), weights


async def history_component(db: AsyncDatabase, lat: float, lon: float) -> int:
    s = get_settings()
    since = datetime.now(UTC) - timedelta(days=s.risk_history_days)
    area = {"$geoWithin": {"$centerSphere": [[lon, lat], s.risk_history_radius_km / EARTH_RADIUS_KM]}}
    sos = await db.sos_events.count_documents(
        {"location": area, "received_at": {"$gte": since}, "status": {"$nin": ["CANCELLED", "FALSE_ALARM"]}}
    )
    imported = await db.incidents.count_documents({"location": area, "occurred_at": {"$gte": since}})
    return min(100, (sos + imported) * HIST_POINTS_PER_INCIDENT)


async def zone_at(db: AsyncDatabase, lat: float, lon: float) -> dict | None:
    point = {"type": "Point", "coordinates": [lon, lat]}
    cursor = db.zones.find({"active": True, "polygon": {"$geoIntersects": {"$geometry": point}}}).sort("min_risk", -1)
    async for z in cursor:
        return z
    return None


async def compute_risk(db: AsyncDatabase, client: httpx.AsyncClient, lat: float, lon: float) -> dict:
    news, news_detail = await news_component(db, client, lat, lon)
    weather, weather_obs = await weather_component(db, client, lat, lon)
    components: dict[str, int | None] = {
        "hist": await history_component(db, lat, lon),
        "weather": weather,
        "news": news,
    }
    score, weights = combine(components)
    zone = await zone_at(db, lat, lon)
    if zone is not None:
        score = max(score, zone["min_risk"])
    return {
        "lat": lat,
        "lon": lon,
        "risk": score,
        "components": components,
        "weights_used": weights,
        "zone": None if zone is None else {"id": str(zone["_id"]), "name": zone["name"], "min_risk": zone["min_risk"]},
        "in_high_risk_zone": zone is not None,
        "news": news_detail,
        "weather": weather_obs,
        "computed_at": datetime.now(UTC),
    }


async def refresh_zones_forever(db: AsyncDatabase, client: httpx.AsyncClient) -> None:
    """Paper §III-B: a backend loop recomputes risk for every registered zone, so the
    news cache is warm before phones ask. Runs until cancelled."""
    import asyncio
    import logging

    log = logging.getLogger(__name__)
    while True:
        try:
            async for z in db.zones.find({"active": True}, {"polygon": 1}):
                ring = z["polygon"]["coordinates"][0][:-1]
                lon = sum(p[0] for p in ring) / len(ring)
                lat = sum(p[1] for p in ring) / len(ring)
                await compute_risk(db, client, lat, lon)
        except Exception:
            log.exception("zone risk refresh failed")
        await asyncio.sleep(get_settings().zone_refresh_minutes * 60)
