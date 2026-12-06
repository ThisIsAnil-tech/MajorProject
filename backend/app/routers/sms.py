import hmac
from datetime import UTC, datetime
from typing import Annotated

from fastapi import APIRouter, Header, HTTPException
from fastapi.responses import JSONResponse

from app.core.config import get_settings
from app.core.db import get_db
from app.protocol.sos_codec import MAGIC, SosFormatError, Tier, parse_sms
from app.schemas import SmsInboundIn
from app.services.sos_intake import SosRejected, accept_sos

router = APIRouter(prefix="/api/v1/sms", tags=["sms"])


@router.post("/inbound")
async def sms_inbound(
    body: SmsInboundIn,
    x_gateway_token: Annotated[str | None, Header()] = None,
) -> JSONResponse:
    """Webhook for the SMS gateway (Tier 2). The gateway forwards every SMS it
    receives; anything that is not a GT1 SOS is logged and ignored."""
    expected = get_settings().sms_gateway_token
    if not x_gateway_token or not hmac.compare_digest(x_gateway_token, expected):
        raise HTTPException(401, "Bad gateway token")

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
    return JSONResponse({"event_id": res.event_id, "duplicate": res.duplicate, "status": res.status})
