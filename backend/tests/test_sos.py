import time

from app.core.db import get_db
from app.protocol.sos_codec import Trigger, to_sms
from tests.conftest import make_sos, register, staff_headers, tourist_with_device

GATEWAY = {"X-Gateway-Token": "dev-only-gateway-token"}


async def test_internet_sos_without_login_is_accepted(client):
    """An expired/missing login must never block an emergency: the signature is enough."""
    t, key = await tourist_with_device(client)
    body, _ = make_sos(t["user"]["id"], key)
    r = await client.post("/api/v1/sos", json=body)
    assert r.status_code == 200, r.text
    assert r.json()["duplicate"] is False and r.json()["status"] == "OPEN"
    ev = await get_db().sos_events.find_one({"sos_id": body["sos_id"]})
    assert ev["first_tier"] == "INTERNET"
    assert ev["location"]["coordinates"] == [77.69123, 12.93456]


async def test_bad_signature_rejected(client):
    t, key = await tourist_with_device(client)
    body, _ = make_sos(t["user"]["id"], key)
    body["lat"] = 12.93457  # tampered after signing
    assert (await client.post("/api/v1/sos", json=body)).status_code == 401
    wrong_key, _ = make_sos(t["user"]["id"], b"\x01" * 32)
    assert (await client.post("/api/v1/sos", json=wrong_key)).status_code == 401


async def test_revoked_device_cannot_send(client):
    t, key = await tourist_with_device(client)
    dev = (await client.get("/api/v1/devices", headers=t["headers"])).json()[0]["id"]
    await client.delete(f"/api/v1/devices/{dev}", headers=t["headers"])
    body, _ = make_sos(t["user"]["id"], key)
    assert (await client.post("/api/v1/sos", json=body)).status_code == 401


async def test_time_window(client):
    t, key = await tourist_with_device(client)
    old, _ = make_sos(t["user"]["id"], key, created_at=int(time.time()) - 25 * 3600)
    future, _ = make_sos(t["user"]["id"], key, created_at=int(time.time()) + 3600)
    delayed, _ = make_sos(t["user"]["id"], key, created_at=int(time.time()) - 6 * 3600)  # mesh store-and-forward
    assert (await client.post("/api/v1/sos", json=old)).status_code == 422
    assert (await client.post("/api/v1/sos", json=future)).status_code == 422
    assert (await client.post("/api/v1/sos", json=delayed)).status_code == 200


async def test_same_sos_over_three_tiers_is_one_event(client):
    t, key = await tourist_with_device(client)
    relay = await register(client, "Relay hiker")
    body, fields = make_sos(t["user"]["id"], key)

    r1 = await client.post("/api/v1/sos", json=body)
    r2 = await client.post(
        "/api/v1/sms/inbound", json={"from": "+919900000000", "body": to_sms(fields, key)}, headers=GATEWAY
    )
    r3 = await client.post("/api/v1/sos", json={**body, "tier": "MESH", "hop_count": 2}, headers=relay["headers"])

    assert r1.json()["duplicate"] is False
    assert r2.json()["duplicate"] is True and r3.json()["duplicate"] is True
    assert r1.json()["event_id"] == r2.json()["event_id"] == r3.json()["event_id"]
    ev = await get_db().sos_events.find_one({"sos_id": body["sos_id"]})
    assert [d["tier"] for d in ev["deliveries"]] == ["INTERNET", "SMS", "MESH"]
    assert ev["deliveries"][2]["hop_count"] == 2
    assert str(ev["deliveries"][2]["relayed_by"]) == relay["user"]["id"]
    assert await get_db().sos_events.count_documents({}) == 1


async def test_upload_by_other_user_is_forced_to_mesh(client):
    t, key = await tourist_with_device(client)
    relay = await register(client)
    body, _ = make_sos(t["user"]["id"], key)
    await client.post("/api/v1/sos", json={**body, "hop_count": 1}, headers=relay["headers"])
    ev = await get_db().sos_events.find_one({"sos_id": body["sos_id"]})
    assert ev["first_tier"] == "MESH"


async def test_own_upload_ignores_claimed_hops(client):
    t, key = await tourist_with_device(client)
    body, _ = make_sos(t["user"]["id"], key)
    await client.post("/api/v1/sos", json={**body, "hop_count": 5}, headers=t["headers"])
    ev = await get_db().sos_events.find_one({"sos_id": body["sos_id"]})
    assert ev["deliveries"][0]["hop_count"] == 0


async def test_rate_limit_10_per_minute(client):
    t, key = await tourist_with_device(client)
    codes = []
    for _ in range(11):
        body, _ = make_sos(t["user"]["id"], key)
        codes.append((await client.post("/api/v1/sos", json=body)).status_code)
    assert codes[:10] == [200] * 10 and codes[10] == 429
    # another tourist is unaffected
    t2, key2 = await tourist_with_device(client)
    body, _ = make_sos(t2["user"]["id"], key2)
    assert (await client.post("/api/v1/sos", json=body)).status_code == 200


async def test_duplicates_do_not_count_toward_rate_limit(client):
    t, key = await tourist_with_device(client)
    body, _ = make_sos(t["user"]["id"], key)
    for _ in range(15):
        assert (await client.post("/api/v1/sos", json=body)).status_code == 200


async def test_payload_validation(client):
    t, key = await tourist_with_device(client)
    body, _ = make_sos(t["user"]["id"], key)
    for bad in (
        {**body, "lat": 91},
        {**body, "trigger": "EXPLOSION"},
        {**body, "sos_id": "not-a-uuid"},
        {**body, "extra_field": 1},
        {**body, "v": 2},
        {**body, "confidence": None},  # audio trigger needs confidence
    ):
        assert (await client.post("/api/v1/sos", json=bad)).status_code == 422, bad


async def test_gps_and_manual_triggers(client):
    t, key = await tourist_with_device(client)
    gps, _ = make_sos(t["user"]["id"], key, trigger=Trigger.GPS_STOPPAGE, confidence=None)
    manual, _ = make_sos(t["user"]["id"], key, trigger=Trigger.MANUAL, confidence=None)
    assert (await client.post("/api/v1/sos", json=gps)).status_code == 200
    assert (await client.post("/api/v1/sos", json=manual)).status_code == 200


# ---------- SMS gateway ----------
async def test_sms_requires_gateway_token(client):
    r = await client.post("/api/v1/sms/inbound", json={"from": "+91", "body": "hi"})
    assert r.status_code == 401
    r = await client.post("/api/v1/sms/inbound", json={"from": "+91", "body": "hi"}, headers={"X-Gateway-Token": "x"})
    assert r.status_code == 401


async def test_sms_non_sos_ignored_and_logged(client):
    r = await client.post("/api/v1/sms/inbound", json={"from": "+91", "body": "Your OTP is 1234"}, headers=GATEWAY)
    assert r.status_code == 202 and r.json() == {"ignored": True}
    assert (await get_db().sms_inbound.find_one({}))["result"] == "ignored"


async def test_sms_sos_accepted_and_tampered_rejected(client):
    t, key = await tourist_with_device(client)
    _, fields = make_sos(t["user"]["id"], key)
    sms = to_sms(fields, key)
    tampered = sms.replace(";S;91;", ";S;99;")
    assert (
        await client.post("/api/v1/sms/inbound", json={"from": "+91", "body": tampered}, headers=GATEWAY)
    ).status_code == 401
    r = await client.post("/api/v1/sms/inbound", json={"from": "+91", "body": "  " + sms + "\n"}, headers=GATEWAY)
    assert r.status_code == 200
    ev = await get_db().sos_events.find_one({"sos_id": str(fields.sos_id)})
    assert ev["first_tier"] == "SMS"
    bad = await client.post("/api/v1/sms/inbound", json={"from": "+91", "body": "GT1;garbage"}, headers=GATEWAY)
    assert bad.status_code == 422


# ---------- lifecycle ----------
async def test_tourist_cancels_false_alarm(client):
    t, key = await tourist_with_device(client)
    body, _ = make_sos(t["user"]["id"], key)
    await client.post("/api/v1/sos", json=body)
    other = await register(client)
    assert (await client.post(f"/api/v1/sos/{body['sos_id']}/cancel", headers=other["headers"])).status_code == 404
    r = await client.post(f"/api/v1/sos/{body['sos_id']}/cancel", headers=t["headers"])
    assert r.status_code == 200 and r.json()["status"] == "CANCELLED"
    assert (await client.post(f"/api/v1/sos/{body['sos_id']}/cancel", headers=t["headers"])).status_code == 404


async def test_responder_workflow(client):
    t, key = await tourist_with_device(client)
    body, _ = make_sos(t["user"]["id"], key)
    event_id = (await client.post("/api/v1/sos", json=body)).json()["event_id"]
    staff = await staff_headers(client)

    assert (await client.get("/api/v1/sos", headers=t["headers"])).status_code == 403
    listed = (await client.get("/api/v1/sos", params={"status": "OPEN"}, headers=staff)).json()
    assert listed[0]["id"] == event_id and listed[0]["user_name"] == "Asha"

    ack = await client.patch(
        f"/api/v1/sos/{event_id}/status", json={"status": "ACKNOWLEDGED", "assign_to_me": True}, headers=staff
    )
    assert ack.status_code == 200 and ack.json()["assigned_to"] is not None
    again = await client.patch(f"/api/v1/sos/{event_id}/status", json={"status": "ACKNOWLEDGED"}, headers=staff)
    assert again.status_code == 409
    done = await client.patch(
        f"/api/v1/sos/{event_id}/status", json={"status": "RESOLVED", "note": "Found safe"}, headers=staff
    )
    assert done.json()["status"] == "RESOLVED" and done.json()["notes"][-1]["text"] == "Found safe"
    assert (
        await client.patch(f"/api/v1/sos/{event_id}/status", json={"status": "FALSE_ALARM"}, headers=staff)
    ).status_code == 409

    mine = (await client.get("/api/v1/sos/mine", headers=t["headers"])).json()
    assert mine[0]["status"] == "RESOLVED"
    other = await register(client)
    assert (await client.get(f"/api/v1/sos/{event_id}", headers=other["headers"])).status_code == 404
    assert (await client.get(f"/api/v1/sos/{event_id}", headers=t["headers"])).status_code == 200


async def test_mesh_route_stored_coarse_and_returned(client):
    t, key = await tourist_with_device(client)
    relay = await register(client, "Relay hiker")
    body, _ = make_sos(t["user"]["id"], key)
    route = [
        {"node": "a91f02c4", "lat": 30.7352119, "lon": 79.0668891, "at_ms": 1_765_000_004_000},
        {"node": "7c3e55d0", "lat": None, "lon": None, "at_ms": 1_765_000_011_000},
    ]
    r = await client.post(
        "/api/v1/sos", json={**body, "tier": "MESH", "hop_count": 2, "route": route}, headers=relay["headers"]
    )
    assert r.status_code == 200, r.text
    ev = await get_db().sos_events.find_one({"sos_id": body["sos_id"]})
    stored = ev["deliveries"][0]["route"]
    assert stored[0] == {"node": "a91f02c4", "lat": 30.735, "lon": 79.067, "at_ms": 1_765_000_004_000}
    assert stored[1]["lat"] is None
    staff = await staff_headers(client)
    out = (await client.get(f"/api/v1/sos/{r.json()['event_id']}", headers=staff)).json()
    assert [h["node"] for h in out["deliveries"][0]["route"]] == ["a91f02c4", "7c3e55d0"]


async def test_route_ignored_for_own_upload_and_validated(client):
    t, key = await tourist_with_device(client)
    body, _ = make_sos(t["user"]["id"], key)
    hop = {"node": "a91f02c4", "lat": 1.0, "lon": 1.0, "at_ms": 1}
    await client.post("/api/v1/sos", json={**body, "route": [hop]}, headers=t["headers"])
    ev = await get_db().sos_events.find_one({"sos_id": body["sos_id"]})
    assert "route" not in ev["deliveries"][0]
    # a malformed route never blocks the emergency: the SOS is accepted, the route dropped
    relay = await register(client)
    for bad_route in ([{**hop, "node": "NOT-HEX"}], [hop] * 17, "x"):
        bad, _ = make_sos(t["user"]["id"], key)
        r = await client.post("/api/v1/sos", json={**bad, "route": bad_route}, headers=relay["headers"])
        assert r.status_code == 200, r.text
        ev = await get_db().sos_events.find_one({"sos_id": bad["sos_id"]})
        assert ev["first_tier"] == "MESH" and "route" not in ev["deliveries"][0]
