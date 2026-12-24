"""MyFamily Chat: messaggistica familiare, autorizzazioni e tempo reale."""

import pytest

from conftest import auth, register_family


def register_second_family(client):
    r = client.post("/auth/register", json={
        "family_name": "Altra Famiglia",
        "admin_name": "Altro Genitore",
        "email": "other@test.local",
        "password": "Password123",
        "pin": "9999",
        "child_name": "Altro Figlio",
        "child_username": "altrofiglio",
        "child_pin": "1111",
    })
    assert r.status_code == 200, r.text
    other_child = client.post("/auth/login", json={"identifier": "altrofiglio", "secret": "1111"})
    assert other_child.status_code == 200, other_child.text
    return r.json()["token"], other_child.json()["token"]


def first_direct(client, token):
    rows = client.get("/chat/conversations", headers=auth(token)).json()
    directs = [c for c in rows if c["kind"] == "direct"]
    assert directs, rows
    return directs[0]


def test_default_private_and_group_conversations(client):
    admin, child, child_id = register_family(client, "chat-default@test.local")
    parent_rows = client.get("/chat/conversations", headers=auth(admin)).json()
    child_rows = client.get("/chat/conversations", headers=auth(child)).json()
    assert any(c["kind"] == "direct" and c["participants"][0]["id"] in (child_id,) for c in parent_rows)
    assert any(c["kind"] == "group" and c["name"] == "Gruppo famiglia" for c in parent_rows)
    assert {c["id"] for c in child_rows}.issubset({c["id"] for c in parent_rows})
    assert any(c["kind"] == "group" for c in child_rows)


def test_send_history_pagination_read_receipts_and_unread(client):
    admin, child, child_id = register_family(client, "chat-history@test.local")
    conv = first_direct(client, admin)
    cid = conv["id"]

    assert client.post(
        f"/chat/conversations/{cid}/messages", headers=auth(admin), json={"body": "Ciao!"}
    ).status_code == 201
    sent = client.post(
        f"/chat/conversations/{cid}/messages", headers=auth(child), json={"body": "Ciao papà!"}
    )
    assert sent.status_code == 201, sent.text
    mid = sent.json()["id"]

    unread_admin = client.get("/chat/unread", headers=auth(admin)).json()
    assert unread_admin["total"] == 1
    assert unread_admin["conversations"][str(cid)] == 1

    page = client.get(f"/chat/conversations/{cid}/messages?limit=1", headers=auth(admin)).json()
    assert [m["body"] for m in page] == ["Ciao papà!"]
    older = client.get(
        f"/chat/conversations/{cid}/messages?before_id={mid}&limit=5", headers=auth(admin)
    ).json()
    assert [m["body"] for m in older] == ["Ciao!"]

    read = client.post(f"/chat/conversations/{cid}/read", headers=auth(admin), json={})
    assert read.status_code == 200 and read.json()["read"] == 1
    assert client.get("/chat/unread", headers=auth(admin)).json()["total"] == 0
    history = client.get(f"/chat/conversations/{cid}/messages", headers=auth(admin)).json()
    assert child_id in next(m for m in history if m["id"] == mid)["read_by"]

    events = client.get("/chat/events?after_message=0&after_receipt=0", headers=auth(child)).json()
    assert any(m["id"] == mid for m in events["messages"])


def test_chat_is_scoped_to_family_and_participants(client):
    admin, child, _ = register_family(client, "chat-scope@test.local")
    other_admin, other_child = register_second_family(client)
    cid = first_direct(client, admin)["id"]

    for token in (other_admin, other_child):
        assert client.get(f"/chat/conversations/{cid}", headers=auth(token)).status_code == 404
        assert client.get(f"/chat/conversations/{cid}/messages", headers=auth(token)).status_code == 404
        assert client.post(
            f"/chat/conversations/{cid}/messages", headers=auth(token), json={"body": "intruso"}
        ).status_code == 404

    anonymous = client.get("/chat/conversations")
    assert anonymous.status_code == 401
    with pytest.raises(Exception):
        with client.websocket_connect("/ws/chat") as ws:
            ws.receive_json()


def test_child_cannot_create_group_or_peer_chat_without_permission(client):
    admin, child, child_id = register_family(client, "chat-roles@test.local")
    client.post("/family/members", headers=auth(admin), json={
        "name": "Secondo", "username": "secondoroles", "pin": "2222",
    })
    parent_contacts = client.get("/chat/contacts", headers=auth(admin)).json()
    child_contacts_before = client.get("/chat/contacts", headers=auth(child)).json()
    child_user = next(p for p in parent_contacts if p["role"] == "child" and p["name"] == "Figlio")
    other_user = next(p for p in parent_contacts if p["name"] == "Secondo")
    assert all(p["id"] != other_user["id"] for p in child_contacts_before)

    assert client.post("/chat/conversations", headers=auth(child), json={
        "name": "Gruppo figli", "user_ids": [child_user["id"], other_user["id"]],
    }).status_code == 403
    assert client.post("/chat/conversations/direct", headers=auth(child), json={
        "user_id": other_user["id"],
    }).status_code == 403

    allowed = client.put(f"/admin/chat/permissions/{child_user['id']}", headers=auth(admin), json={"peer_chat": True})
    assert allowed.status_code == 200
    conv = client.post("/chat/conversations/direct", headers=auth(child), json={"user_id": other_user["id"]})
    assert conv.status_code == 201, conv.text
    assert conv.json()["kind"] == "direct"

    perms = client.get("/admin/chat/permissions", headers=auth(admin)).json()
    assert any(p["id"] == other_user["id"] and p["peer_chat"] is False for p in perms)
    assert any(p["id"] == child_user["id"] and p["peer_chat"] for p in perms)

    disabled = client.put(
        f"/admin/chat/permissions/{child_user['id']}", headers=auth(admin), json={"can_chat": False}
    )
    assert disabled.status_code == 200
    assert client.post(
        f"/chat/conversations/{conv.json()['id']}/messages", headers=auth(child), json={"body": "nope"}
    ).status_code == 403


def test_disabled_user_cannot_authenticate_and_is_skipped_on_push(client):
    admin, child, child_id = register_family(client, "chat-disabled@test.local")
    cid = first_direct(client, admin)["id"]
    child_user_id = next(
        p["id"] for p in client.get("/chat/contacts", headers=auth(admin)).json() if p["role"] == "child"
    )
    captured = []
    original = __import__("app").push_to_user

    def capture(db, user_id, title, body, data=None):
        captured.append((user_id, data or {}))

    __import__("app").push_to_user = capture
    try:
        assert client.post(
            f"/chat/conversations/{cid}/messages", headers=auth(admin), json={"body": "Messaggio"}
        ).status_code == 201
        assert captured and captured[0][0] == child_user_id
        assert captured[0][1]["kind"] == "chat_message"
        assert str(cid) == captured[0][1]["conversation_id"]
    finally:
        __import__("app").push_to_user = original

    # Uno username disattivato non può più usare il token esistente.
    with __import__("app").SessionLocal() as db:
        user = db.get(__import__("app").User, child_user_id)
        user.active = False
        db.commit()
    assert client.get("/chat/conversations", headers=auth(child)).status_code == 401


def test_attachment_validation_authored_download_and_magic_bytes(client):
    admin, child, _ = register_family(client, "chat-files@test.local")
    cid = first_direct(client, admin)["id"]
    png = b"\x89PNG\r\n\x1a\n" + b"fake-image-bytes"

    uploaded = client.post(
        f"/chat/conversations/{cid}/messages/upload",
        headers=auth(admin),
        data={"body": "Guarda!"},
        files={"attachment": ("foto.png", png, "image/png")},
    )
    assert uploaded.status_code == 201, uploaded.text
    msg = uploaded.json()
    assert msg["attachment"]["name"] == "foto.png"
    assert msg["attachment"]["type"] == "image/png"

    download = client.get(msg["attachment"]["url"], headers=auth(child))
    assert download.status_code == 200 and download.content == png
    assert client.get(msg["attachment"]["url"]).status_code == 401

    other_admin, _ = register_second_family(client)
    assert client.get(msg["attachment"]["url"], headers=auth(other_admin)).status_code == 404

    bad = client.post(
        f"/chat/conversations/{cid}/messages/upload", headers=auth(admin),
        files={"attachment": ("virus.exe", b"MZ\x90", "application/octet-stream")},
    )
    assert bad.status_code == 400
    fake = client.post(
        f"/chat/conversations/{cid}/messages/upload", headers=auth(admin),
        files={"attachment": ("falso.png", b"not a png", "image/png")},
    )
    assert fake.status_code == 400
    assert client.post(
        f"/chat/conversations/{cid}/messages", headers=auth(admin), json={"body": "x" * 10001}
    ).status_code == 400


def test_group_management_and_admin_conversation_control(client):
    admin, child, child_id = register_family(client, "chat-groups@test.local")
    client.post("/family/members", headers=auth(admin), json={
        "name": "Secondo", "username": "secondogroups", "pin": "2222",
    })
    contacts = client.get("/chat/contacts", headers=auth(admin)).json()
    child_user = next(p for p in contacts if p["name"] == "Figlio")
    second_user = next(p for p in contacts if p["name"] == "Secondo")
    created = client.post("/chat/conversations", headers=auth(admin), json={
        "name": "Gruppo prova", "user_ids": [child_user["id"], second_user["id"]],
    })
    assert created.status_code == 201, created.text
    gid = created.json()["id"]

    renamed = client.patch(f"/chat/conversations/{gid}", headers=auth(admin), json={"name": "Gruppo nuovo"})
    assert renamed.status_code == 200 and renamed.json()["name"] == "Gruppo nuovo"

    removed = client.delete(
        f"/chat/conversations/{gid}/participants/{second_user['id']}", headers=auth(admin)
    )
    assert removed.status_code == 200
    assert second_user["id"] not in next(
        c for c in client.get("/admin/chat/conversations", headers=auth(admin)).json() if c["id"] == gid
    )["participants"]

    added = client.post(f"/chat/conversations/{gid}/participants", headers=auth(admin), json={
        "user_ids": [second_user["id"]],
    })
    assert added.status_code == 201
    assert added.json()["added"] == [second_user["id"]]

    assert client.delete(f"/admin/chat/conversations/{gid}", headers=auth(admin)).status_code == 200
    assert client.get(f"/chat/conversations/{gid}/messages", headers=auth(admin)).status_code == 404


def test_websocket_authenticated_realtime_and_send(client):
    admin, child, _ = register_family(client, "chat-ws@test.local")
    cid = first_direct(client, admin)["id"]

    with pytest.raises(Exception):
        with client.websocket_connect("/ws/chat?token=non-valid-token") as ws:
            ws.receive_json()

    # Il client Android usa l'header Bearer: il token non compare nell'URL.
    with client.websocket_connect("/ws/chat", headers=auth(admin)) as header_ws:
        assert header_ws.receive_json()["type"] == "hello"

    with client.websocket_connect(f"/ws/chat?token={admin}") as parent_ws, \
         client.websocket_connect(f"/ws/chat?token={child}") as child_ws:
        assert parent_ws.receive_json()["type"] == "hello"
        assert child_ws.receive_json()["type"] == "hello"
        parent_ws.send_json({"type": "ping"})
        assert parent_ws.receive_json()["type"] == "pong"

        sent = client.post(
            f"/chat/conversations/{cid}/messages", headers=auth(admin), json={"body": "Realtime!"}
        )
        assert sent.status_code == 201
        for ws in (parent_ws, child_ws):
            event = ws.receive_json()
            assert event["type"] == "message"
            assert event["message"]["body"] == "Realtime!"

        child_ws.send_json({"type": "read", "conversation_id": cid, "message_id": sent.json()["id"]})
        event = parent_ws.receive_json()
        assert event["type"] == "read" and event["user_id"] != 0

        child_ws.send_json({
            "type": "send", "conversation_id": cid, "body": "Inviato via WebSocket",
        })
        event = parent_ws.receive_json()
        assert event["message"]["body"] == "Inviato via WebSocket"


def test_deleted_participant_preserves_history(client):
    admin, child, child_id = register_family(client, "chat-delete@test.local")
    cid = first_direct(client, admin)["id"]
    assert client.post(
        f"/chat/conversations/{cid}/messages", headers=auth(child), json={"body": "Ricordami"}
    ).status_code == 201
    deleted = client.delete(f"/family/members/{child_id}", headers=auth(admin))
    assert deleted.status_code == 200, deleted.text
    history = client.get(f"/chat/conversations/{cid}/messages", headers=auth(admin)).json()
    assert history and history[-1]["body"] == "Ricordami"
    assert history[-1]["sender_name"]
