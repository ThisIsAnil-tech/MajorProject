from tests.conftest import new_phone, register, staff_headers


async def test_register_login_me(client):
    phone = new_phone()
    r = await client.post("/api/v1/auth/register", json={"name": "Asha", "phone": phone, "password": "s3cret-pass"})
    assert r.status_code == 201
    assert r.json()["user"]["role"] == "tourist"

    r = await client.post("/api/v1/auth/login", json={"phone": phone, "password": "s3cret-pass"})
    assert r.status_code == 200
    token = r.json()["access_token"]
    me = await client.get("/api/v1/auth/me", headers={"Authorization": f"Bearer {token}"})
    assert me.json()["phone"] == phone


async def test_duplicate_phone_rejected(client):
    phone = new_phone()
    body = {"name": "A", "phone": phone, "password": "s3cret-pass"}
    assert (await client.post("/api/v1/auth/register", json=body)).status_code == 201
    assert (await client.post("/api/v1/auth/register", json=body)).status_code == 409


async def test_wrong_password_and_unknown_phone_same_error(client):
    t = await register(client)
    a = await client.post("/api/v1/auth/login", json={"phone": t["user"]["phone"], "password": "wrong-pass"})
    b = await client.post("/api/v1/auth/login", json={"phone": new_phone(), "password": "wrong-pass"})
    assert a.status_code == b.status_code == 401
    assert a.json() == b.json()


async def test_validation(client):
    bad_phone = await client.post(
        "/api/v1/auth/register", json={"name": "A", "phone": "98450", "password": "s3cret-pass"}
    )
    short_pw = await client.post("/api/v1/auth/register", json={"name": "A", "phone": new_phone(), "password": "short"})
    assert bad_phone.status_code == short_pw.status_code == 422


async def test_bad_token(client):
    r = await client.get("/api/v1/auth/me", headers={"Authorization": "Bearer nonsense"})
    assert r.status_code == 401
    assert (await client.get("/api/v1/auth/me")).status_code == 401


async def test_only_admin_creates_staff(client):
    body = {"name": "R", "phone": new_phone(), "password": "s3cret-pass", "role": "responder"}
    tourist = await register(client)
    assert (await client.post("/api/v1/auth/staff", json=body, headers=tourist["headers"])).status_code == 403
    admin = await staff_headers(client, "admin")
    r = await client.post("/api/v1/auth/staff", json=body, headers=admin)
    assert r.status_code == 201 and r.json()["role"] == "responder"


async def test_public_config(client):
    r = await client.get("/api/v1/config")
    assert r.status_code == 200
    assert r.json()["protocol_version"] == 1
    assert "sms_gateway_number" in r.json()
