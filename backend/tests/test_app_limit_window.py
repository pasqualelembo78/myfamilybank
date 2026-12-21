"""Limiti per app con finestra oraria e inclusione di app senza dati di uso."""
import datetime as dt

from conftest import auth, register_family


def test_state_includes_installed_apps_without_usage(client):
    admin, child_token, child_id = register_family(client, "wb-zero-usage@test.local")
    r = client.post("/wb/installed", headers=auth(child_token),
                    json={"child_id": child_id, "packages": ["com.ghost"]})
    assert r.status_code == 200, r.text
    state = client.get("/wb/state", headers=auth(child_token)).json()
    apps = {a["package_name"]: a for a in state["apps"]}
    assert "com.ghost" in apps
    assert apps["com.ghost"]["minutes"] == 0
    assert apps["com.ghost"]["limit_minutes"] == 0
    assert apps["com.ghost"]["blocked"] is False


def test_app_limit_window_invalid_payloads_rejected(client):
    admin, _, child_id = register_family(client, "wb-limitwin-invalid@test.local")
    r = client.post("/admin/wb/app-limits", headers=auth(admin), json={
        "child_id": child_id, "package_name": "com.x", "limit_minutes": 5,
        "start_minute": 600, "end_minute": 300})
    assert r.status_code == 400, r.text
    r = client.post("/admin/wb/app-limits", headers=auth(admin), json={
        "child_id": child_id, "package_name": "com.x", "limit_minutes": 5,
        "start_minute": 600})
    assert r.status_code == 400, r.text


def test_app_limit_with_full_day_window_blocks_like_no_window(client):
    admin, child_token, child_id = register_family(client, "wb-limitwin-full@test.local")
    r = client.post("/admin/wb/app-limits", headers=auth(admin), json={
        "child_id": child_id, "package_name": "com.x", "limit_minutes": 10,
        "start_minute": 0, "end_minute": 1440})
    assert r.status_code == 200, r.text
    client.post("/usage", headers=auth(child_token), json={
        "child_id": child_id, "day": __import__("datetime").datetime.utcnow().strftime("%Y-%m-%d"),
        "package_name": "com.x", "minutes": 15})
    state = client.get("/wb/state", headers=auth(child_token)).json()
    apps = {a["package_name"]: a for a in state["apps"]}
    assert apps["com.x"]["blocked"] is True
    assert "com.x" in state["blocked_now"]
    limits = client.get("/admin/wb/app-limits?child_id=" + str(child_id), headers=auth(admin)).json()
    assert limits[0]["start_minute"] == 0 and limits[0]["end_minute"] == 1440


def test_app_limit_outside_window_not_enforced(client):
    admin, child_token, child_id = register_family(client, "wb-limitwin-out@test.local")
    # Finestra che non copre l'ora corrente (es. 00:00-00:01).
    r = client.post("/admin/wb/app-limits", headers=auth(admin), json={
        "child_id": child_id, "package_name": "com.x", "limit_minutes": 5,
        "start_minute": 0, "end_minute": 1})
    assert r.status_code == 200, r.text
    client.post("/usage", headers=auth(child_token), json={
        "child_id": child_id, "day": dt.datetime.utcnow().strftime("%Y-%m-%d"),
        "package_name": "com.x", "minutes": 15})
    state = client.get("/wb/state", headers=auth(child_token)).json()
    apps = {a["package_name"]: a for a in state["apps"]}
    assert apps["com.x"]["blocked"] is False
    assert "com.x" not in state["blocked_now"]
