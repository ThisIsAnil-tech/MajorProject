"""Accept an SOS from any tier: verify, time-check, rate-limit, de-duplicate, store.

Rules: docs/sos-protocol.md §5.
"""

from __future__ import annotations

import time
from dataclasses import dataclass
from datetime import UTC, datetime, timedelta

from bson import ObjectId
from pymongo.asynchronous.database import AsyncDatabase
from pymongo.errors import DuplicateKeyError

from app.core.config import get_settings
from app.core.crypto import decrypt_key
from app.protocol.sos_codec import SignedFields, Tier, verify


class SosRejected(Exception):
    def __init__(self, status_code: int, detail: str) -> None:
        super().__init__(detail)
        self.status_code = status_code
        self.detail = detail


@dataclass
class IntakeResult:
    event_id: str
    duplicate: bool
    status: str


async def _signature_ok(db: AsyncDatabase, fields: SignedFields, sig: str) -> bool:
    cursor = db.devices.find({"user_id": ObjectId(fields.user_id), "revoked": False})
    async for dev in cursor:
        key = decrypt_key(dev["key_enc"], str(dev["_id"]))
        if verify(fields, sig, key):
            await db.devices.update_one({"_id": dev["_id"]}, {"$set": {"last_used_at": datetime.now(UTC)}})
            return True
    return False


def _coarse(hop: dict) -> dict:
    """Relays are other tourists: keep their position only to ~100 m (3 decimals)."""
    out = {"node": hop["node"], "at_ms": hop["at_ms"], "lat": None, "lon": None}
    if hop.get("lat") is not None and hop.get("lon") is not None:
        out["lat"], out["lon"] = round(hop["lat"], 3), round(hop["lon"], 3)
    return out


async def accept_sos(
    db: AsyncDatabase,
    fields: SignedFields,
    sig: str,
    *,
    tier: Tier,
    hop_count: int = 0,
    relayed_by: str | None = None,
    battery_pct: int | None = None,
    route: list[dict] | None = None,
    now: float | None = None,
) -> IntakeResult:
    s = get_settings()
    now = time.time() if now is None else now

    if fields.created_at > now + s.sos_max_future_s:
        raise SosRejected(422, "created_at is in the future")
    if fields.created_at < now - s.sos_max_age_s:
        raise SosRejected(422, "SOS is older than the acceptance window")

    if not await _signature_ok(db, fields, sig):
        raise SosRejected(401, "Invalid SOS signature")

    received_at = datetime.fromtimestamp(now, UTC)
    delivery = {
        "tier": tier.value,
        "hop_count": hop_count,
        "relayed_by": ObjectId(relayed_by) if relayed_by else None,
        "received_at": received_at,
    }
    if route:
        delivery["route"] = [_coarse(h) for h in route[:16]]
    sos_id = str(fields.sos_id)

    existing = await db.sos_events.find_one({"sos_id": sos_id}, {"_id": 1, "status": 1})
    if existing is None:
        recent = await db.sos_events.count_documents(
            {"user_id": ObjectId(fields.user_id), "received_at": {"$gte": received_at - timedelta(minutes=1)}}
        )
        if recent >= s.sos_rate_limit_per_min:
            raise SosRejected(429, "Too many SOS events for this user; try again shortly")

        doc = {
            "sos_id": sos_id,
            "user_id": ObjectId(fields.user_id),
            "location": {"type": "Point", "coordinates": [fields.lon, fields.lat]},
            "accuracy_m": fields.accuracy_m,
            "trigger": fields.trigger.value,
            "confidence": fields.confidence,
            "risk": fields.risk,
            "created_at": datetime.fromtimestamp(fields.created_at, UTC),
            "received_at": received_at,
            "first_tier": tier.value,
            "deliveries": [delivery],
            "battery_pct": battery_pct,
            "status": "OPEN",
            "assigned_to": None,
            "notes": [],
            "notified": False,
        }
        try:
            res = await db.sos_events.insert_one(doc)
            return IntakeResult(str(res.inserted_id), duplicate=False, status="OPEN")
        except DuplicateKeyError:
            pass  # lost a race with another tier delivering the same SOS: fall through

    updated = await db.sos_events.find_one_and_update(
        {"sos_id": sos_id},
        # cap the list so replayed packets cannot grow a document without bound
        {"$push": {"deliveries": {"$each": [delivery], "$slice": 50}}},
        projection={"_id": 1, "status": 1},
    )
    return IntakeResult(str(updated["_id"]), duplicate=True, status=updated["status"])
