from datetime import datetime
from typing import Annotated, Literal

from pydantic import BaseModel, ConfigDict, Field, StringConstraints, field_validator

from app.protocol.sos_codec import Tier, Trigger

Phone = Annotated[str, StringConstraints(pattern=r"^\+[1-9]\d{7,14}$")]  # E.164
UserId = Annotated[str, StringConstraints(pattern=r"^[0-9a-f]{24}$")]
Password = Annotated[str, StringConstraints(min_length=8, max_length=128)]
Name = Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=80)]


# ---------- auth ----------
class RegisterIn(BaseModel):
    name: Name
    phone: Phone
    password: Password


class LoginIn(BaseModel):
    phone: Phone
    password: str


class UserOut(BaseModel):
    id: str
    name: str
    phone: str
    role: str
    created_at: datetime


class TokenOut(BaseModel):
    access_token: str
    token_type: str = "bearer"  # noqa: S105
    user: UserOut


class StaffCreateIn(RegisterIn):
    role: Literal["responder", "admin"]


class StaffOut(UserOut):
    disabled: bool


class StaffUpdateIn(BaseModel):
    disabled: bool | None = None
    role: Literal["responder", "admin"] | None = None


# ---------- devices ----------
class DeviceIn(BaseModel):
    label: Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=60)] = "Android phone"


class DeviceOut(BaseModel):
    id: str
    label: str
    created_at: datetime
    revoked: bool


class DeviceCreatedOut(DeviceOut):
    device_key: str = Field(description="base64 of the 32-byte HMAC key. Shown ONCE; store in Android Keystore.")


# ---------- contacts ----------
class ContactIn(BaseModel):
    name: Name
    phone: Phone
    relation: Annotated[str, StringConstraints(strip_whitespace=True, max_length=40)] = ""


class ContactOut(ContactIn):
    id: str


# ---------- SOS ----------
class RouteHop(BaseModel):
    """One mesh relay the SOS passed through (unsigned, informational; docs/sos-protocol.md §4.3)."""

    model_config = ConfigDict(extra="forbid")

    node: Annotated[str, StringConstraints(pattern=r"^[0-9a-f]{4,16}$")]
    lat: float | None = Field(default=None, ge=-90, le=90)
    lon: float | None = Field(default=None, ge=-180, le=180)
    at_ms: int = Field(ge=0)


class SosIn(BaseModel):
    """Protocol v1 JSON (docs/sos-protocol.md §4.1)."""

    model_config = ConfigDict(extra="forbid")

    v: Literal[1]
    sos_id: str
    user_id: UserId
    lat: float = Field(ge=-90, le=90)
    lon: float = Field(ge=-180, le=180)
    accuracy_m: int = Field(ge=0, le=1_000_000)
    trigger: Trigger
    confidence: int | None = Field(default=None, ge=0, le=100)
    risk: int = Field(ge=0, le=100)
    created_at: int = Field(ge=0)
    sig: Annotated[str, StringConstraints(pattern=r"^[A-Za-z0-9_-]{16}$")]
    tier: Literal[Tier.INTERNET, Tier.MESH] = Tier.INTERNET
    hop_count: int = Field(default=0, ge=0, le=16)
    relayed_by: UserId | None = None
    battery_pct: int | None = Field(default=None, ge=0, le=100)
    route: list[RouteHop] | None = None

    @field_validator("route", mode="before")
    @classmethod
    def _route(cls, v: object) -> list[RouteHop] | None:
        """Extra information only: a bad route is dropped, it must never block the SOS itself."""
        if not isinstance(v, list) or not v or len(v) > 16:
            return None
        try:
            return [RouteHop.model_validate(h) for h in v]
        except ValueError:
            return None

    @field_validator("sos_id")
    @classmethod
    def _uuid(cls, v: str) -> str:
        import uuid

        return str(uuid.UUID(v))


class SosAccepted(BaseModel):
    event_id: str
    sos_id: str
    duplicate: bool
    status: str


SosStatus = Literal["OPEN", "ACKNOWLEDGED", "RESOLVED", "FALSE_ALARM", "CANCELLED"]


class DeliveryOut(BaseModel):
    tier: Tier
    hop_count: int
    relayed_by: str | None
    received_at: datetime
    route: list[RouteHop] | None = None


class SosEventOut(BaseModel):
    id: str
    sos_id: str
    user_id: str
    user_name: str | None = None
    user_phone: str | None = None
    lat: float
    lon: float
    accuracy_m: int
    trigger: Trigger
    confidence: int | None
    risk: int
    created_at: datetime
    received_at: datetime
    first_tier: Tier
    deliveries: list[DeliveryOut]
    battery_pct: int | None
    status: SosStatus
    assigned_to: str | None
    notes: list[dict]


class SosStatusIn(BaseModel):
    status: Literal["ACKNOWLEDGED", "RESOLVED", "FALSE_ALARM"]
    note: Annotated[str, StringConstraints(strip_whitespace=True, max_length=500)] = ""
    assign_to_me: bool = False


# ---------- SMS gateway ----------
class SmsInboundIn(BaseModel):
    sender: Annotated[str, StringConstraints(max_length=32)] = Field(alias="from")
    body: Annotated[str, StringConstraints(max_length=1600)]

    model_config = ConfigDict(populate_by_name=True)


class SmsOutboundOut(BaseModel):
    id: str
    to: str
    body: str
    attempts: int
    status: str


class SmsResultIn(BaseModel):
    ok: bool
    error: Annotated[str, StringConstraints(max_length=200)] | None = None


class SmsLogOut(BaseModel):
    id: str
    kind: str
    to: str
    contact_name: str
    body: str
    status: str
    attempts: int
    error: str | None = None
    created_at: datetime
    updated_at: datetime


# ---------- zones ----------
class GeoPolygon(BaseModel):
    type: Literal["Polygon"]
    coordinates: list[list[list[float]]]

    @field_validator("coordinates")
    @classmethod
    def _closed_ring(cls, v: list[list[list[float]]]) -> list[list[list[float]]]:
        if not v or len(v[0]) < 4:
            raise ValueError("outer ring needs at least 4 positions")
        for ring in v:
            if ring[0] != ring[-1]:
                raise ValueError("each ring must be closed (first position == last)")
            for pos in ring:
                if len(pos) != 2 or not (-180 <= pos[0] <= 180 and -90 <= pos[1] <= 90):
                    raise ValueError("positions are [lon, lat] within range")
        return v


class ZoneIn(BaseModel):
    name: Name
    description: Annotated[str, StringConstraints(max_length=500)] = ""
    polygon: GeoPolygon
    min_risk: int = Field(default=60, ge=0, le=100, description="Risk floor inside this zone")
    active: bool = True


class ZoneOut(ZoneIn):
    id: str
    updated_at: datetime


# ---------- incidents (history signal) ----------
class IncidentIn(BaseModel):
    lat: float = Field(ge=-90, le=90)
    lon: float = Field(ge=-180, le=180)
    occurred_at: datetime
    kind: Annotated[str, StringConstraints(max_length=60)]
    source: Annotated[str, StringConstraints(max_length=120)] = ""


# ---------- risk ----------
class RiskOut(BaseModel):
    lat: float
    lon: float
    risk: int
    components: dict[str, int | None]
    weights_used: dict[str, float]
    zone: dict | None
    in_high_risk_zone: bool
    news: dict | None = None
    weather: dict | None = None
    computed_at: datetime


# ---------- stats ----------
class StatsOut(BaseModel):
    since: datetime
    total: int
    open: int
    by_status: dict[str, int]
    by_trigger: dict[str, int]
    by_tier: dict[str, int]
    daily: list[dict]
    median_ack_s: float | None
    median_resolve_s: float | None
    sms_outbound: dict[str, int]
    by_hops: dict[str, int] = {}
    median_delivery_s: dict[str, float] = {}
