from bson import ObjectId
from bson.errors import InvalidId
from fastapi import APIRouter, HTTPException, status

from app.core.db import get_db
from app.core.security import CurrentUser
from app.schemas import ContactIn, ContactOut

router = APIRouter(prefix="/api/v1/contacts", tags=["contacts"])
MAX_CONTACTS = 5


def _out(c: dict) -> ContactOut:
    return ContactOut(id=str(c["_id"]), name=c["name"], phone=c["phone"], relation=c["relation"])


def _oid(value: str) -> ObjectId:
    try:
        return ObjectId(value)
    except InvalidId as e:
        raise HTTPException(404, "Contact not found") from e


@router.get("", response_model=list[ContactOut])
async def list_contacts(user: CurrentUser) -> list[ContactOut]:
    return [_out(c) async for c in get_db().contacts.find({"user_id": user["_id"]})]


@router.post("", response_model=ContactOut, status_code=201)
async def add_contact(body: ContactIn, user: CurrentUser) -> ContactOut:
    db = get_db()
    if await db.contacts.count_documents({"user_id": user["_id"]}) >= MAX_CONTACTS:
        raise HTTPException(status.HTTP_409_CONFLICT, f"At most {MAX_CONTACTS} emergency contacts")
    doc = {"user_id": user["_id"], **body.model_dump()}
    res = await db.contacts.insert_one(doc)
    doc["_id"] = res.inserted_id
    return _out(doc)


@router.put("/{contact_id}", response_model=ContactOut)
async def update_contact(contact_id: str, body: ContactIn, user: CurrentUser) -> ContactOut:
    oid = _oid(contact_id)
    res = await get_db().contacts.update_one({"_id": oid, "user_id": user["_id"]}, {"$set": body.model_dump()})
    if res.matched_count == 0:
        raise HTTPException(404, "Contact not found")
    return ContactOut(id=contact_id, **body.model_dump())


@router.delete("/{contact_id}", status_code=204)
async def delete_contact(contact_id: str, user: CurrentUser) -> None:
    res = await get_db().contacts.delete_one({"_id": _oid(contact_id), "user_id": user["_id"]})
    if res.deleted_count == 0:
        raise HTTPException(404, "Contact not found")
