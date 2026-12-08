import base64
import uuid
from datetime import UTC, datetime

import pytest
from starlette.testclient import TestClient
from starlette.websockets import WebSocketDisconnect

from app.core import db as db_module
from app.core.db import get_db
from app.core.security import create_token, hash_password
from app.main import app
from app.protocol.sos_codec import Trigger, to_sms
from tests.conftest import make_sos, staff_headers, tourist_with_device

GATEWAY = {"X-Gateway-Token": "dev-only-gateway-token"}


async def _with_contacts(client, n=2):
    t, key = await tourist_with_device(client)
    for i in range(n):
        r = await client.post(
            "/api/v1/contacts",
            json={"name": f"Contact {i}", "phone": f"+91900000000{i}", "relation": "friend"},
            headers=t["headers"],
        )
        assert r.status_code == 201, r.text
    return t, key


async def test_new_sos_queues_one_sms_per_contact(client):
    t, key = await _with_contacts(client)
    body, _ = make_sos(t["user"]["id"], key)
    assert (await client.post("/api/v1/sos", json=body)).status_code == 200
    # a second delivery of the same SOS (e.g. via SMS) must not text contacts again
    assert (await client.post("/api/v1/sos", json={**body, "tier": "MESH"})).status_code == 200
    msgs = [m async for m in get_db().sms_outbound.find({})]
    assert len(msgs) == 2
    assert {m["to"] for m in msgs} == {"+919000000000", "+919000000001"}
    text = msgs[0]["body"]
    assert "SOS from Asha" in text and "scream" in text
    assert "https://maps.google.com/?q=12.93456,77.69123" in text and "112" in text
    assert "IST" in text


async def test_gateway_claims_and_reports(client):
    t, key = await _with_contacts(client)
    body, _ = make_sos(t["user"]["id"], key)
    await client.post("/api/v1/sos", json=body)

    assert (await client.get("/api/v1/sms/outbound")).status_code == 401
    batch = (await client.get("/api/v1/sms/outbound", headers=GATEWAY)).json()
    assert len(batch) == 2 and all(m["attempts"] == 1 for m in batch)
    # claimed messages are not handed out twice
    assert (await client.get("/api/v1/sms/outbound", headers=GATEWAY)).json() == []

    ok = await client.post(f"/api/v1/sms/outbound/{batch[0]['id']}/result", json={"ok": True}, headers=GATEWAY)
    assert ok.json()["status"] == "sent"
    fail = await client.post(
        f"/api/v1/sms/outbound/{batch[1]['id']}/result", json={"ok": False, "error": "no service"}, headers=GATEWAY
    )
    assert fail.json()["status"] == "pending"  # retried
    retry = (await client.get("/api/v1/sms/outbound", headers=GATEWAY)).json()
    assert [m["id"] for m in retry] == [batch[1]["id"]] and retry[0]["attempts"] == 2

    staff = await staff_headers(client)
    log = (await client.get(f"/api/v1/sos/{(await _event_id(body))}/sms", headers=staff)).json()
    assert sorted(m["status"] for m in log) == ["claimed", "sent"]


async def test_failed_three_times_gives_up(client):
    t, key = await _with_contacts(client, n=1)
    body, _ = make_sos(t["user"]["id"], key)
    await client.post("/api/v1/sos", json=body)
    for attempt in range(3):  # noqa: B007 - checked after the loop
        [m] = (await client.get("/api/v1/sms/outbound", headers=GATEWAY)).json()
        r = await client.post(f"/api/v1/sms/outbound/{m['id']}/result", json={"ok": False}, headers=GATEWAY)
    assert r.json()["status"] == "failed" and attempt == 2
    assert (await client.get("/api/v1/sms/outbound", headers=GATEWAY)).json() == []


async def test_cancel_and_resolve_send_followups(client):
    t, key = await _with_contacts(client, n=1)
    body, _ = make_sos(t["user"]["id"], key)
    await client.post("/api/v1/sos", json=body)
    await client.post(f"/api/v1/sos/{body['sos_id']}/cancel", headers=t["headers"])
    texts = [m["body"] async for m in get_db().sms_outbound.find({}).sort("created_at", 1)]
    assert len(texts) == 2 and "cancelled" in texts[1]

    body2, _ = make_sos(t["user"]["id"], key)
    await client.post("/api/v1/sos", json=body2)
    staff = await staff_headers(client)
    eid = await _event_id(body2)
    await client.patch(f"/api/v1/sos/{eid}/status", json={"status": "ACKNOWLEDGED"}, headers=staff)
    await client.patch(f"/api/v1/sos/{eid}/status", json={"status": "RESOLVED"}, headers=staff)
    texts = [m["body"] async for m in get_db().sms_outbound.find({"event_id": (await _oid(body2))})]
    assert len(texts) == 2 and "closed" in texts[1]  # ACK does not text contacts, RESOLVED does


async def test_unknown_location_text(client):
    t, key = await _with_contacts(client, n=1)
    body, _ = make_sos(t["user"]["id"], key, accuracy_m=1_000_000, trigger=Trigger.MANUAL, confidence=None)
    await client.post("/api/v1/sos", json=body)
    m = await get_db().sms_outbound.find_one({})
    assert "Location unknown" in m["body"] and "maps.google" not in m["body"]


async def test_sms_tier_also_notifies(client):
    t, key = await _with_contacts(client, n=1)
    _, fields = make_sos(t["user"]["id"], key)
    r = await client.post("/api/v1/sms/inbound", json={"from": "+919999", "body": to_sms(fields, key)}, headers=GATEWAY)
    assert r.status_code == 200
    assert await get_db().sms_outbound.count_documents({}) == 1


async def test_stats(client):
    t, key = await tourist_with_device(client)
    for _ in range(3):
        body, _ = make_sos(t["user"]["id"], key)
        await client.post("/api/v1/sos", json=body)
    staff = await staff_headers(client)
    eid = await _event_id(body)
    await client.patch(f"/api/v1/sos/{eid}/status", json={"status": "ACKNOWLEDGED"}, headers=staff)
    assert (await client.get("/api/v1/stats", headers=t["headers"])).status_code == 403
    s = (await client.get("/api/v1/stats?days=7", headers=staff)).json()
    assert s["total"] == 3 and s["open"] == 3
    assert s["by_status"] == {"OPEN": 2, "ACKNOWLEDGED": 1}
    assert s["by_trigger"] == {"SCREAM": 3} and s["by_tier"] == {"INTERNET": 3}
    assert len(s["daily"]) == 7 and s["daily"][-1]["count"] == 3
    assert s["median_ack_s"] is not None and s["median_ack_s"] >= 0
    assert s["by_hops"] == {"0": 3}
    assert set(s["median_delivery_s"]) == {"INTERNET"} and s["median_delivery_s"]["INTERNET"] >= 0


async def test_staff_admin(client):
    admin = await staff_headers(client, role="admin")
    responder = await staff_headers(client)
    assert (await client.get("/api/v1/auth/staff", headers=responder)).status_code == 403
    staff = (await client.get("/api/v1/auth/staff", headers=admin)).json()
    assert {s["role"] for s in staff} == {"admin", "responder"}
    target = next(s for s in staff if s["role"] == "responder")
    me = next(s for s in staff if s["role"] == "admin")
    r = await client.patch(f"/api/v1/auth/staff/{target['id']}", json={"disabled": True}, headers=admin)
    assert r.json()["disabled"] is True
    # disabled staff tokens stop working immediately
    assert (await client.get("/api/v1/auth/me", headers=responder)).status_code == 401
    self_edit = await client.patch(f"/api/v1/auth/staff/{me['id']}", json={"disabled": True}, headers=admin)
    assert self_edit.status_code == 409


async def _event_id(body):
    return str(await _oid(body))


async def _oid(body):
    return (await get_db().sos_events.find_one({"sos_id": body["sos_id"]}))["_id"]


def _phone() -> str:
    return f"+9177{uuid.uuid4().int % 10**8:08d}"


async def _insert_staff() -> str:
    res = await get_db().users.insert_one(
        {
            "name": "Desk",
            "phone": _phone(),
            "password_hash": hash_password("staff-pass-123"),
            "role": "responder",
            "created_at": datetime.now(UTC),
            "disabled": False,
        }
    )
    return str(res.inserted_id)


@pytest.fixture
def own_loop_mongo():
    """TestClient runs the app on its own event loop, and an AsyncMongoClient is bound
    to the loop that created it: park the session's client and let the app make one."""
    saved, db_module._client = db_module._client, None
    yield
    db_module._client = saved


def test_websocket_live_feed(own_loop_mongo):
    """Real WebSocket round trip through Starlette's test client."""
    with TestClient(app) as tc:
        reg = {"name": "Ravi", "phone": _phone(), "password": "s3cret-pass"}
        t = tc.post("/api/v1/auth/register", json=reg).json()
        th = {"Authorization": f"Bearer {t['access_token']}"}
        key = base64.b64decode(tc.post("/api/v1/devices", json={}, headers=th).json()["device_key"])

        tourist_url = f"/api/v1/ws?token={t['access_token']}"
        with pytest.raises(WebSocketDisconnect) as refused, tc.websocket_connect(tourist_url):
            pass
        assert refused.value.code == 1008  # tourists may not watch the live feed
        with pytest.raises(WebSocketDisconnect), tc.websocket_connect("/api/v1/ws?token=garbage"):
            pass

        token = create_token(tc.portal.call(_insert_staff), "responder")
        with tc.websocket_connect(f"/api/v1/ws?token={token}") as ws:
            assert ws.receive_json()["type"] == "hello"
            ws.send_text("ping")
            assert ws.receive_json()["type"] == "pong"

            body, _ = make_sos(t["user"]["id"], key)
            assert tc.post("/api/v1/sos", json=body).status_code == 200
            msg = ws.receive_json()
            assert msg["type"] == "sos.new" and msg["event"]["sos_id"] == body["sos_id"]
            assert msg["event"]["user_name"] == "Ravi"

            assert tc.post(f"/api/v1/sos/{body['sos_id']}/cancel", headers=th).status_code == 200
            msg = ws.receive_json()
            assert msg["type"] == "sos.updated" and msg["event"]["status"] == "CANCELLED"
