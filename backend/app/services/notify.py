"""Emergency-contact notifications.

Every message goes into the `sms_outbound` queue. With NOTIFY_PROVIDER=gateway the
gateway phone fetches and sends them (GET /api/v1/sms/outbound); with "console" they
are only logged (development).
"""

from __future__ import annotations

import logging
from datetime import UTC, datetime, timedelta
from zoneinfo import ZoneInfo

from bson import ObjectId
from pymongo import ReturnDocument
from pymongo.asynchronous.database import AsyncDatabase

from app.core.config import get_settings

log = logging.getLogger(__name__)

TRIGGER_TEXT = {
    "SCREAM": "a scream was detected",
    "GLASS_BREAK": "breaking glass was detected",
    "GPS_STOPPAGE": "they have not moved for a long time in a high-risk area",
    "MANUAL": "they pressed the SOS button",
}
MAX_ATTEMPTS = 3
CLAIM_TIMEOUT = timedelta(minutes=5)
UNKNOWN_ACCURACY_M = 1_000_000


def _local_time(dt: datetime) -> str:
    s = get_settings()
    return dt.astimezone(ZoneInfo(s.display_timezone)).strftime("%H:%M %Z")


def sos_text(user: dict, event: dict) -> str:
    lon, lat = event["location"]["coordinates"]
    if event["accuracy_m"] >= UNKNOWN_ACCURACY_M:
        where = "Location unknown."
    else:
        where = f"Location: https://maps.google.com/?q={lat:.5f},{lon:.5f} (+-{event['accuracy_m']} m)."
    return (
        f"SOS from {user['name']} ({user['phone']}) at {_local_time(event['created_at'])}: "
        f"{TRIGGER_TEXT.get(event['trigger'], 'emergency')}. {where} "
        "Responders have been alerted. Try calling them. Emergency services: 112."
    )


def followup_text(user: dict, event: dict, status: str) -> str:
    when = _local_time(event["created_at"])
    if status == "CANCELLED":
        return f"Update: {user['name']} cancelled the SOS from {when} and reports being safe."
    if status == "FALSE_ALARM":
        return f"Update: responders marked {user['name']}'s SOS from {when} as a false alarm."
    return f"Update: responders have closed {user['name']}'s SOS from {when}."


async def _queue_for_contacts(db: AsyncDatabase, event: dict, user: dict, text: str, kind: str) -> int:
    now = datetime.now(UTC)
    console = get_settings().notify_provider == "console"
    contacts = [c async for c in db.contacts.find({"user_id": event["user_id"]})]
    docs = [
        {
            "event_id": event["_id"],
            "kind": kind,
            "to": c["phone"],
            "contact_name": c["name"],
            "body": text,
            "status": "logged" if console else "pending",
            "attempts": 0,
            "created_at": now,
            "updated_at": now,
        }
        for c in contacts
    ]
    if docs:
        await db.sms_outbound.insert_many(docs)
        if console:
            for d in docs:
                log.warning("[notify:console] SMS to %s: %s", d["to"], d["body"])
    return len(docs)


async def notify_new_sos(db: AsyncDatabase, event_id: ObjectId) -> int:
    """Queue SMS to every emergency contact, once per event."""
    event = await db.sos_events.find_one_and_update(
        {"_id": event_id, "notified": False}, {"$set": {"notified": True}}, return_document=ReturnDocument.AFTER
    )
    if event is None:
        return 0
    user = await db.users.find_one({"_id": event["user_id"]})
    if user is None:
        return 0
    return await _queue_for_contacts(db, event, user, sos_text(user, event), "sos")


async def notify_status(db: AsyncDatabase, event_id: ObjectId, status: str) -> int:
    event = await db.sos_events.find_one({"_id": event_id})
    if event is None or not event.get("notified"):
        return 0
    user = await db.users.find_one({"_id": event["user_id"]})
    if user is None:
        return 0
    return await _queue_for_contacts(db, event, user, followup_text(user, event, status), "update")


async def claim_outbound(db: AsyncDatabase, limit: int) -> list[dict]:
    """Atomically hand pending messages to the gateway phone (stale claims are re-offered)."""
    now = datetime.now(UTC)
    claimed = []
    for _ in range(limit):
        doc = await db.sms_outbound.find_one_and_update(
            {
                "$or": [
                    {"status": "pending"},
                    {"status": "claimed", "updated_at": {"$lt": now - CLAIM_TIMEOUT}},
                ]
            },
            {"$set": {"status": "claimed", "updated_at": now}, "$inc": {"attempts": 1}},
            sort=[("created_at", 1)],
            return_document=ReturnDocument.AFTER,
        )
        if doc is None:
            break
        claimed.append(doc)
    return claimed


async def report_outbound(db: AsyncDatabase, msg_id: ObjectId, ok: bool, error: str | None) -> dict | None:
    msg = await db.sms_outbound.find_one({"_id": msg_id})
    if msg is None:
        return None
    if ok:
        status = "sent"
    else:
        status = "failed" if msg["attempts"] >= MAX_ATTEMPTS else "pending"
    return await db.sms_outbound.find_one_and_update(
        {"_id": msg_id},
        {"$set": {"status": status, "error": error, "updated_at": datetime.now(UTC)}},
        return_document=ReturnDocument.AFTER,
    )
