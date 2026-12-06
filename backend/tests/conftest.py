import base64
import os
import time
import uuid
from datetime import UTC, datetime

os.environ["MONGODB_DB"] = "guardiantour_test"
os.environ["APP_ENV"] = "test"
os.environ["NEWS_FETCH_INLINE"] = "true"
os.environ["GDELT_MIN_INTERVAL_S"] = "0"

import httpx  # noqa: E402
import pytest  # noqa: E402

from app.core.db import get_db  # noqa: E402
from app.core.security import hash_password  # noqa: E402
from app.main import app  # noqa: E402
from app.protocol.sos_codec import SignedFields, Trigger, sign  # noqa: E402
from app.routers.risk import get_http  # noqa: E402

# Simulated Open-Meteo answers, keyed by rounded latitude.
WEATHER = {"default": {"wind_speed_10m": 10.0, "precipitation": 0.0, "visibility": 24000.0}}


# Simulated Nominatim answers keyed by the rounded "lat" param; anything else is "unable to geocode".
PLACES: dict[str, dict] = {}
# Simulated GDELT: district -> list of articles, or an int status code. Requests are recorded.
NEWS: dict[str, list[dict] | int] = {}
GDELT_CALLS: list[str] = []


def _fake_nominatim(request: httpx.Request) -> httpx.Response:
    addr = PLACES.get(request.url.params.get("lat"))
    if addr is None:
        return httpx.Response(200, json={"error": "Unable to geocode"})
    return httpx.Response(200, json={"address": addr})


def _fake_gdelt(request: httpx.Request) -> httpx.Response:
    q = request.url.params.get("query")
    GDELT_CALLS.append(q)
    for district, answer in NEWS.items():
        if f'"{district}"' in q:
            if isinstance(answer, int):
                return httpx.Response(answer, text="Please limit requests")
            return httpx.Response(200, json={"articles": answer})
    return httpx.Response(200, content=b"")  # GDELT sends an empty body when nothing matches


def _fake_open_meteo(request: httpx.Request) -> httpx.Response:
    if request.url.host == "nominatim.openstreetmap.org":
        return _fake_nominatim(request)
    if request.url.host == "api.gdeltproject.org":
        return _fake_gdelt(request)
    lat = request.url.params.get("latitude")
    if lat == "11.11":
        return httpx.Response(503)
    cur = WEATHER.get(lat, WEATHER["default"])
    return httpx.Response(200, json={"current": cur})


@pytest.fixture(scope="session")
async def client():
    async with app.router.lifespan_context(app):
        fake = httpx.AsyncClient(transport=httpx.MockTransport(_fake_open_meteo))
        app.dependency_overrides[get_http] = lambda: fake
        transport = httpx.ASGITransport(app=app)
        async with httpx.AsyncClient(transport=transport, base_url="http://test") as c:
            yield c
        app.dependency_overrides.clear()
        await fake.aclose()


@pytest.fixture(autouse=True)
async def clean_db(client):
    db = get_db()
    for name in await db.list_collection_names():
        await db[name].delete_many({})
    yield


_phone_counter = iter(range(10_000_000, 99_999_999))


def new_phone() -> str:
    return f"+9198{next(_phone_counter)}"


async def register(client, name="Asha") -> dict:
    r = await client.post("/api/v1/auth/register", json={"name": name, "phone": new_phone(), "password": "s3cret-pass"})
    assert r.status_code == 201, r.text
    data = r.json()
    data["headers"] = {"Authorization": f"Bearer {data['access_token']}"}
    return data


async def make_staff(role="responder") -> dict:
    db = get_db()
    phone = new_phone()
    await db.users.insert_one(
        {
            "name": f"{role} one",
            "phone": phone,
            "password_hash": hash_password("staff-pass-123"),
            "role": role,
            "created_at": datetime.now(UTC),
            "disabled": False,
        }
    )
    return {"phone": phone, "password": "staff-pass-123"}


async def staff_headers(client, role="responder") -> dict:
    creds = await make_staff(role)
    r = await client.post("/api/v1/auth/login", json=creds)
    assert r.status_code == 200, r.text
    return {"Authorization": f"Bearer {r.json()['access_token']}"}


async def tourist_with_device(client) -> tuple[dict, bytes]:
    t = await register(client)
    r = await client.post("/api/v1/devices", json={"label": "Pixel"}, headers=t["headers"])
    assert r.status_code == 201, r.text
    return t, base64.b64decode(r.json()["device_key"])


def make_sos(user_id: str, key: bytes, **over) -> dict:
    f = dict(
        sos_id=uuid.uuid4(),
        user_id=user_id,
        lat=12.93456,
        lon=77.69123,
        accuracy_m=8,
        trigger=Trigger.SCREAM,
        confidence=91,
        risk=62,
        created_at=int(time.time()),
    )
    f.update(over)
    fields = SignedFields(**f)
    return {
        "v": 1,
        "sos_id": str(fields.sos_id),
        "user_id": user_id,
        "lat": fields.lat,
        "lon": fields.lon,
        "accuracy_m": fields.accuracy_m,
        "trigger": fields.trigger.value,
        "confidence": fields.confidence,
        "risk": fields.risk,
        "created_at": fields.created_at,
        "sig": sign(fields, key),
    }, fields
