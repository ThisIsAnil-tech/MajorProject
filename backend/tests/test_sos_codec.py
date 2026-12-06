import json
import uuid
from pathlib import Path

import pytest

from app.protocol.sos_codec import (
    SignedFields,
    SosFormatError,
    Trigger,
    canonical,
    fmt_coord,
    parse_sms,
    relay_cost,
    sign,
    to_sms,
    verify,
)

VECTORS = json.loads((Path(__file__).resolve().parents[2] / "shared" / "test_vectors.json").read_text())
KEY = bytes.fromhex(VECTORS["device_key_hex"])


def _fields(case: dict) -> SignedFields:
    return SignedFields(
        sos_id=uuid.UUID(case["sos_id"]),
        user_id=case["user_id"],
        lat=case["lat"],
        lon=case["lon"],
        accuracy_m=case["accuracy_m"],
        trigger=Trigger(case["trigger"]),
        confidence=case["confidence"],
        risk=case["risk"],
        created_at=case["created_at"],
    )


@pytest.mark.parametrize("vec", VECTORS["vectors"], ids=lambda v: v["input"]["name"])
def test_vectors_match(vec):
    f = _fields(vec["input"])
    assert canonical(f) == vec["canonical"]
    assert sign(f, KEY) == vec["sig"]
    assert to_sms(f, KEY) == vec["sms"]
    assert len(vec["sms"]) <= 160


@pytest.mark.parametrize("vec", VECTORS["vectors"], ids=lambda v: v["input"]["name"])
def test_sms_roundtrip_and_verify(vec):
    fields, sig = parse_sms(vec["sms"])
    assert canonical(fields) == vec["canonical"]
    assert verify(fields, sig, KEY)
    assert not verify(fields, sig, b"\x00" * 32)


def test_tampered_sms_fails_verification():
    sms = VECTORS["vectors"][0]["sms"]
    tampered = sms.replace(";12.93456;", ";12.93457;")
    fields, sig = parse_sms(tampered)
    assert not verify(fields, sig, KEY)


@pytest.mark.parametrize(
    "value,expected",
    [(12.934561, "12.93456"), (-0.000004, "0.00000"), (-0.00001, "-0.00001"), (-1.5, "-1.50000"), (180.0, "180.00000")],
)
def test_fmt_coord(value, expected):
    assert fmt_coord(value) == expected


@pytest.mark.parametrize(
    "bad",
    [
        "hello",
        "GT2;bxwqnlt9TD6aECs8TV5vcA;65f1a2b3c4d5e6f708192a3b;12.93456;77.69123;8;S;91;62;1765000000;UDSpt7McED9pYgVu",
        "GT1;bxwqnlt9TD6aECs8TV5vcA;65f1a2b3c4d5e6f708192a3b;12.9345;77.69123;8;S;91;62;1765000000;UDSpt7McED9pYgVu",
        "GT1;bxwqnlt9TD6aECs8TV5vcA;65f1a2b3c4d5e6f708192a3b;12.93456;77.69123;8;X;91;62;1765000000;UDSpt7McED9pYgVu",
        "GT1;bxwqnlt9TD6aECs8TV5vcA;65f1a2b3c4d5e6f708192a3b;12.93456;77.69123;8;S;-;62;1765000000;UDSpt7McED9pYgVu",
        "GT1;bxwqnlt9TD6aECs8TV5vcA;65f1a2b3c4d5e6f708192a3b;12.93456;77.69123;8;P;50;62;1765000000;UDSpt7McED9pYgVu",
        "GT1;bxwqnlt9TD6aECs8TV5vcA;65f1a2b3c4d5e6f708192a3b;12.93456;77.69123;8;S;91;101;1765000000;UDSpt7McED9pYgVu",
        "GT1;bxwqnlt9TD6aECs8TV5vcA;65f1a2b3c4d5e6f708192a3b;95.00000;77.69123;8;S;91;62;1765000000;UDSpt7McED9pYgVu",
        "GT1;bxwqnlt9TD6aECs8TV5vcA;65F1A2B3C4D5E6F708192A3B;12.93456;77.69123;8;S;91;62;1765000000;UDSpt7McED9pYgVu",
        "GT1;short;65f1a2b3c4d5e6f708192a3b;12.93456;77.69123;8;S;91;62;1765000000;UDSpt7McED9pYgVu",
        "GT1;bxwqnlt9TD6aECs8TV5vcA;65f1a2b3c4d5e6f708192a3b;12.93456;77.69123;8;S;91;62;1765000000;short",
    ],
)
def test_parse_rejects_malformed(bad):
    with pytest.raises(SosFormatError):
        parse_sms(bad)


def test_relay_cost_matches_paper_eq10():
    assert relay_cost(hop_count=2, has_connectivity=True, hops_to_gateway=None) == 2
    assert relay_cost(hop_count=2, has_connectivity=False, hops_to_gateway=1) == 4
    assert relay_cost(hop_count=0, has_connectivity=False, hops_to_gateway=None) == 8
