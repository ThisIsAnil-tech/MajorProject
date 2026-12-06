from datetime import UTC, datetime

from bson import ObjectId
from bson.errors import InvalidId
from fastapi import APIRouter, HTTPException, status
from pymongo import ReturnDocument
from pymongo.errors import DuplicateKeyError

from app.core.db import get_db
from app.core.security import Admin, CurrentUser, create_token, hash_password, verify_password
from app.schemas import LoginIn, RegisterIn, StaffCreateIn, StaffOut, StaffUpdateIn, TokenOut, UserOut

router = APIRouter(prefix="/api/v1/auth", tags=["auth"])

# Constant hash so login timing does not reveal whether a phone number exists.
_DUMMY_HASH = hash_password("timing-equaliser-not-a-real-password")


def user_out(u: dict) -> UserOut:
    return UserOut(id=str(u["_id"]), name=u["name"], phone=u["phone"], role=u["role"], created_at=u["created_at"])


async def _create_user(name: str, phone: str, password: str, role: str) -> dict:
    doc = {
        "name": name,
        "phone": phone,
        "password_hash": hash_password(password),
        "role": role,
        "created_at": datetime.now(UTC),
        "disabled": False,
    }
    try:
        res = await get_db().users.insert_one(doc)
    except DuplicateKeyError as e:
        raise HTTPException(status.HTTP_409_CONFLICT, "Phone number already registered") from e
    doc["_id"] = res.inserted_id
    return doc


@router.post("/register", response_model=TokenOut, status_code=201)
async def register(body: RegisterIn) -> TokenOut:
    user = await _create_user(body.name, body.phone, body.password, "tourist")
    return TokenOut(access_token=create_token(str(user["_id"]), user["role"]), user=user_out(user))


@router.post("/login", response_model=TokenOut)
async def login(body: LoginIn) -> TokenOut:
    user = await get_db().users.find_one({"phone": body.phone, "disabled": {"$ne": True}})
    ok = verify_password(body.password, user["password_hash"] if user else _DUMMY_HASH)
    if not user or not ok:
        raise HTTPException(status.HTTP_401_UNAUTHORIZED, "Wrong phone number or password")
    return TokenOut(access_token=create_token(str(user["_id"]), user["role"]), user=user_out(user))


@router.get("/me", response_model=UserOut)
async def me(user: CurrentUser) -> UserOut:
    return user_out(user)


@router.post("/staff", response_model=UserOut, status_code=201)
async def create_staff(body: StaffCreateIn, _: Admin) -> UserOut:
    return user_out(await _create_user(body.name, body.phone, body.password, body.role))


def staff_out(u: dict) -> StaffOut:
    return StaffOut(**user_out(u).model_dump(), disabled=bool(u.get("disabled")))


@router.get("/staff", response_model=list[StaffOut])
async def list_staff(_: Admin) -> list[StaffOut]:
    cursor = get_db().users.find({"role": {"$in": ["responder", "admin"]}}).sort("created_at", 1)
    return [staff_out(u) async for u in cursor]


@router.patch("/staff/{user_id}", response_model=StaffOut)
async def update_staff(user_id: str, body: StaffUpdateIn, admin: Admin) -> StaffOut:
    try:
        oid = ObjectId(user_id)
    except InvalidId as e:
        raise HTTPException(404, "Staff member not found") from e
    if oid == admin["_id"]:
        raise HTTPException(409, "You cannot change your own account here")
    changes = body.model_dump(exclude_none=True)
    if not changes:
        raise HTTPException(422, "Nothing to change")
    u = await get_db().users.find_one_and_update(
        {"_id": oid, "role": {"$in": ["responder", "admin"]}},
        {"$set": changes},
        return_document=ReturnDocument.AFTER,
    )
    if u is None:
        raise HTTPException(404, "Staff member not found")
    return staff_out(u)
