import hashlib
import hmac
import base64
import time

from conftest import auth, register_family


MODES = ["nessuna", "foto_facoltativa", "foto_obbligatoria", "videochiamata", "manuale"]


def test_approval_flow_all_modes_pending_and_single_credit(client):
    admin_token, child_token, child_id = register_family(client)
    made = []
    for mode in MODES:
        r = client.post("/admin/activities", headers=auth(admin_token), json={
            "name": f"Attività {mode}",
            "description": "test",
            "reward_eur": 1.00,
            "frequency": "giornaliera",
            "verification": mode,
            "child_ids": [child_id],
        })
        assert r.status_code == 201, r.text
        aid = r.json()["id"]
        files = None
        if mode == "foto_obbligatoria":
            files = {"photo": ("prova.jpg", b"jpeg", "image/jpeg")}
        s = client.post("/submissions", headers=auth(child_token),
                        data={"activity_id": aid, "note": "fatto", "proof_type": "photo" if files else "none"},
                        files=files)
        assert s.status_code == 201, s.text
        assert s.json()["status"] == "pending"
        made.append((mode, s.json()["id"]))

    pending = client.get("/admin/stats", headers=auth(admin_token)).json()["pending_submissions"]
    assert pending == len(MODES)

    for mode, sid in made:
        deny = client.post(f"/admin/submissions/{sid}/approve", headers=auth(child_token))
        assert deny.status_code == 403
        ok = client.post(f"/admin/submissions/{sid}/approve", headers=auth(admin_token))
        assert ok.status_code == 200, ok.text
        assert ok.json()["status"] == "approved"
        assert ok.json()["credited_cents"] == 100
        assert ok.json()["transaction_id"]
        again = client.post(f"/admin/submissions/{sid}/approve", headers=auth(admin_token))
        assert again.status_code == 409

    subs = client.get("/submissions", headers=auth(admin_token)).json()
    assert {x["verification"] for x in subs} == set(MODES)
    assert all(x["status"] == "approved" for x in subs)
    txs = client.get("/transactions", headers=auth(admin_token), params={"child_id": child_id}).json()
    assert len(txs) == len(MODES)
    assert all(x["amount_cents"] == 100 and x["kind"] == "activity" for x in txs)
    wallet = client.get("/wallets", headers=auth(admin_token)).json()[0]
    assert wallet["balance_cents"] == len(MODES) * 100


def test_call_flow_consent_roles_signals_end(client):
    admin_token, child_token, child_id = register_family(client, "admin2@test.local")
    bad_admin, _, _ = register_family(client, "admin3@test.local")

    r = client.post("/calls/request", headers=auth(child_token),
                    json={"child_id": child_id, "type": "audio"})
    assert r.status_code == 403

    r = client.post("/calls/request", headers=auth(admin_token),
                    json={"child_id": child_id, "type": "video", "reason": "Verifica", "max_minutes": 5})
    assert r.status_code == 201, r.text
    call = r.json()
    assert call["status"] == "pending"
    cid = call["id"]

    other = client.get(f"/calls/{cid}", headers=auth(bad_admin))
    assert other.status_code == 404

    r = client.post(f"/calls/{cid}/respond", headers=auth(admin_token), json={"action": "accept"})
    assert r.status_code == 403

    r = client.post(f"/calls/{cid}/signal", headers=auth(child_token),
                    json={"kind": "offer", "payload": "{}"})
    assert r.status_code == 409

    r = client.post(f"/calls/{cid}/respond", headers=auth(child_token), json={"action": "accept"})
    assert r.status_code == 200, r.text
    assert r.json()["status"] == "accepted"
    assert r.json()["consent_at"]

    r = client.post(f"/calls/{cid}/signal", headers=auth(admin_token),
                    json={"kind": "offer", "payload": "{\"type\":\"offer\"}"})
    assert r.status_code == 201
    sig = client.get(f"/calls/{cid}/signals", headers=auth(child_token)).json()
    assert any(x["kind"] == "offer" and x["sender_role"] == "admin" for x in sig)

    r = client.post(f"/calls/{cid}/respond", headers=auth(child_token), json={"action": "end"})
    assert r.status_code == 200
    assert r.json()["status"] == "ended"
    sig = client.get(f"/calls/{cid}/signals", headers=auth(admin_token)).json()
    assert any(x["kind"] == "hangup" for x in sig)
    assert client.post(f"/calls/{cid}/signal", headers=auth(admin_token),
                       json={"kind": "offer", "payload": "{}"}).status_code == 409


def test_call_reject_cancel_and_temporary_turn_credentials(client):
    admin_token, child_token, child_id = register_family(client, "admin4@test.local")
    call = client.post("/calls/request", headers=auth(admin_token),
                       json={"child_id": child_id, "type": "audio"}).json()
    cid = call["id"]
    r = client.post(f"/calls/{cid}/respond", headers=auth(child_token), json={"action": "reject"})
    assert r.status_code == 200
    assert r.json()["status"] == "rejected"
    assert client.post(f"/calls/{cid}/respond", headers=auth(admin_token),
                       json={"action": "cancel"}).status_code == 409

    call2 = client.post("/calls/request", headers=auth(admin_token),
                        json={"child_id": child_id, "type": "audio"}).json()["id"]
    r = client.post(f"/calls/{call2}/respond", headers=auth(admin_token), json={"action": "cancel"})
    assert r.status_code == 200
    assert r.json()["status"] == "cancelled"

    cfg = client.get("/calls/config", headers=auth(child_token)).json()
    assert cfg["consent_required"] is True
    assert cfg["recording"] is False
    assert cfg["supported"] == ["audio", "video", "ambient"]
    turn = next(x for x in cfg["iceServers"] if "turn:" in x["urls"][0] or "turns:" in x["urls"][0])
    user, credential = turn["username"], turn["credential"]
    expiry, uid = user.split(":", 1)
    assert int(expiry) > int(time.time())
    assert uid == str(client.get("/families/current", headers=auth(child_token)).json()["id"]) or uid.isdigit()
    expected = base64.b64encode(hmac.new(b"test-turn-secret", user.encode(), hashlib.sha1).digest()).decode()
    assert credential == expected
    _, child_token2, child_id2 = register_family(client, "admin5@test.local")
    cfg2 = client.get("/calls/config", headers=auth(child_token2)).json()
    turn2 = next(x for x in cfg2["iceServers"] if "turn:" in x["urls"][0] or "turns:" in x["urls"][0])
    assert turn2["username"] != user
