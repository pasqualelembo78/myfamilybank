from conftest import auth, register_family

from datetime import datetime, timedelta


def today():
    return datetime.utcnow().strftime("%Y-%m-%d")


def test_app_limit_creates_breach_and_notification(client):
    admin, child_token, child_id = register_family(client, "wb-limit-app@test.local")
    r = client.post("/admin/wb/app-limits", headers=auth(admin), json={
        "child_id": child_id, "package_name": "com.example.game", "limit_minutes": 10})
    assert r.status_code == 200, r.text

    r = client.post("/usage", headers=auth(child_token), json={
        "child_id": child_id, "day": today(), "package_name": "com.example.game", "minutes": 15})
    assert r.status_code == 200, r.text

    r = client.get("/admin/wb/app-limits", headers=auth(admin), json=None) if False else client.get("/admin/wb/app-limits", headers=auth(admin))
    limits = r.json()
    assert any(l["package_name"] == "com.example.game" and l["limit_minutes"] == 10 for l in limits)

    r = client.get(f"/admin/wb/dashboard/{child_id}", headers=auth(admin))
    assert r.status_code == 200, r.text
    data = r.json()
    assert data["today_total_minutes"] == 15
    kinds = [(b["kind"], b["package_name"]) for b in data["breaches"]]
    assert ("app", "com.example.game") in kinds
    assert data["top_apps"][0]["package_name"] == "com.example.game"

    state = client.get("/wb/state", headers=auth(child_token)).json()
    assert "com.example.game" in state["blocked_now"]
    assert isinstance(state["warnings"], list)

    notifs = client.get("/notifications", headers=auth(admin)).json()
    assert any("com.example.game" in n["title"] for n in notifs)


def test_total_limit_and_day_comparison(client):
    admin, child_token, child_id = register_family(client, "wb-limit-total@test.local")
    client.post("/admin/rules", headers=auth(admin), json={
        "child_id": child_id, "daily_limit_minutes": 30, "bedtime_start": "21:00", "bedtime_end": "07:00"})
    client.post("/usage", headers=auth(child_token), json={
        "child_id": child_id, "day": today(), "package_name": "com.a", "minutes": 20})
    r = client.post("/usage", headers=auth(child_token), json={
        "child_id": child_id, "day": today(), "package_name": "com.b", "minutes": 20})
    assert r.status_code == 200, r.text
    data = client.get(f"/admin/wb/dashboard/{child_id}", headers=auth(admin)).json()
    assert data["today_total_minutes"] == 40
    assert ("total", None) in [(b["kind"], b["package_name"]) for b in data["breaches"]]
    assert data["daily"][-1]["total_minutes"] == 40
    rules = client.get("/rules", headers=auth(child_token)).json()
    assert rules[0]["daily_limit_minutes"] == 30


def test_time_blocks_modes_and_exceptions(client):
    admin, child_token, child_id = register_family(client, "wb-timeblock@test.local")
    r = client.post("/admin/wb/time-blocks", headers=auth(admin), json={
        "child_id": child_id, "start_minute": 540, "end_minute": 1020, "mode": "study", "label": "Studio"})
    assert r.status_code == 200, r.text
    r = client.post("/admin/wb/time-blocks", headers=auth(admin), json={
        "child_id": child_id, "start_minute": 1260, "end_minute": 1440, "mode": "night", "label": "Notte"})
    assert r.status_code == 200, r.text
    r = client.post("/admin/wb/time-blocks", headers=auth(admin), json={
        "child_id": child_id, "start_minute": 1020, "end_minute": 1260, "mode": "free", "label": "Tempo libero"})
    assert r.status_code == 200, r.text
    r = client.post("/admin/wb/time-blocks", headers=auth(admin), json={
        "child_id": child_id, "start_minute": 700, "end_minute": 700, "mode": "study", "label": "Studio stretch"})
    assert r.status_code == 400

    r = client.post("/admin/wb/time-blocks/1/exceptions", headers=auth(admin), json={
        "child_id": child_id, "package_name": "com.phone"})
    assert r.status_code == 200, r.text
    r = client.get("/admin/wb/time-blocks", headers=auth(admin))
    blocks = r.json()
    assert len(blocks) == 3
    assert blocks[0]["mode"] == "study" and "com.phone" in blocks[0]["exceptions"]
    state = client.get("/wb/state", headers=auth(child_token)).json()
    assert len(state["scheduled_blocks"]) >= 2
    r = client.delete("/admin/wb/time-blocks/1/exceptions/1", headers=auth(admin))
    assert r.status_code == 200, r.text


def test_remote_app_block_and_device_block_exceptions(client):
    admin, child_token, child_id = register_family(client, "wb-remote@test.local")
    r = client.post("/admin/wb/remote-blocks", headers=auth(admin), json={
        "child_id": child_id, "action": "block", "package_name": "com.example.social"})
    assert r.status_code == 200, r.text
    r = client.post("/admin/wb/device-blocks", headers=auth(admin), json={
        "child_id": child_id, "start": "2030-01-01T00:00:00Z", "end": "2030-01-01T23:59:59Z", "note": "notte"})
    assert r.status_code == 200, r.text
    r = client.post("/admin/wb/device-blocks/1/exceptions", headers=auth(admin), json={
        "child_id": child_id, "package_name": "com.phone", "kind": "essential"})
    assert r.status_code == 200, r.text
    r = client.get("/admin/wb/remote-blocks", headers=auth(admin))
    rb = r.json()
    assert rb[0]["package_name"] == "com.example.social" and rb[0]["action"] == "block"
    r = client.patch("/admin/wb/remote-blocks/1", headers=auth(admin), json={
        "child_id": child_id, "action": "unblock", "package_name": "com.example.social"})
    assert r.status_code == 200, r.text
    r = client.get("/admin/wb/remote-blocks", headers=auth(admin))
    assert r.json()[0]["action"] == "unblock"
    state = client.get("/wb/state", headers=auth(child_token)).json()
    assert state["remote_blocks"][0]["action"] == "unblock"


def test_installed_apps(client):
    admin, child_token, child_id = register_family(client, "wb-installed@test.local")
    r = client.post("/wb/installed", headers=auth(child_token), json={
        "child_id": child_id, "packages": ["com.a", "com.b", "com.a"]})
    assert r.status_code == 200, r.text
    assert r.json()["added"] == 2
    state = client.get("/wb/state", headers=auth(child_token)).json()
    assert state["blocked_now"] is not None

    listed = client.get(f"/admin/wb/installed?child_id={child_id}", headers=auth(admin)).json()
    assert sorted(a["package_name"] for a in listed) == ["com.a", "com.b"]
