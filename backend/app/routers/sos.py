import uuid
from datetime import UTC, datetime
from typing import Annotated

from bson import ObjectId
from bson.errors import InvalidId
from fastapi import APIRouter, BackgroundTasks, HTTPException, Query

from app.core.db import get_db
from app.core.security import CurrentUser, OptionalUser, Staff
from app.protocol.sos_codec import SignedFields, SosFormatError, Tier
from app.schemas import SmsLogOut, SosAccepted, SosEventOut, SosIn, SosStatus, SosStatusIn
from app.services.events import after_intake, after_status_change
from app.services.sos_intake import SosRejected, accept_sos

router = APIRouter(prefix="/api/v1/sos", tags=["sos"])

TERMINAL = {"RESOLVED", "FALSE_ALARM", "CANCELLED"}


def event_out(e: dict, user: dict | None = None) -> SosEventOut:
    lon, lat = e["location"]["coordinates"]
    return SosEventOut(
        id=str(e["_id"]),
        sos_id=e["sos_id"],
        user_id=str(e["user_id"]),
        user_name=user["name"] if user else None,
        user_phone=user["phone"] if user else None,
        lat=lat,
        lon=lon,
        accuracy_m=e["accuracy_m"],
        trigger=e["trigger"],
        confidence=e["confidence"],
        risk=e["risk"],
        created_at=e["created_at"],
        received_at=e["received_at"],
        first_tier=e["first_tier"],
        deliveries=[
            {**d, "relayed_by": str(d["relayed_by"]) if d.get("relayed_by") else None} for d in e["deliveries"]
        ],
        battery_pct=e.get("battery_pct"),
        status=e["status"],
        assigned_to=str(e["assigned_to"]) if e.get("assigned_to") else None,
        notes=[{**n, "by": str(n["by"])} for n in e.get("notes", [])],
    )


def _oid(value: str) -> ObjectId:
    try:
        return ObjectId(value)
    except InvalidId as e:
        raise HTTPException(404, "SOS event not found") from e


@router.post("", response_model=SosAccepted)
async def submit_sos(body: SosIn, user: OptionalUser, tasks: BackgroundTasks) -> SosAccepted:
    """Internet tier and mesh upload.

    Authentication is optional on purpose: the HMAC signature proves which
    device created the SOS, and an expired login must never block an
    emergency. If a *different* logged-in user uploads it, that user is a mesh
    relay and is recorded as such.
    """
    try:
        fields = SignedFields(
            sos_id=uuid.UUID(body.sos_id),
            user_id=body.user_id,
            lat=body.lat,
            lon=body.lon,
            accuracy_m=body.accuracy_m,
            trigger=body.trigger,
            confidence=body.confidence,
            risk=body.risk,
            created_at=body.created_at,
        )
    except SosFormatError as e:
        raise HTTPException(422, str(e)) from e

    tier, relayed_by = body.tier, None
    if user is not None and str(user["_id"]) != body.user_id:
        tier, relayed_by = Tier.MESH, str(user["_id"])
    hop_count = body.hop_count if tier == Tier.MESH else 0

    try:
        res = await accept_sos(
            get_db(),
            fields,
            body.sig,
            tier=tier,
            hop_count=hop_count,
            relayed_by=relayed_by,
            battery_pct=body.battery_pct,
            route=[h.model_dump() for h in body.route] if tier == Tier.MESH and body.route else None,
        )
    except SosRejected as e:
        raise HTTPException(e.status_code, e.detail) from e
    tasks.add_task(after_intake, res.event_id, res.duplicate)
    return SosAccepted(event_id=res.event_id, sos_id=str(fields.sos_id), duplicate=res.duplicate, status=res.status)


@router.post("/{sos_id}/cancel", response_model=SosEventOut)
async def cancel_sos(sos_id: str, user: CurrentUser, tasks: BackgroundTasks) -> SosEventOut:
    """The tourist marks their own SOS as a false alarm."""
    db = get_db()
    e = await db.sos_events.find_one_and_update(
        {"sos_id": sos_id, "user_id": user["_id"], "status": {"$in": ["OPEN", "ACKNOWLEDGED"]}},
        {
            "$set": {"status": "CANCELLED"},
            "$push": {"notes": {"by": user["_id"], "at": datetime.now(UTC), "text": "Cancelled by tourist"}},
        },
        return_document=True,
    )
    if e is None:
        raise HTTPException(404, "No open SOS with that id")
    tasks.add_task(after_status_change, str(e["_id"]), "CANCELLED")
    return event_out(e, user)


@router.get("/mine", response_model=list[SosEventOut])
async def my_events(user: CurrentUser, limit: Annotated[int, Query(ge=1, le=100)] = 20) -> list[SosEventOut]:
    cursor = get_db().sos_events.find({"user_id": user["_id"]}).sort("received_at", -1).limit(limit)
    return [event_out(e, user) async for e in cursor]


@router.get("", response_model=list[SosEventOut])
async def list_events(
    _: Staff,
    status: Annotated[list[SosStatus] | None, Query()] = None,
    limit: Annotated[int, Query(ge=1, le=500)] = 100,
) -> list[SosEventOut]:
    db = get_db()
    query = {"status": {"$in": status}} if status else {}
    events = [e async for e in db.sos_events.find(query).sort("received_at", -1).limit(limit)]
    users = {u["_id"]: u async for u in db.users.find({"_id": {"$in": list({e["user_id"] for e in events})}})}
    return [event_out(e, users.get(e["user_id"])) for e in events]


@router.get("/{event_id}", response_model=SosEventOut)
async def get_event(event_id: str, user: CurrentUser) -> SosEventOut:
    db = get_db()
    e = await db.sos_events.find_one({"_id": _oid(event_id)})
    if e is None or (user["role"] == "tourist" and e["user_id"] != user["_id"]):
        raise HTTPException(404, "SOS event not found")
    return event_out(e, await db.users.find_one({"_id": e["user_id"]}))


@router.patch("/{event_id}/status", response_model=SosEventOut)
async def update_status(event_id: str, body: SosStatusIn, staff: Staff, tasks: BackgroundTasks) -> SosEventOut:
    db = get_db()
    now = datetime.now(UTC)
    allowed_from = ["OPEN"] if body.status == "ACKNOWLEDGED" else ["OPEN", "ACKNOWLEDGED"]
    update: dict = {
        "$set": {"status": body.status, f"status_times.{body.status}": now},
        "$push": {"notes": {"by": staff["_id"], "at": now, "text": body.note or f"Status -> {body.status}"}},
    }
    if body.assign_to_me:
        update["$set"]["assigned_to"] = staff["_id"]
    e = await db.sos_events.find_one_and_update(
        {"_id": _oid(event_id), "status": {"$in": allowed_from}}, update, return_document=True
    )
    if e is None:
        if await db.sos_events.find_one({"_id": _oid(event_id)}, {"_id": 1}) is None:
            raise HTTPException(404, "SOS event not found")
        raise HTTPException(409, f"Cannot move to {body.status} from the current status")
    tasks.add_task(after_status_change, str(e["_id"]), body.status)
    return event_out(e, await db.users.find_one({"_id": e["user_id"]}))


@router.get("/{event_id}/sms", response_model=list[SmsLogOut])
async def event_sms(event_id: str, _: Staff) -> list[SmsLogOut]:
    """Contact SMS queued for this event and whether the gateway sent them."""
    cursor = get_db().sms_outbound.find({"event_id": _oid(event_id)}).sort("created_at", 1)
    return [
        SmsLogOut(
            id=str(m["_id"]),
            kind=m["kind"],
            to=m["to"],
            contact_name=m["contact_name"],
            body=m["body"],
            status=m["status"],
            attempts=m["attempts"],
            error=m.get("error"),
            created_at=m["created_at"],
            updated_at=m["updated_at"],
        )
        async for m in cursor
    ]
