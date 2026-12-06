"""What happens after an SOS changes: live dashboard push and contact SMS.

Runs as a FastAPI background task, so a slow dashboard socket never delays the
reply to the phone. Failures are logged, never raised: the SOS is already stored.
"""

from __future__ import annotations

import logging

from bson import ObjectId

from app.core.db import get_db
from app.services import notify
from app.services.hub import hub

log = logging.getLogger(__name__)

# Statuses that are worth an SMS to the tourist's contacts.
NOTIFY_STATUSES = {"CANCELLED", "FALSE_ALARM", "RESOLVED"}


async def _publish(event_id: ObjectId, kind: str) -> None:
    from app.routers.sos import event_out  # local import: router imports this module

    db = get_db()
    e = await db.sos_events.find_one({"_id": event_id})
    if e is None:
        return
    user = await db.users.find_one({"_id": e["user_id"]})
    await hub.publish({"type": kind, "event": event_out(e, user).model_dump(mode="json")})


async def after_intake(event_id: str, duplicate: bool) -> None:
    oid = ObjectId(event_id)
    try:
        if not duplicate:
            await notify.notify_new_sos(get_db(), oid)
        await _publish(oid, "sos.updated" if duplicate else "sos.new")
    except Exception:
        log.exception("post-intake processing failed for %s", event_id)


async def after_status_change(event_id: str, status: str) -> None:
    oid = ObjectId(event_id)
    try:
        if status in NOTIFY_STATUSES:
            await notify.notify_status(get_db(), oid, status)
        await _publish(oid, "sos.updated")
    except Exception:
        log.exception("post-status processing failed for %s", event_id)
