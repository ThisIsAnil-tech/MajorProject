"""News risk component (R_news, paper Eq. 11): "counts recent incident-keyword
articles near z".

1. Place: the district (state_district / county) around the point, from Nominatim
   reverse geocoding (OpenStreetMap), cached 30 days per 0.1° cell.
2. Articles: GDELT DOC 2.0 full-text search for incident keywords AND that district
   in the last `news_window_hours`. Syndicated copies (same title) count once.
3. Score: 10 points per distinct article, capped at 100.

GDELT allows one request every 5 s, so calls go through a global limiter, results are
cached for 60 min per district, and a 429 backs off for a minute. Phones never wait for
GDELT: a cache miss starts a background refresh and the request is answered without
the news component (weights renormalised), or with the last value up to 6 h old.
"""

from __future__ import annotations

import asyncio
import logging
import math
import time
from datetime import UTC, datetime, timedelta

import httpx
from pymongo.asynchronous.database import AsyncDatabase

from app.core.config import get_settings

log = logging.getLogger(__name__)

# English keywords for incidents that make an area unsafe for tourists. GDELT also
# indexes machine-translated non-English coverage, so this catches Hindi press too.
KEYWORDS = [
    "landslide", "flood", "flash flood", "cloudburst", "avalanche", "rockfall",
    "accident", "missing", "drowned", "rescue", "stranded",
    "attack", "robbery", "assault", "stampede", "wildlife attack",
]  # fmt: skip
POINTS_PER_ARTICLE = 10
STALE_OK = timedelta(hours=6)
GEO_CACHE_DAYS = 30


class _Limiter:
    """At most one GDELT call per interval, process-wide; a 429 pauses calls."""

    def __init__(self) -> None:
        self._lock = asyncio.Lock()
        self._last = 0.0
        self.blocked_until = 0.0

    async def wait(self) -> bool:
        async with self._lock:
            now = time.monotonic()
            if now < self.blocked_until:
                return False
            gap = get_settings().gdelt_min_interval_s - (now - self._last)
            if gap > 0:
                await asyncio.sleep(gap)
            self._last = time.monotonic()
            return True

    def back_off(self, seconds: float = 60) -> None:
        self.blocked_until = time.monotonic() + seconds


limiter = _Limiter()
_refreshing: set[str] = set()


def cell_key(lat: float, lon: float) -> str:
    return f"{math.floor(lat * 10)}:{math.floor(lon * 10)}"


def build_query(district: str, state: str | None) -> str:
    words = " OR ".join(f'"{k}"' if " " in k else k for k in KEYWORDS)
    place = f'"{district}"'
    if state and state != district:
        # "Rudraprayag" alone is specific; for short/common names require the state too
        if len(district) < 6:
            place = f'"{district}" "{state}"'
    return f"({words}) {place}"


def score_articles(articles: list[dict]) -> tuple[int, list[dict]]:
    seen: set[str] = set()
    unique = []
    for a in articles:
        title = " ".join((a.get("title") or "").lower().split())
        if title and title not in seen:
            seen.add(title)
            unique.append(a)
    return min(100, len(unique) * POINTS_PER_ARTICLE), unique


async def place_for(db: AsyncDatabase, client: httpx.AsyncClient, lat: float, lon: float) -> dict | None:
    cell = cell_key(lat, lon)
    cached = await db.geo_cache.find_one({"cell": cell})
    if cached is not None:
        return cached.get("place")
    try:
        r = await client.get(
            get_settings().nominatim_url,
            params={
                "lat": round(lat, 3),
                "lon": round(lon, 3),
                "format": "jsonv2",
                "zoom": 10,
                "accept-language": "en",
            },
            timeout=10.0,
        )
        r.raise_for_status()
        addr = r.json().get("address") or {}
    except (httpx.HTTPError, ValueError) as e:
        log.warning("reverse geocoding failed: %s", e)
        return None
    district = addr.get("state_district") or addr.get("county") or addr.get("city") or addr.get("town")
    place = None
    if district:
        place = {"district": district, "state": addr.get("state"), "country": addr.get("country_code")}
    await db.geo_cache.update_one(
        {"cell": cell},
        {"$set": {"place": place, "expires_at": datetime.now(UTC) + timedelta(days=GEO_CACHE_DAYS)}},
        upsert=True,
    )
    return place


async def fetch_news(client: httpx.AsyncClient, district: str, state: str | None) -> list[dict] | None:
    s = get_settings()
    if not await limiter.wait():
        return None
    params = {
        "query": build_query(district, state),
        "mode": "artlist",
        "format": "json",
        "maxrecords": 75,
        "sort": "datedesc",
        "timespan": f"{s.news_window_hours}h",
    }
    try:
        r = await client.get(s.gdelt_url, params=params, timeout=15.0)
        if r.status_code == 429:
            limiter.back_off()
            log.warning("GDELT rate limit hit; backing off")
            return None
        r.raise_for_status()
        # GDELT returns an empty body (not JSON) when nothing matches
        return (r.json() if r.content.strip() else {}).get("articles") or []
    except (httpx.HTTPError, ValueError) as e:
        log.warning("GDELT fetch failed: %s", e)
        return None


async def refresh_place(db: AsyncDatabase, client: httpx.AsyncClient, place: dict) -> dict | None:
    key = f"{place['district']}|{place.get('state')}"
    articles = await fetch_news(client, place["district"], place.get("state"))
    if articles is None:
        return None
    score, unique = score_articles(articles)
    doc = {
        "key": key,
        "score": score,
        "articles": len(unique),
        "headlines": [
            {"title": a.get("title"), "url": a.get("url"), "domain": a.get("domain"), "seen": a.get("seendate")}
            for a in unique[:5]
        ],
        "fetched_at": datetime.now(UTC),
    }
    await db.news_cache.update_one({"key": key}, {"$set": doc}, upsert=True)
    return doc


async def _background_refresh(db: AsyncDatabase, client: httpx.AsyncClient, place: dict) -> None:
    key = f"{place['district']}|{place.get('state')}"
    if key in _refreshing:
        return
    _refreshing.add(key)
    try:
        await refresh_place(db, client, place)
    finally:
        _refreshing.discard(key)


async def news_component(
    db: AsyncDatabase, client: httpx.AsyncClient, lat: float, lon: float
) -> tuple[int | None, dict | None]:
    """Returns (score or None, details for display)."""
    s = get_settings()
    if not s.news_enabled:
        return None, None
    place = await place_for(db, client, lat, lon)
    if place is None:
        return None, None
    key = f"{place['district']}|{place.get('state')}"
    cached = await db.news_cache.find_one({"key": key})
    now = datetime.now(UTC)
    fresh = cached is not None and now - cached["fetched_at"] < timedelta(minutes=s.news_cache_minutes)
    if not fresh:
        if s.news_fetch_inline:
            cached = await refresh_place(db, client, place) or cached
        else:
            asyncio.get_running_loop().create_task(_background_refresh(db, client, place))
    if cached is None or now - cached["fetched_at"] > STALE_OK:
        return None, {"place": place, "status": "pending"}
    return cached["score"], {
        "place": place,
        "articles": cached["articles"],
        "window_hours": s.news_window_hours,
        "headlines": cached["headlines"],
        "fetched_at": cached["fetched_at"],
    }
