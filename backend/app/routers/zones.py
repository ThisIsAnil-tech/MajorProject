from datetime import UTC, datetime
from typing import Annotated

from bson import ObjectId
from bson.errors import InvalidId
from fastapi import APIRouter, HTTPException, Query
from pymongo.errors import OperationFailure

from app.core.db import get_db
from app.core.security import Admin, CurrentUser
from app.schemas import IncidentIn, ZoneIn, ZoneOut

router = APIRouter(prefix="/api/v1", tags=["zones"])


def _out(z: dict) -> ZoneOut:
    return ZoneOut(
        id=str(z["_id"]),
        name=z["name"],
        description=z["description"],
        polygon=z["polygon"],
        min_risk=z["min_risk"],
        active=z["active"],
        updated_at=z["updated_at"],
    )


def _oid(value: str) -> ObjectId:
    try:
        return ObjectId(value)
    except InvalidId as e:
        raise HTTPException(404, "Zone not found") from e


@router.get("/zones", response_model=list[ZoneOut])
async def list_zones(
    _: CurrentUser,
    bbox: Annotated[str | None, Query(description="minLon,minLat,maxLon,maxLat")] = None,
    include_inactive: bool = False,
) -> list[ZoneOut]:
    query: dict = {} if include_inactive else {"active": True}
    if bbox:
        try:
            x1, y1, x2, y2 = (float(v) for v in bbox.split(","))
        except ValueError as e:
            raise HTTPException(422, "bbox must be minLon,minLat,maxLon,maxLat") from e
        box = {"type": "Polygon", "coordinates": [[[x1, y1], [x2, y1], [x2, y2], [x1, y2], [x1, y1]]]}
        query["polygon"] = {"$geoIntersects": {"$geometry": box}}
    return [_out(z) async for z in get_db().zones.find(query).limit(2000)]


async def _write_zone(op, *args):
    try:
        return await op(*args)
    except OperationFailure as e:  # e.g. self-intersecting polygon rejected by the 2dsphere index
        raise HTTPException(422, f"Invalid polygon: {e.details.get('errmsg', e) if e.details else e}") from e


@router.post("/zones", response_model=ZoneOut, status_code=201)
async def create_zone(body: ZoneIn, _: Admin) -> ZoneOut:
    doc = {**body.model_dump(), "updated_at": datetime.now(UTC)}
    res = await _write_zone(get_db().zones.insert_one, doc)
    doc["_id"] = res.inserted_id
    return _out(doc)


@router.put("/zones/{zone_id}", response_model=ZoneOut)
async def update_zone(zone_id: str, body: ZoneIn, _: Admin) -> ZoneOut:
    doc = {**body.model_dump(), "updated_at": datetime.now(UTC)}
    res = await _write_zone(get_db().zones.update_one, {"_id": _oid(zone_id)}, {"$set": doc})
    if res.matched_count == 0:
        raise HTTPException(404, "Zone not found")
    return _out({**doc, "_id": _oid(zone_id)})


@router.delete("/zones/{zone_id}", status_code=204)
async def delete_zone(zone_id: str, _: Admin) -> None:
    res = await get_db().zones.delete_one({"_id": _oid(zone_id)})
    if res.deleted_count == 0:
        raise HTTPException(404, "Zone not found")


@router.post("/incidents", status_code=201)
async def import_incidents(body: list[IncidentIn], _: Admin) -> dict:
    """Bulk-import historical incidents (feeds the R_hist risk component)."""
    if not body:
        return {"inserted": 0}
    if len(body) > 5000:
        raise HTTPException(413, "At most 5000 incidents per request")
    docs = [
        {
            "location": {"type": "Point", "coordinates": [i.lon, i.lat]},
            "occurred_at": i.occurred_at,
            "kind": i.kind,
            "source": i.source,
        }
        for i in body
    ]
    res = await get_db().incidents.insert_many(docs)
    return {"inserted": len(res.inserted_ids)}
