from conftest import auth, register_family


def test_fcm_call_request_push_data_contains_call_metadata(client, monkeypatch):
    admin_token, child_token, child_id = register_family(client, "admin-fcm@test.local")
    captured = []

    def capture(db, user_id, title, body, data=None):
        captured.append((user_id, title, body, data))

    monkeypatch.setattr("app.push_to_user", capture)
    r = client.post("/calls/request", headers=auth(admin_token),
                    json={"child_id": child_id, "type": "audio", "reason": "Verifica FCM"})
    assert r.status_code == 201, r.text
    call_id = r.json()["id"]
    assert captured
    user_id, title, body, data = captured[-1]
    assert title == "Richiesta audio"
    assert data["kind"] == "call_request"
    assert data["call_id"] == str(call_id)
    assert data["call_type"] == "audio"
    assert data["call_status"] == "pending"
    assert data["notification_id"].isdigit()
