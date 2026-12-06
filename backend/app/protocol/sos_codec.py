"""Reference implementation of the SOS protocol v1 (see docs/sos-protocol.md).

This module has no framework dependencies so the same logic can be ported
line-by-line to Kotlin and checked against shared/test_vectors.json.
"""

from __future__ import annotations

import base64
import hashlib
import hmac
import math
import re
import uuid
from dataclasses import dataclass
from enum import StrEnum

MAGIC = "GT1"
PROTOCOL_VERSION = 1
SIG_BYTES = 12  # truncated HMAC length -> 16 base64url chars
SIG_LEN = 16
DEVICE_KEY_BYTES = 32


class Trigger(StrEnum):
    SCREAM = "SCREAM"
    GLASS_BREAK = "GLASS_BREAK"
    GPS_STOPPAGE = "GPS_STOPPAGE"
    MANUAL = "MANUAL"


class Tier(StrEnum):
    INTERNET = "INTERNET"
    SMS = "SMS"
    MESH = "MESH"


TRIGGER_TO_CODE = {
    Trigger.SCREAM: "S",
    Trigger.GLASS_BREAK: "G",
    Trigger.GPS_STOPPAGE: "P",
    Trigger.MANUAL: "M",
}
CODE_TO_TRIGGER = {v: k for k, v in TRIGGER_TO_CODE.items()}
AUDIO_TRIGGERS = {Trigger.SCREAM, Trigger.GLASS_BREAK}

_USER_ID_RE = re.compile(r"^[0-9a-f]{24}$")
_COORD_RE = re.compile(r"^-?\d{1,3}\.\d{5}$")
_INT_RE = re.compile(r"^\d{1,10}$")
_B64_RE = re.compile(r"^[A-Za-z0-9_-]+$")


class SosFormatError(ValueError):
    """Raised when an SOS message does not follow protocol v1."""


@dataclass(frozen=True)
class SignedFields:
    """The fields covered by the signature (protocol §1)."""

    sos_id: uuid.UUID
    user_id: str
    lat: float
    lon: float
    accuracy_m: int
    trigger: Trigger
    confidence: int | None
    risk: int
    created_at: int

    def __post_init__(self) -> None:
        if not _USER_ID_RE.match(self.user_id):
            raise SosFormatError("user_id must be 24 lower-case hex chars")
        if not -90.0 <= self.lat <= 90.0:
            raise SosFormatError("lat out of range")
        if not -180.0 <= self.lon <= 180.0:
            raise SosFormatError("lon out of range")
        if not 0 <= self.accuracy_m <= 1_000_000:
            raise SosFormatError("accuracy_m out of range")
        if not 0 <= self.risk <= 100:
            raise SosFormatError("risk out of range")
        if self.created_at < 0:
            raise SosFormatError("created_at must be >= 0")
        if self.trigger in AUDIO_TRIGGERS:
            if self.confidence is None or not 0 <= self.confidence <= 100:
                raise SosFormatError("audio triggers need confidence 0-100")
        elif self.confidence is not None:
            raise SosFormatError("confidence must be null for non-audio triggers")


def _b64(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode("ascii")


def _unb64(text: str) -> bytes:
    if not _B64_RE.match(text):
        raise SosFormatError("invalid base64url")
    return base64.urlsafe_b64decode(text + "=" * (-len(text) % 4))


def encode_sos_id(sos_id: uuid.UUID) -> str:
    return _b64(sos_id.bytes)


def decode_sos_id(text: str) -> uuid.UUID:
    if len(text) != 22:
        raise SosFormatError("sos id must be 22 chars")
    raw = _unb64(text)
    if len(raw) != 16:
        raise SosFormatError("sos id must decode to 16 bytes")
    return uuid.UUID(bytes=raw)


def coord_e5(value: float) -> int:
    """Degrees -> integer 1e-5 degrees, rounding half up.

    Defined as floor(value * 100000 + 0.5) on IEEE-754 doubles so Kotlin
    (`floor(v * 100000.0 + 0.5).toLong()`) gives the identical integer.
    """
    return math.floor(value * 100000.0 + 0.5)


def fmt_coord(value: float) -> str:
    n = coord_e5(value)
    sign = "-" if n < 0 else ""
    n = abs(n)
    return f"{sign}{n // 100000}.{n % 100000:05d}"


def canonical(f: SignedFields) -> str:
    conf = "-" if f.confidence is None else str(f.confidence)
    return ";".join(
        [
            MAGIC,
            encode_sos_id(f.sos_id),
            f.user_id,
            fmt_coord(f.lat),
            fmt_coord(f.lon),
            str(f.accuracy_m),
            TRIGGER_TO_CODE[f.trigger],
            conf,
            str(f.risk),
            str(f.created_at),
        ]
    )


def sign(f: SignedFields, device_key: bytes) -> str:
    mac = hmac.new(device_key, canonical(f).encode("utf-8"), hashlib.sha256).digest()
    return _b64(mac[:SIG_BYTES])


def verify(f: SignedFields, sig: str, device_key: bytes) -> bool:
    return hmac.compare_digest(sign(f, device_key), sig)


def to_sms(f: SignedFields, device_key: bytes) -> str:
    return f"{canonical(f)};{sign(f, device_key)}"


def parse_sms(text: str) -> tuple[SignedFields, str]:
    """Parse an SMS body. Returns the signed fields and the signature.

    Does NOT verify the signature (the caller looks up the device key first).
    """
    parts = text.strip().split(";")
    if len(parts) != 11 or parts[0] != MAGIC:
        raise SosFormatError("not a GT1 SOS message")
    _, sid, user_id, lat, lon, acc, trig, conf, risk, ts, sig = parts
    for name, value in (("lat", lat), ("lon", lon)):
        if not _COORD_RE.match(value):
            raise SosFormatError(f"{name} must have exactly 5 decimals")
    for name, value in (("accuracy", acc), ("risk", risk), ("timestamp", ts)):
        if not _INT_RE.match(value):
            raise SosFormatError(f"{name} must be a non-negative integer")
    if trig not in CODE_TO_TRIGGER:
        raise SosFormatError("unknown trigger code")
    if conf != "-" and not _INT_RE.match(conf):
        raise SosFormatError("confidence must be an integer or '-'")
    if len(sig) != SIG_LEN or not _B64_RE.match(sig):
        raise SosFormatError("bad signature format")
    fields = SignedFields(
        sos_id=decode_sos_id(sid),
        user_id=user_id,
        lat=float(lat),
        lon=float(lon),
        accuracy_m=int(acc),
        trigger=CODE_TO_TRIGGER[trig],
        confidence=None if conf == "-" else int(conf),
        risk=int(risk),
        created_at=int(ts),
    )
    return fields, sig


def relay_cost(hop_count: int, has_connectivity: bool, hops_to_gateway: int | None, ttl: int = 8) -> int:
    """A*-guided relay cost from the paper, Eq. (10): g(n) + h(n)."""
    if has_connectivity:
        h = 0
    elif hops_to_gateway is None:
        h = ttl
    else:
        h = hops_to_gateway + 1
    return hop_count + h
