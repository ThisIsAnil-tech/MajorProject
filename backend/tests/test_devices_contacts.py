from app.core.db import get_db
from tests.conftest import register


async def test_device_key_shown_once_and_encrypted_at_rest(client):
    t = await register(client)
    r = await client.post("/api/v1/devices", json={"label": "Pixel"}, headers=t["headers"])
    assert r.status_code == 201
    key_b64 = r.json()["device_key"]
    listed = (await client.get("/api/v1/devices", headers=t["headers"])).json()
    assert "device_key" not in listed[0]
    stored = await get_db().devices.find_one({})
    assert key_b64.encode() not in stored["key_enc"]
    assert "key" not in stored


async def test_device_limit_and_revoke(client):
    t = await register(client)
    ids = []
    for _ in range(3):
        ids.append((await client.post("/api/v1/devices", json={}, headers=t["headers"])).json()["id"])
    assert (await client.post("/api/v1/devices", json={}, headers=t["headers"])).status_code == 409
    assert (await client.delete(f"/api/v1/devices/{ids[0]}", headers=t["headers"])).status_code == 204
    assert (await client.post("/api/v1/devices", json={}, headers=t["headers"])).status_code == 201


async def test_cannot_revoke_other_users_device(client):
    a, b = await register(client), await register(client)
    dev = (await client.post("/api/v1/devices", json={}, headers=a["headers"])).json()["id"]
    assert (await client.delete(f"/api/v1/devices/{dev}", headers=b["headers"])).status_code == 404


async def test_contacts_crud_and_isolation(client):
    a, b = await register(client), await register(client)
    c = {"name": "Mom", "phone": "+919845012345", "relation": "mother"}
    created = (await client.post("/api/v1/contacts", json=c, headers=a["headers"])).json()
    assert created["name"] == "Mom"
    assert (await client.get("/api/v1/contacts", headers=b["headers"])).json() == []
    upd = await client.put(f"/api/v1/contacts/{created['id']}", json={**c, "name": "Amma"}, headers=a["headers"])
    assert upd.json()["name"] == "Amma"
    assert (await client.delete(f"/api/v1/contacts/{created['id']}", headers=b["headers"])).status_code == 404
    assert (await client.delete(f"/api/v1/contacts/{created['id']}", headers=a["headers"])).status_code == 204


async def test_contact_limit(client):
    a = await register(client)
    for i in range(5):
        c = {"name": f"C{i}", "phone": f"+91984501234{i}"}
        assert (await client.post("/api/v1/contacts", json=c, headers=a["headers"])).status_code == 201
    over = {"name": "C6", "phone": "+919845012399"}
    assert (await client.post("/api/v1/contacts", json=over, headers=a["headers"])).status_code == 409
