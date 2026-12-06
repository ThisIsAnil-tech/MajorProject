"""Weather risk component (R_weather in paper Eq. 11) from Open-Meteo.

Aggregates wind speed, hourly rainfall and visibility against fixed severity
bands and takes the worst of the three (one severe hazard is enough to make a
trail dangerous). Results are cached per 0.1° cell.
"""

from __future__ import annotations

import logging
import math
from datetime import UTC, datetime, timedelta

import httpx
from pymongo.asynchronous.database import AsyncDatabase

from app.core.config import get_settings

log = logging.getLogger(__name__)

# (upper bound exclusive, score). Tunable; sources noted.
# Wind km/h — IMD: cyclonic storm 62–88 km/h, severe cyclonic storm >= 89 km/h.
WIND_BANDS = [(30, 0), (50, 30), (62, 60), (89, 80), (math.inf, 100)]
# Rain mm/h — AMS rain-rate classes: light < 2.5, moderate 2.5–7.6, heavy > 7.6.
RAIN_BANDS = [(2.5, 0), (7.6, 30), (15, 60), (50, 80), (math.inf, 100)]
# Visibility m — WMO: fog when visibility < 1 km. Lower is worse, so bounds are lower limits.
VIS_BANDS = [(10_000, 0), (4_000, 20), (1_000, 50), (200, 75), (0, 100)]


def _band_up(value: float, bands: list[tuple[float, int]]) -> int:
    for upper, score in bands:
        if value < upper:
            return score
    return bands[-1][1]


def _band_vis(value: float) -> int:
    for lower, score in VIS_BANDS:
        if value >= lower:
            return score
    return 100


def score_weather(wind_kmh: float | None, rain_mm: float | None, visibility_m: float | None) -> int | None:
    parts = []
    if wind_kmh is not None:
        parts.append(_band_up(wind_kmh, WIND_BANDS))
    if rain_mm is not None:
        parts.append(_band_up(rain_mm, RAIN_BANDS))
    if visibility_m is not None:
        parts.append(_band_vis(visibility_m))
    return max(parts) if parts else None


def cell_key(lat: float, lon: float) -> str:
    return f"{math.floor(lat * 10)}:{math.floor(lon * 10)}"


async def fetch_current(client: httpx.AsyncClient, lat: float, lon: float) -> dict | None:
    params = {
        "latitude": round(lat, 2),
        "longitude": round(lon, 2),
        "current": "wind_speed_10m,precipitation,visibility",
        "wind_speed_unit": "kmh",
    }
    try:
        r = await client.get(get_settings().open_meteo_url, params=params, timeout=8.0)
        r.raise_for_status()
        cur = r.json().get("current") or {}
    except (httpx.HTTPError, ValueError) as e:
        log.warning("weather fetch failed: %s", e)
        return None
    # Open-Meteo "current" values cover the preceding `interval` seconds (900 = 15 min);
    # convert precipitation to an hourly rate so it matches RAIN_BANDS (mm/h).
    rain = cur.get("precipitation")
    interval = cur.get("interval") or 3600
    rain_rate = None if rain is None else rain * 3600 / interval
    return {
        "wind_kmh": cur.get("wind_speed_10m"),
        "rain_mm": rain_rate,
        "visibility_m": cur.get("visibility"),
    }


async def weather_component(
    db: AsyncDatabase, client: httpx.AsyncClient, lat: float, lon: float
) -> tuple[int | None, dict | None]:
    """Returns (score or None, observation {wind_kmh, rain_mm, visibility_m} for display)."""
    cell = cell_key(lat, lon)
    now = datetime.now(UTC)
    cached = await db.weather_cache.find_one({"cell": cell, "expires_at": {"$gt": now}})
    if cached is not None:
        return cached["score"], cached.get("obs")
    obs = await fetch_current(client, lat, lon)
    if obs is None:
        return None, None
    score = score_weather(obs["wind_kmh"], obs["rain_mm"], obs["visibility_m"])
    if score is None:
        return None, obs
    await db.weather_cache.update_one(
        {"cell": cell},
        {
            "$set": {
                "score": score,
                "obs": obs,
                "fetched_at": now,
                "expires_at": now + timedelta(minutes=get_settings().weather_cache_minutes),
            }
        },
        upsert=True,
    )
    return score, obs
