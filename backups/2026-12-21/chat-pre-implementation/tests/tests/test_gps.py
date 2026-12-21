import time
from conftest import auth, register_family


def _ping(client, token, child_id, lat, lon, **extra):
    body = {"child_id": child_id, "lat": str(lat), "lon": str(lon), "accuracy": "20"}
    body.update(extra)
    return client.post("/locations", headers=auth(token), json=body)


def test_gps_ping_latest_and_history(client):
    admin, child_token, child_id = register_family(client, "gps-basic@test.local")
    r = _ping(client, child_token, child_id, 41.9028, 12.4964, recorded_at="2026-12-18T10:00:00Z")
    assert r.status_code == 200, r.text
    assert r.json()["saved"] is True
    # duplicato: stessa posizione a pochi secondi di distanza non viene salvato
    r2 = _ping(client, child_token, child_id, 41.90280, 12.49640)
    assert r2.json()["saved"] is False
    _ping(client, child_token, child_id, 41.9100, 12.5000, recorded_at="2026-12-18T10:20:00Z")

    latest = client.get(f"/location/latest/{child_id}", headers=auth(admin))
    assert latest.status_code == 200, latest.text
    j = latest.json()
    assert j["location"]["lat"] == "41.9100000"
    assert j["child_name"] == "Figlio"
    hist = client.get(f"/location/history/{child_id}", headers=auth(admin))
    assert hist.status_code == 200, hist.text
    h = hist.json()
    assert len(h["points"]) == 2
    assert h["distance_m"] > 500
    assert len(h["segments"]) == 1


def test_gps_family_isolation(client):
    admin_a, child_a, id_a = register_family(client, "gps-a@test.local")
    admin_b, child_b, id_b = register_family(client, "gps-b@test.local")
    _ping(client, child_a, id_a, 41.9, 12.5)
    assert client.get(f"/location/latest/{id_a}", headers=auth(admin_b)).status_code == 404
    assert client.get(f"/location/history/{id_a}", headers=auth(child_b)).status_code == 404
    assert client.post("/locations", headers=auth(child_b),
                       json={"child_id": id_a, "lat": "1", "lon": "1"}).status_code == 404
    assert client.post("/admin/zones", headers=auth(admin_b),
                       json={"child_id": id_a, "name": "X", "lat": 1, "lon": 1}).status_code == 404


def test_geofence_enter_exit_no_duplicates(client):
    admin, child_token, child_id = register_family(client, "gps-zone@test.local")
    z = client.post("/admin/zones", headers=auth(admin), json={
        "child_id": child_id, "name": "Scuola", "lat": 41.9028, "lon": 12.4964,
        "radius_m": 150, "notify_enter": True, "notify_exit": True,
    })
    assert z.status_code == 201, z.text
    zone_id = z.json()["id"]
    # Conferme consecutive dentro la zona, distanti >25 m per evitare il dedupe
    # ma ancora entro il raggio di 150 m -> un solo evento di ingresso.
    _ping(client, child_token, child_id, 41.9028, 12.4964)
    _ping(client, child_token, child_id, 41.9031, 12.4964)
    _ping(client, child_token, child_id, 41.9034, 12.4964)
    events = client.get(f"/location/events/{child_id}", headers=auth(admin)).json()
    enters = [e for e in events if e["kind"] == "enter" and e["zone"] == "Scuola"]
    assert len(enters) == 1, events
    note = client.get("/notifications", headers=auth(admin)).json()
    geo = [n for n in note if n["kind"] == "geofence"]
    assert geo and "Scuola" in geo[0]["title"] and "arrivata" in geo[0]["title"]

    # Due conferme fuori, distanti >25 m per evitare il dedupe -> evento di uscita.
    _ping(client, child_token, child_id, 41.9100, 12.5000)
    _ping(client, child_token, child_id, 41.9104, 12.5000)
    events = client.get(f"/location/events/{child_id}", headers=auth(admin)).json()
    exits = [e for e in events if e["kind"] == "exit"]
    assert len(exits) == 1, events

    # Modifica ed eliminazione zona.
    patch = client.patch(f"/admin/zones/{zone_id}", headers=auth(admin), json={
        "child_id": child_id, "name": "Scuola B", "lat": 41.9028, "lon": 12.4964,
        "radius_m": 200, "enabled": True, "notify_enter": True, "notify_exit": False,
    })
    assert patch.status_code == 200, patch.text
    assert client.delete(f"/admin/zones/{zone_id}", headers=auth(admin)).status_code == 200


def test_offline_queue_sharing_and_retention(client):
    admin, child_token, child_id = register_family(client, "gps-offline@test.local")
    s = client.post("/location/sharing", headers=auth(child_token), json={
        "child_id": child_id, "enabled": False, "permission": "denied",
        "gps_enabled": False, "service_running": False, "last_error": "Permesso negato",
    })
    assert s.status_code == 200, s.text
    state = client.get("/location/state", headers=auth(child_token)).json()
    assert state["enabled"] is False and state["permission"] == "denied"
    latest = client.get(f"/location/latest/{child_id}", headers=auth(admin)).json()
    assert latest["gps_status"] == "permission_denied"
    assert latest["location"] is None

    # Rilevamento proveniente dalla coda offline: recorded_at passato, non-duplicato.
    r = client.post("/locations", headers=auth(child_token), json={
        "child_id": child_id, "lat": "41.9", "lon": "12.5", "accuracy": "30",
        "recorded_at": "2026-12-17T08:00:00Z", "source": "offline_sync",
    })
    assert r.json()["saved"] is True
    ret = client.patch("/location/retention?days=1", headers=auth(admin)).json()
    assert ret["ok"] and ret["days"] == 1
    assert client.get("/location/retention", headers=auth(child_token)).json()["days"] == 1
