from conftest import auth, register_family


def client_patch(client, token, child_id, enabled, permissions=True, audio=True, video=True, ambient=False):
    return client.patch("/calls/consent", headers=auth(token), json={
        "child_id": child_id, "enabled": enabled, "audio": audio, "video": video, "ambient": ambient,
        "permissions_granted": permissions,
    })


def test_one_time_consent_auto_accept_and_revoke(client):
    admin, child_token, child_id = register_family(client, "consent-auto@test.local")

    # Solo il dispositivo User può dare/revocare il consenso.
    assert client.patch("/calls/consent", headers=auth(admin), json={
        "child_id": child_id, "enabled": True, "permissions_granted": True,
    }).status_code == 403

    r = client_patch(client, child_token, child_id, True, True)
    assert r.status_code == 200, r.text
    assert r.json()["enabled"] is True and r.json()["permissions_granted"] is True
    assert r.json()["granted_at"]

    cfg = client.get("/calls/config", headers=auth(child_token)).json()
    assert cfg["consent_required"] is True
    assert cfg["consent_mode"] == "one_time"
    assert cfg["one_time_consent_active"] is True

    call = client.post("/calls/request", headers=auth(admin), json={
        "child_id": child_id, "type": "audio", "reason": "Verifica",
    })
    assert call.status_code == 201, call.text
    j = call.json()
    assert j["status"] == "accepted"
    assert j["accepted_at"] and j["consent_at"]

    # La sessione è immediatamente utilizzabile (nessuna conferma per chiamata).
    assert client.post(f"/calls/{j['id']}/signal", headers=auth(admin),
                       json={"kind": "offer", "payload": "{}"}).status_code == 201
    assert client.post(f"/calls/{j['id']}/respond", headers=auth(admin),
                       json={"action": "end"}).status_code == 200

    note = client.get("/notifications", headers=auth(child_token)).json()
    started = [n for n in note if "avviata" in n["title"].lower() or "avviata" in n["body"].lower()]
    assert started and started[0]["kind"] == "call_status"

    # Revoca: le nuove richieste tornano a richiedere la conferma.
    assert client_patch(client, child_token, child_id, False, False).status_code == 200
    pending = client.post("/calls/request", headers=auth(admin), json={
        "child_id": child_id, "type": "video",
    }).json()
    assert pending["status"] == "pending"
    assert client.post(f"/calls/{pending['id']}/respond", headers=auth(admin),
                       json={"action": "cancel"}).status_code == 200
    assert client.get("/calls/consent", headers=auth(admin)).json()["enabled"] is False


def test_one_time_consent_requires_android_permissions(client):
    admin, child_token, child_id = register_family(client, "consent-perms@test.local")
    # Consenso attivo ma permessi Android non confermati dal dispositivo:
    # il backend non deve auto-accettare.
    assert client_patch(client, child_token, child_id, True, False).status_code == 200
    call = client.post("/calls/request", headers=auth(admin), json={
        "child_id": child_id, "type": "audio",
    }).json()
    assert call["status"] == "pending"

    _, other_child_token, other_child_id = register_family(client, "consent-other@test.local")
    assert client_patch(client, other_child_token, child_id, True, True).status_code == 404


def test_one_time_consent_is_type_specific(client):
    admin, child_token, child_id = register_family(client, "consent-type@test.local")

    # Solo audio: una richiesta video resta soggetta a conferma.
    assert client_patch(client, child_token, child_id, True, True, audio=True, video=False).status_code == 200
    video = client.post("/calls/request", headers=auth(admin), json={
        "child_id": child_id, "type": "video",
    }).json()
    assert video["status"] == "pending"
    assert client.post(f"/calls/{video['id']}/respond", headers=auth(admin),
                       json={"action": "cancel"}).status_code == 200

    audio = client.post("/calls/request", headers=auth(admin), json={
        "child_id": child_id, "type": "audio",
    }).json()
    assert audio["status"] == "accepted"
    assert client.post(f"/calls/{audio['id']}/respond", headers=auth(admin),
                       json={"action": "end"}).status_code == 200

    # Aggiornamento una sola volta: ora solo video.
    assert client_patch(client, child_token, child_id, True, True, audio=False, video=True).status_code == 200
    assert client.get("/calls/config", headers=auth(child_token)).json()["one_time_consent_active"] is True
    video2 = client.post("/calls/request", headers=auth(admin), json={
        "child_id": child_id, "type": "video",
    }).json()
    assert video2["status"] == "accepted"
    assert client.post(f"/calls/{video2['id']}/respond", headers=auth(admin),
                       json={"action": "end"}).status_code == 200

    audio2 = client.post("/calls/request", headers=auth(admin), json={
        "child_id": child_id, "type": "audio",
    }).json()
    assert audio2["status"] == "pending"


def test_ambient_audio_uses_one_time_microphone_consent_and_revocation_ends_it(client):
    admin, child_token, child_id = register_family(client, "ambient-explicit@test.local")

    # Il vecchio consenso alle chiamate audio non abilita automaticamente l'ascolto ambientale.
    assert client_patch(client, child_token, child_id, True, True, audio=True, video=False).status_code == 200
    not_consented = client.post("/calls/request", headers=auth(admin), json={
        "child_id": child_id, "type": "ambient", "reason": "Verifica ambiente",
        "max_minutes": 2,
    })
    assert not_consented.status_code == 201 and not_consented.json()["status"] == "pending"
    assert client.post(f"/calls/{not_consented.json()['id']}/respond", headers=auth(admin),
                       json={"action": "cancel"}).status_code == 200

    # Dopo il consenso ambientale esplicito una tantum, non serve accettare ogni sessione.
    assert client_patch(client, child_token, child_id, True, True, audio=True, video=False, ambient=True).status_code == 200
    requested = client.post("/calls/request", headers=auth(admin), json={
        "child_id": child_id, "type": "ambient", "reason": "Verifica ambiente",
        "max_minutes": 2,
    })
    assert requested.status_code == 201, requested.text
    call = requested.json()
    assert call["status"] == "accepted"
    assert call["accepted_at"] and call["consent_at"]

    # La sessione parte senza una seconda richiesta di accettazione.
    assert client.post(f"/calls/{call['id']}/signal", headers=auth(admin),
                       json={"kind": "offer", "payload": "{}"}).status_code == 201

    # Revocare il consenso dal dispositivo figlio chiude anche la sessione già attiva.
    revoked = client_patch(client, child_token, child_id, False, False)
    assert revoked.status_code == 200, revoked.text
    ended = client.get(f"/calls/{call['id']}", headers=auth(admin))
    assert ended.status_code == 200
    assert ended.json()["status"] == "ended"
