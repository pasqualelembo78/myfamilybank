from datetime import datetime, timedelta

import app as backend
from conftest import auth, register_family


def _share_gps(client, child_token, child_id):
    r = client.post("/location/sharing", headers=auth(child_token), json={
        "child_id": child_id, "enabled": True, "permission": "granted",
        "gps_enabled": True, "service_running": True,
    })
    assert r.status_code == 200, r.text
    r = client.post("/locations", headers=auth(child_token), json={
        "child_id": child_id, "lat": "41.902782", "lon": "12.496366", "accuracy": "10",
    })
    assert r.status_code == 200, r.text


def test_emergency_contacts_crud_and_visibility(client):
    admin, child, child_id = register_family(client, "contacts@test.local")
    other_admin, other_child, other_child_id = register_family(client, "contacts-other@test.local")

    # Solo l'admin può creare contatti.
    assert client.post("/safety/contacts", headers=auth(child),
                       json={"name": "Nonno", "phone": "+39 333 1234567"}).status_code == 403

    bad = client.post("/safety/contacts", headers=auth(admin), json={"name": "Nonno", "phone": "abc"})
    assert bad.status_code == 400

    fam = client.post("/safety/contacts", headers=auth(admin), json={
        "name": "Nonno", "phone": "+39 333 1234567", "relation": "Nonno",
    })
    assert fam.status_code == 201, fam.text
    fam_id = fam.json()["id"]
    assert fam.json()["scope"] == "family"

    own = client.post("/safety/contacts", headers=auth(admin), json={
        "name": "Zia", "phone": "333-8889999", "child_id": child_id,
    })
    assert own.status_code == 201, own.text
    own_id = own.json()["id"]
    assert own.json()["scope"] == "child"

    # L'altro figlio non vede i contatti di questa famiglia.
    assert client.get("/safety/contacts", headers=auth(other_child)).json() == []
    # Il figlio vede i contatti familiari e i propri, non quelli di altri figli.
    child_contacts = client.get("/safety/contacts", headers=auth(child)).json()
    assert {c["id"] for c in child_contacts} == {fam_id, own_id}

    upd = client.patch(f"/safety/contacts/{own_id}", headers=auth(admin), json={
        "name": "Zia Maria", "phone": "+39 347 1112222", "relation": "Zia", "child_id": None,
    })
    assert upd.status_code == 200, upd.text
    assert upd.json()["name"] == "Zia Maria"
    assert upd.json()["scope"] == "family"

    assert client.delete(f"/safety/contacts/{fam_id}", headers=auth(admin)).status_code == 200
    assert len(client.get("/safety/contacts", headers=auth(admin)).json()) == 1
    assert client.delete(f"/safety/contacts/{own_id}", headers=auth(other_admin)).status_code == 404


def test_checkin_flow_notification_ack_and_location_consent(client, monkeypatch):
    admin, child, child_id = register_family(client, "checkin@test.local")
    captured = []
    monkeypatch.setattr("app.push_to_user", lambda db, uid, title, body, data=None: captured.append((uid, title, body, data)))

    # Senza condivisione GPS attiva nessuna coordinata viene allegata.
    r = client.post("/safety/check-in", headers=auth(child), json={
        "child_id": child_id, "message": "A scuola", "include_location": True,
    })
    assert r.status_code == 201, r.text
    assert r.json()["location"] is None
    assert r.json()["location_included"] is False
    assert captured and captured[-1][3]["kind"] == "checkin"
    assert captured[-1][3]["checkin_id"] == str(r.json()["id"])
    checkin_id = r.json()["id"]

    # L'admin legge e conferma il check-in; il figlio non può farlo.
    assert client.patch(f"/safety/check-ins/{checkin_id}/ack", headers=auth(child)).status_code == 403
    ack = client.patch(f"/safety/check-ins/{checkin_id}/ack", headers=auth(admin))
    assert ack.status_code == 200, ack.text
    assert ack.json()["status"] == "acknowledged"
    assert ack.json()["acknowledged_at"]

    _share_gps(client, child, child_id)
    r2 = client.post("/safety/check-in", headers=auth(child), json={"child_id": child_id})
    assert r2.status_code == 201, r2.text
    assert r2.json()["location"]["lat"] == "41.9027820"
    assert r2.json()["location_included"] is True

    # L'admin non può inviare check-in per conto del figlio.
    assert client.post("/safety/check-in", headers=auth(admin), json={"child_id": child_id}).status_code == 403
    # Isolamento tra famiglie.
    other_admin, other_child, _ = register_family(client, "checkin-other@test.local")
    assert client.get(f"/safety/check-ins?child_id={child_id}", headers=auth(other_admin)).status_code == 403
    assert client.get("/safety/check-ins", headers=auth(other_child)).json() == []


def test_sos_alert_lifecycle_and_notifications(client, monkeypatch):
    admin, child, child_id = register_family(client, "sos@test.local")
    captured = []
    monkeypatch.setattr("app.push_to_user", lambda db, uid, title, body, data=None: captured.append((uid, title, body, data)))

    _share_gps(client, child, child_id)
    r = client.post("/safety/sos", headers=auth(child), json={
        "child_id": child_id, "message": "Aiuto", "include_location": True,
    })
    assert r.status_code == 201, r.text
    sos_id = r.json()["id"]
    assert r.json()["status"] == "active"
    assert r.json()["location"]["lon"] == "12.4963660"
    kinds = {c[3]["kind"] for c in captured}
    assert "sos_alert" in kinds and "sos_status" in kinds
    alert = [c for c in captured if c[3]["kind"] == "sos_alert"][-1]
    assert alert[3]["sos_id"] == str(sos_id)
    assert alert[3]["sos_status"] == "active"
    assert alert[3]["child_id"] == str(child_id)

    # Anti-duplicazione: non si possono aprire due SOS attivi, né spammare.
    assert client.post("/safety/sos", headers=auth(child), json={"child_id": child_id}).status_code == 409
    with backend.SessionLocal() as db:
        row = db.get(backend.SosAlert, sos_id)
        row.created_at = datetime.utcnow() - timedelta(seconds=5)
        db.commit()
    ack = client.patch(f"/safety/sos/{sos_id}", headers=auth(admin), json={"action": "acknowledge"})
    assert ack.status_code == 200, ack.text
    assert ack.json()["status"] == "acknowledged"
    assert client.post("/safety/sos", headers=auth(child), json={"child_id": child_id}).status_code == 429

    # Chiusura con nota, notifica al figlio e storico per l'admin.
    captured.clear()
    res = client.patch(f"/safety/sos/{sos_id}", headers=auth(admin), json={
        "action": "resolve", "note": "Tutto ok, ero a casa",
    })
    assert res.status_code == 200, res.text
    assert res.json()["status"] == "resolved"
    assert res.json()["resolution_note"] == "Tutto ok, ero a casa"
    assert any(c[3].get("sos_status") == "resolved" and c[3].get("kind") == "sos_status" for c in captured)

    history = client.get("/safety/sos?child_id=" + str(child_id), headers=auth(admin)).json()
    assert len(history) == 1 and history[0]["id"] == sos_id
    assert client.get(f"/safety/sos?child_id={child_id}", headers=auth(child)).status_code == 200
    assert client.patch(f"/safety/sos/{sos_id}", headers=auth(child), json={"action": "resolve"}).status_code == 403


def test_safety_retention_cleanup(client):
    admin, child, child_id = register_family(client, "safety-retention@test.local")
    with backend.SessionLocal() as db:
        old = datetime.utcnow() - timedelta(days=120)
        fam = db.execute(backend.select(backend.Family).where(backend.Family.name == "Famiglia Test")).scalar_one()
        db.add(backend.SafetyCheckIn(family_id=fam.id, child_id=child_id, message="vecchio", created_at=old))
        db.add(backend.SosAlert(family_id=fam.id, child_id=child_id, message="vecchio SOS", created_at=old))
        db.commit()
    # La retention di default è 90 giorni: i record scaduti vengono rimossi alla lettura.
    assert client.get("/safety/check-ins", headers=auth(admin)).json() == []
    assert client.get("/safety/sos", headers=auth(admin)).json() == []
