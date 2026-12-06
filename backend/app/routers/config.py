from fastapi import APIRouter

from app.core.config import get_settings
from app.protocol.sos_codec import PROTOCOL_VERSION

router = APIRouter(prefix="/api/v1", tags=["config"])


@router.get("/config")
async def public_config() -> dict:
    """Public settings the app caches for offline use."""
    s = get_settings()
    return {
        "protocol_version": PROTOCOL_VERSION,
        "sms_gateway_number": s.sms_gateway_number or None,
        "sos_max_age_s": s.sos_max_age_s,
    }
