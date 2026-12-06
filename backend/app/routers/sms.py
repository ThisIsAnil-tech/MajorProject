import hmac
from datetime import UTC, datetime
from typing import Annotated

from bson import ObjectId
from bson.errors import InvalidId
from fastapi import APIRouter, BackgroundTasks, Depends, Header, HTTPException, Query
from fastapi.responses import JSONResponse

from app.core.config import get_settings
from app.core.db import get_db
from app.protocol.sos_codec import MAGIC, SosFormatError, Tier, parse_sms
from app.schemas import SmsInboundIn, SmsOutboundOut, SmsResultIn
from app.services import notify
from app.services.events import after_intake
from app.services.sos_intake import SosRejected, accept_sos

router = APIRouter(prefix="/api/v1/sms", tags=["sms"])


async def gateway_auth(x_gateway_token: Annotated[str | None, Header()] = None) -> None:
    expected = get_settings().sms_gateway_token
    if not x_gateway_token or not hmac.compare_digest(x_gateway_token, expected):
        raise HTTPException(401, "Bad gateway token")


Gateway = Depends(gateway_auth)


@router.post("/inbound", dependencies=[Gateway])
async def sms_inbound(body: SmsInboundIn, tasks: BackgroundTasks) -> JSONResponse:
    """Webhook for the SMS gateway (Tier 2). The gateway forwards every SMS it
    receives; anything that is not a GT1 SOS is logged and ignored."""

    db = get_db()
    log = {"from": body.sender, "body": body.body, "received_at": datetime.now(UTC)}
    text = body.body.strip()
    if not text.startswith(MAGIC + ";"):
        await db.sms_inbound.insert_one({**log, "result": "ignored"})
        return JSONResponse({"ignored": True}, status_code=202)

    try:
        fields, sig = parse_sms(text)
        res = await accept_sos(db, fields, sig, tier=Tier.SMS)
    except SosFormatError as e:
        await db.sms_inbound.insert_one({**log, "result": f"malformed: {e}"})
        raise HTTPException(422, f"Malformed SOS SMS: {e}") from e
    except SosRejected as e:
        await db.sms_inbound.insert_one({**log, "result": f"rejected: {e.detail}"})
        raise HTTPException(e.status_code, e.detail) from e

    await db.sms_inbound.insert_one({**log, "result": "accepted", "event_id": res.event_id})
    tasks.add_task(after_intake, res.event_id, res.duplicate)
    return JSONResponse({"event_id": res.event_id, "duplicate": res.duplicate, "status": res.status})


def _outbound_out(m: dict) -> SmsOutboundOut:
    return SmsOutboundOut(id=str(m["_id"]), to=m["to"], body=m["body"], attempts=m["attempts"], status=m["status"])


@router.get("/outbound", response_model=list[SmsOutboundOut], dependencies=[Gateway])
async def sms_outbound(limit: Annotated[int, Query(ge=1, le=20)] = 10) -> list[SmsOutboundOut]:
    """The gateway phone polls this and sends each message from its own SIM.
    Messages are claimed; a claim not reported within 5 minutes is offered again."""
    return [_outbound_out(m) for m in await notify.claim_outbound(get_db(), limit)]


@router.post("/outbound/{msg_id}/result", response_model=SmsOutboundOut, dependencies=[Gateway])
async def sms_outbound_result(msg_id: str, body: SmsResultIn) -> SmsOutboundOut:
    try:
        oid = ObjectId(msg_id)
    except InvalidId as e:
        raise HTTPException(404, "Message not found") from e
    m = await notify.report_outbound(get_db(), oid, body.ok, body.error)
    if m is None:
        raise HTTPException(404, "Message not found")
    return _outbound_out(m)
