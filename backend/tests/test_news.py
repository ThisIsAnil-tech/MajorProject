from datetime import UTC, datetime, timedelta

from app.core.db import get_db
from app.services import news
from tests.conftest import GDELT_CALLS, NEWS, PLACES, register


def _articles(n, prefix="Landslide blocks road"):
    return [{"title": f"{prefix} {i}", "url": f"https://example.org/{i}", "domain": "example.org"} for i in range(n)]


def test_score_counts_distinct_titles_and_caps():
    dupes = _articles(3) + [{"title": "LANDSLIDE blocks  road 0", "url": "https://copy.example/0"}]
    assert news.score_articles(dupes)[0] == 30
    assert news.score_articles(_articles(25))[0] == 100
    assert news.score_articles([])[0] == 0


def test_query_has_keywords_and_place():
    q = news.build_query("Rudraprayag", "Uttarakhand")
    assert q.startswith("(") and "landslide" in q and '"flash flood"' in q and q.endswith('"Rudraprayag"')
    # short district names are ambiguous: the state is required too
    assert news.build_query("Leh", "Ladakh").endswith('"Leh" "Ladakh"')


async def test_news_raises_risk_and_is_cached(client):
    t = await register(client)
    PLACES["30.5"] = {"state_district": "Rudraprayag", "state": "Uttarakhand", "country_code": "in"}
    NEWS["Rudraprayag"] = _articles(6)
    GDELT_CALLS.clear()
    try:
        r = (await client.get("/api/v1/risk", params={"lat": 30.5, "lon": 79.1}, headers=t["headers"])).json()
        assert r["components"] == {"hist": 0, "weather": 0, "news": 60}
        assert r["weights_used"] == {"hist": 0.25, "weather": 0.4, "news": 0.35}
        assert r["risk"] == round(0.35 * 60)
        assert r["news"]["place"]["district"] == "Rudraprayag"
        assert r["news"]["articles"] == 6 and len(r["news"]["headlines"]) == 5
        assert r["weather"] == {"wind_kmh": 10.0, "rain_mm": 0.0, "visibility_m": 24000.0}
        # second call within the cache window: no new GDELT request, no new geocoding
        await client.get("/api/v1/risk", params={"lat": 30.51, "lon": 79.12}, headers=t["headers"])
        assert len(GDELT_CALLS) == 1
    finally:
        PLACES.clear()
        NEWS.clear()


async def test_rate_limited_gdelt_falls_back_and_backs_off(client):
    t = await register(client)
    PLACES["31.0"] = {"state_district": "Kinnaur", "state": "Himachal Pradesh", "country_code": "in"}
    NEWS["Kinnaur"] = 429
    GDELT_CALLS.clear()
    try:
        r = (await client.get("/api/v1/risk", params={"lat": 31.0, "lon": 78.4}, headers=t["headers"])).json()
        assert r["components"]["news"] is None  # weights renormalised over hist + weather
        assert r["weights_used"] == {"hist": round(0.25 / 0.65, 4), "weather": round(0.40 / 0.65, 4)}
        assert r["news"]["status"] == "pending" and r["news"]["place"]["district"] == "Kinnaur"
        await client.get("/api/v1/risk", params={"lat": 31.0, "lon": 78.4}, headers=t["headers"])
        assert len(GDELT_CALLS) == 1  # backing off: the second request did not hit GDELT
    finally:
        news.limiter.blocked_until = 0
        PLACES.clear()
        NEWS.clear()


async def test_stale_value_used_while_refresh_fails(client):
    t = await register(client)
    PLACES["32.2"] = {"state_district": "Kullu", "state": "Himachal Pradesh", "country_code": "in"}
    await get_db().news_cache.insert_one(
        {
            "key": "Kullu|Himachal Pradesh",
            "score": 40,
            "articles": 4,
            "headlines": [],
            "fetched_at": datetime.now(UTC) - timedelta(hours=2),  # stale but < 6 h
        }
    )
    NEWS["Kullu"] = 503
    try:
        r = (await client.get("/api/v1/risk", params={"lat": 32.2, "lon": 77.2}, headers=t["headers"])).json()
        assert r["components"]["news"] == 40
    finally:
        PLACES.clear()
        NEWS.clear()


async def test_no_place_means_no_news(client):
    t = await register(client)
    r = (await client.get("/api/v1/risk", params={"lat": 12.95, "lon": 77.65}, headers=t["headers"])).json()
    assert r["components"]["news"] is None and r["news"] is None
