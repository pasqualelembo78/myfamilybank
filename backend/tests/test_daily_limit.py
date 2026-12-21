from conftest import auth, register_family


def _activity(client, token, name, mvc, child_ids=None):
    r = client.post("/admin/activities", headers=auth(token), json={
        "name": name, "description": "test", "reward_mvc": mvc,
        "frequency": "giornaliera", "verification": "nessuna",
        "child_ids": child_ids or [],
    })
    assert r.status_code == 201, r.text
    return r.json()["id"]


def _submit(client, child_token, activity_id):
    r = client.post("/submissions", headers=auth(child_token),
                    data={"activity_id": activity_id, "note": "fatto", "proof_type": "none"})
    assert r.status_code == 201, r.text
    return r.json()["id"]


def _approve(client, admin_token, submission_id):
    r = client.post(f"/admin/submissions/{submission_id}/approve", headers=auth(admin_token))
    assert r.status_code == 200, r.text
    return r.json()


def test_default_limit_and_admin_update(client):
    admin, _, _ = register_family(client, "admin-limit-default@test.local")
    info = client.get("/activity-limit", headers=auth(admin)).json()
    assert info["daily_limit_cents"] == 0
    assert info["daily_limit_eur"] == "0.00"
    assert info["enabled"] is False

    r = client.patch("/admin/activity-limit", headers=auth(admin), json={"daily_limit_mvc": 25})
    assert r.status_code == 200, r.text
    assert r.json()["daily_limit_mvc"] == 25
    assert client.get("/activity-limit", headers=auth(admin)).json()["daily_limit_cents"] == 2500

    r = client.patch("/admin/activity-limit", headers=auth(admin), json={"daily_limit_mvc": -1})
    assert r.status_code == 400


def test_daily_cap_clamps_approval(client):
    admin, child_token, child_id = register_family(client, "admin-limit-cap@test.local")
    client.patch("/admin/activity-limit", headers=auth(admin), json={"daily_limit_mvc": 25})

    a1 = _activity(client, admin, "Attività 10", 10, [child_id])
    a2 = _activity(client, admin, "Attività 20", 20, [child_id])
    s1 = _submit(client, child_token, a1)
    s2 = _submit(client, child_token, a2)

    first = _approve(client, admin, s1)
    assert first["credited_cents"] == 1000
    assert first["capped"] is False

    second = _approve(client, admin, s2)
    assert second["credited_cents"] == 1500
    assert second["capped"] is True
    assert second["daily_limit_cents"] == 2500

    wallet = client.get("/wallets", headers=auth(admin)).json()[0]
    assert wallet["balance_cents"] == 2500

    progress = client.get("/activity-limit", headers=auth(child_token)).json()
    assert progress["earned_today_cents"] == 2500
    assert progress["remaining_cents"] == 0
    assert progress["daily_limit_eur"] == "25.00"


def test_zero_disables_limit(client):
    admin, child_token, child_id = register_family(client, "admin-limit-off@test.local")
    client.patch("/admin/activity-limit", headers=auth(admin), json={"daily_limit_mvc": 0})

    sid = _submit(client, child_token, _activity(client, admin, "Attività 100", 100, [child_id]))
    result = _approve(client, admin, sid)
    assert result["credited_cents"] == 10000
    assert result["capped"] is False
    assert client.get("/activity-limit", headers=auth(admin)).json()["enabled"] is False


def test_only_child_can_change_own_limit_view(client):
    admin_a, _, _ = register_family(client, "admin-limit-iso-a@test.local")
    admin_b, _, _ = register_family(client, "admin-limit-iso-b@test.local")
    client.patch("/admin/activity-limit", headers=auth(admin_a), json={"daily_limit_mvc": 50})
    assert client.get("/activity-limit", headers=auth(admin_b)).json()["daily_limit_cents"] == 0
