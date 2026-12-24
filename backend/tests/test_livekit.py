"""Test del motore multimediale LiveKit e del fallback WebRTC."""
import base64
import json

import jwt
from sqlalchemy import select

import app as backend
from conftest import auth, register_family


def _decode_lk_token(token):
    header = jwt.get_unverified_header(token)
    assert header["alg"] == "HS256"
    return jwt.decode(token, backend.LIVEKIT_API_SECRET, algorithms=["HS256"],
                      issuer=backend.LIVEKIT_API_KEY)


def _create_call(client, admin_token, child_id, call_type="audio"):
    r = client.post("/calls/request", headers=auth(admin_token), json={
        "type": call_type, "child_id": child_id, "max_seconds": 300
    })
    assert r.status_code in (200, 201), r.text
    return r.json()["id"]


def test_media_engine_config_and_livekit_token_grants(client, monkeypatch):
    deleted = []
    monkeypatch.setattr(backend, "livekit_delete_room", lambda room: deleted.append(room) or True)
    admin, child, child_id = register_family(client, "lk-config@test.local")

    cfg = client.get("/calls/config", headers=auth(admin))
    assert cfg.status_code == 200
    assert cfg.json()["media_engine"] == "livekit"
    assert cfg.json()["livekit_url"] == "wss://www.myfamilybank.it/livekit"
    # WebRTC resta disponibile come fallback
    assert len(cfg.json()["iceServers"]) >= 1
    engine = client.get("/media/engine", headers=auth(admin))
    assert engine.json() == {
        "media_engine": "livekit",
        "livekit_url": "wss://www.myfamilybank.it/livekit",
        "webrtc": True,
    }

    call_id = _create_call(client, admin, child_id, "audio")
    r = client.post("/media/token", headers=auth(admin),
                    json={"call_id": call_id, "kind": "audio"})
    assert r.status_code == 200, r.text
    body = r.json()
    assert body["room"] == f"mfb-1-{call_id}"
    claims = _decode_lk_token(body["token"])
    assert claims["iss"] == backend.LIVEKIT_API_KEY
    assert claims["sub"].startswith("admin:")
    assert claims["video"]["roomJoin"] is True
    assert claims["video"]["room"] == body["room"]
    assert claims["video"]["canPublish"] is True
    assert claims["video"]["canPublishSources"] == ["microphone"]
    assert claims["video"]["canPublishData"] is False
    metadata = json.loads(claims["metadata"])
    assert metadata["call_id"] == call_id
    assert metadata["engine"] == "livekit"

    # Il token è registrato in DB con scadenza, per revoca e audit
    with backend.SessionLocal() as db:
        row = db.execute(select(backend.MediaToken).where(
            backend.MediaToken.jti == body["jti"])).scalar_one()
        assert row.user_id == 1
        assert row.call_id == call_id
        assert row.revoked is False

    # Chiusura della chiamata -> revoca token + DeleteRoom
    end = client.post(f"/calls/{call_id}/respond", headers=auth(admin),
                      json={"action": "end"})
    assert end.status_code == 200
    assert deleted == [body["room"]]
    with backend.SessionLocal() as db:
        row = db.execute(select(backend.MediaToken).where(
            backend.MediaToken.jti == body["jti"])).scalar_one()
        assert row.revoked is True


def test_ambient_admin_is_subscribe_only_and_family_isolation(client, monkeypatch):
    deleted = []
    monkeypatch.setattr(backend, "livekit_delete_room", lambda room: deleted.append(room) or True)
    admin, child, child_id = register_family(client, "lk-ambient@test.local", "ambientchild")
    other_admin, _, _ = register_family(client, "lk-other@test.local", "otherchild")

    call_id = _create_call(client, admin, child_id, "ambient")
    r = client.post("/media/token", headers=auth(admin),
                    json={"call_id": call_id, "kind": "ambient"})
    assert r.status_code == 200
    claims = _decode_lk_token(r.json()["token"])
    assert claims["video"]["canPublish"] is False
    assert claims["video"]["canSubscribe"] is True
    assert claims["video"]["canPublishSources"] == []

    # Il figlio pubblica il microfono in ascolto ambientale
    r_child = client.post("/media/token", headers=auth(child),
                          json={"call_id": call_id, "kind": "ambient"})
    assert r_child.status_code == 200
    child_claims = _decode_lk_token(r_child.json()["token"])
    assert child_claims["video"]["canPublish"] is True
    assert child_claims["video"]["canPublishSources"] == ["microphone"]

    # Un'altra famiglia non può ottenere token per questa chiamata
    forbidden = client.post("/media/token", headers=auth(other_admin),
                            json={"call_id": call_id, "kind": "ambient"})
    assert forbidden.status_code == 404
    assert client.post("/media/tokens/revoke", headers=auth(other_admin),
                       json={"call_id": call_id}).json()["revoked"] == 0

    # Revoca esplicita dei token della famiglia
    rev = client.post("/media/tokens/revoke", headers=auth(admin),
                      json={"call_id": call_id})
    assert rev.status_code == 200
    assert rev.json()["revoked"] == 2
    assert r.json()["room"] in deleted


def test_consent_revocation_closes_livekit_room(client, monkeypatch):
    deleted = []
    monkeypatch.setattr(backend, "livekit_delete_room", lambda room: deleted.append(room) or True)
    admin, child, child_id = register_family(client, "lk-revoke@test.local", "revokchild")
    # Consenso una-tantum attivo
    assert client.patch("/calls/consent", headers=auth(child), json={
        "child_id": child_id, "enabled": True, "audio": True,
        "ambient": True, "video": True, "permissions_granted": True
    }).status_code == 200
    call_id = _create_call(client, admin, child_id, "audio")
    tok = client.post("/media/token", headers=auth(admin),
                      json={"call_id": call_id, "kind": "audio"})
    assert tok.status_code == 200
    room = tok.json()["room"]
    # La revoca del consenso dal dispositivo figlio chiude la sessione
    # attiva, revoca i token LiveKit e cancella la room.
    rev = client.patch("/calls/consent", headers=auth(child), json={
        "child_id": child_id, "enabled": False, "audio": False,
        "ambient": False, "video": False, "permissions_granted": False
    })
    assert rev.status_code == 200
    assert room in deleted


def test_media_engine_fallback_to_webrtc(client, monkeypatch):
    monkeypatch.setattr(backend, "MEDIA_ENGINE", "webrtc")
    admin, _, _ = register_family(client, "lk-fallback@test.local")
    cfg = client.get("/calls/config", headers=auth(admin))
    assert cfg.json()["media_engine"] == "webrtc"
    assert cfg.json()["livekit_url"] is None
    assert len(cfg.json()["iceServers"]) >= 1
    assert client.get("/media/engine", headers=auth(admin)).json()["webrtc"] is True
