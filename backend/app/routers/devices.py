import base64
import os
from datetime import UTC, datetime

from bson import ObjectId
from bson.errors import InvalidId
from fastapi import APIRouter, HTTPException, status

from app.core.crypto import encrypt_key
from app.core.db import get_db
from app.core.security import CurrentUser
from app.protocol.sos_codec import DEVICE_KEY_BYTES
from app.schemas import DeviceCreatedOut, DeviceIn, DeviceOut

router = APIRouter(prefix="/api/v1/devices", tags=["devices"])
MAX_ACTIVE_DEVICES = 3


def _out(d: dict) -> DeviceOut:
    return DeviceOut(id=str(d["_id"]), label=d["label"], created_at=d["created_at"], revoked=d["revoked"])


@router.post("", response_model=DeviceCreatedOut, status_code=201)
async def register_device(body: DeviceIn, user: CurrentUser) -> DeviceCreatedOut:
    db = get_db()
    active = await db.devices.count_documents({"user_id": user["_id"], "revoked": False})
    if active >= MAX_ACTIVE_DEVICES:
        raise HTTPException(status.HTTP_409_CONFLICT, f"At most {MAX_ACTIVE_DEVICES} active devices; revoke one first")
    device_id = ObjectId()
    key = os.urandom(DEVICE_KEY_BYTES)
    doc = {
        "_id": device_id,
        "user_id": user["_id"],
        "label": body.label,
        "key_enc": encrypt_key(key, str(device_id)),
        "created_at": datetime.now(UTC),
        "revoked": False,
    }
    await db.devices.insert_one(doc)
    return DeviceCreatedOut(**_out(doc).model_dump(), device_key=base64.b64encode(key).decode())


@router.get("", response_model=list[DeviceOut])
async def list_devices(user: CurrentUser) -> list[DeviceOut]:
    return [_out(d) async for d in get_db().devices.find({"user_id": user["_id"]}).sort("created_at", -1)]


@router.delete("/{device_id}", status_code=204)
async def revoke_device(device_id: str, user: CurrentUser) -> None:
    try:
        oid = ObjectId(device_id)
    except InvalidId as e:
        raise HTTPException(404, "Device not found") from e
    res = await get_db().devices.update_one({"_id": oid, "user_id": user["_id"]}, {"$set": {"revoked": True}})
    if res.matched_count == 0:
        raise HTTPException(404, "Device not found")
