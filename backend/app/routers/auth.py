from datetime import UTC, datetime

from fastapi import APIRouter, HTTPException, status
from pymongo.errors import DuplicateKeyError

from app.core.db import get_db
from app.core.security import Admin, CurrentUser, create_token, hash_password, verify_password
from app.schemas import LoginIn, RegisterIn, StaffCreateIn, TokenOut, UserOut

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
