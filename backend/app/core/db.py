from pymongo import ASCENDING, DESCENDING, AsyncMongoClient
from pymongo.asynchronous.database import AsyncDatabase

from app.core.config import get_settings

_client: AsyncMongoClient | None = None


def get_client() -> AsyncMongoClient:
    global _client
    if _client is None:
        _client = AsyncMongoClient(get_settings().mongodb_uri, tz_aware=True)
    return _client


def get_db() -> AsyncDatabase:
    return get_client()[get_settings().mongodb_db]


async def close_client() -> None:
    global _client
    if _client is not None:
        await _client.close()
        _client = None


async def ensure_indexes(db: AsyncDatabase) -> None:
    await db.users.create_index("phone", unique=True)
    await db.devices.create_index([("user_id", ASCENDING), ("revoked", ASCENDING)])
    await db.contacts.create_index("user_id")
    await db.sos_events.create_index("sos_id", unique=True)
    await db.sos_events.create_index([("user_id", ASCENDING), ("received_at", DESCENDING)])
    await db.sos_events.create_index([("status", ASCENDING), ("received_at", DESCENDING)])
    await db.sos_events.create_index([("location", "2dsphere")])
    await db.incidents.create_index([("location", "2dsphere")])
    await db.zones.create_index([("polygon", "2dsphere")])
    await db.sms_outbound.create_index([("status", ASCENDING), ("created_at", ASCENDING)])
    await db.sms_outbound.create_index("event_id")
    await db.geo_cache.create_index("cell", unique=True)
    await db.geo_cache.create_index("expires_at", expireAfterSeconds=0)
    await db.news_cache.create_index("key", unique=True)
    await db.weather_cache.create_index("cell", unique=True)
    await db.weather_cache.create_index("expires_at", expireAfterSeconds=0)
