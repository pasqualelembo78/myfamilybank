from conftest import auth, register_family


def _activity(client, token, name="Attività prova", mvc=10):
    r = client.post("/admin/activities", headers=auth(token), json={
        "name": name, "description": "desc", "reward_mvc": mvc,
        "frequency": "giornaliera", "verification": "manuale",
    })
    assert r.status_code == 201, r.text
    return r.json()["id"]


def _reward(client, token, name="Premio prova"):
    r = client.post("/rewards", headers=auth(token), json={
        "name": name, "description": "desc", "price_eur": 5.0, "available": 2,
    })
    assert r.status_code == 201, r.text
    return r.json()["id"]


def _goal(client, token, child_id, name="Obiettivo prova"):
    r = client.post("/savings-goals", headers=auth(token), json={
        "child_id": child_id, "name": name, "target_eur": 20.0,
    })
    assert r.status_code == 201, r.text
    return r.json()["id"]


def test_activity_update_and_assignments(client):
    admin, _, child_id = register_family(client, "admin-edit-activity@test.local")
    aid = _activity(client, admin)

    r = client.patch(f"/admin/activities/{aid}", headers=auth(admin), json={
        "name": "Attività modificata", "reward_mvc": 25,
        "description": "nuova desc", "child_ids": [child_id],
    })
    assert r.status_code == 200, r.text
    acts = client.get("/activities", headers=auth(admin)).json()
    a = next(x for x in acts if x["id"] == aid)
    assert a["name"] == "Attività modificata"
    assert a["reward_cents"] == 2500
    assert a["description"] == "nuova desc"
    assert a["child_ids"] == [child_id]

    # Rimuovi assegnazioni
    r = client.patch(f"/admin/activities/{aid}", headers=auth(admin), json={"child_ids": []})
    assert r.status_code == 200, r.text
    a = next(x for x in client.get("/activities", headers=auth(admin)).json() if x["id"] == aid)
    assert a["child_ids"] == []


def test_activity_delete(client):
    admin, _, _ = register_family(client, "admin-delete-activity@test.local")
    aid = _activity(client, admin)
    r = client.delete(f"/admin/activities/{aid}", headers=auth(admin))
    assert r.status_code == 200, r.text
    assert all(x["id"] != aid for x in client.get("/activities", headers=auth(admin)).json())


def test_reward_update_and_delete(client):
    admin, _, child_id = register_family(client, "admin-edit-reward@test.local")
    rid = _reward(client, admin)

    r = client.patch(f"/admin/rewards/{rid}", headers=auth(admin), json={
        "name": "Premio modificato", "price_mvc": 750, "available": 5,
        "allowed_child_id_present": True, "allowed_child_id": child_id,
    })
    assert r.status_code == 200, r.text
    reward = next(x for x in client.get("/rewards", headers=auth(admin)).json() if x["id"] == rid)
    assert reward["name"] == "Premio modificato"
    assert reward["price_cents"] == 75000
    assert reward["available"] == 5
    assert reward["allowed_child_id"] == child_id

    # Rimuovi restrizione figlio
    r = client.patch(f"/admin/rewards/{rid}", headers=auth(admin), json={
        "allowed_child_id_present": True, "allowed_child_id": None,
    })
    assert r.status_code == 200, r.text
    reward = next(x for x in client.get("/rewards", headers=auth(admin)).json() if x["id"] == rid)
    assert reward["allowed_child_id"] is None

    r = client.delete(f"/admin/rewards/{rid}", headers=auth(admin))
    assert r.status_code == 200, r.text
    assert all(x["id"] != rid for x in client.get("/rewards", headers=auth(admin)).json())


def test_goal_update_and_delete(client):
    admin, child_token, child_id = register_family(client, "admin-edit-goal@test.local")
    gid = _goal(client, admin, child_id)

    r = client.patch(f"/savings-goals/{gid}", headers=auth(admin), json={
        "name": "Obiettivo modificato", "target_mvc": 5000,
    })
    assert r.status_code == 200, r.text
    goal = next(x for x in client.get("/savings-goals", headers=auth(admin)).json() if x["id"] == gid)
    assert goal["name"] == "Obiettivo modificato"
    assert goal["target_cents"] == 500000

    # Il figlio può modificare il proprio obiettivo
    r = client.patch(f"/savings-goals/{gid}", headers=auth(child_token), json={"name": "Obiettivo figlio"})
    assert r.status_code == 200, r.text

    r = client.delete(f"/savings-goals/{gid}", headers=auth(admin))
    assert r.status_code == 200, r.text
    assert all(x["id"] != gid for x in client.get("/savings-goals", headers=auth(admin)).json())


def test_cross_family_isolation(client):
    admin_a, _, _ = register_family(client, "admin-iso-a@test.local")
    admin_b, _, _ = register_family(client, "admin-iso-b@test.local")
    aid = _activity(client, admin_a)
    rid = _reward(client, admin_a)

    assert client.patch(f"/admin/activities/{aid}", headers=auth(admin_b), json={"name": "x"}).status_code == 404
    assert client.delete(f"/admin/activities/{aid}", headers=auth(admin_b)).status_code == 404
    assert client.patch(f"/admin/rewards/{rid}", headers=auth(admin_b), json={"name": "x"}).status_code == 404
    assert client.delete(f"/admin/rewards/{rid}", headers=auth(admin_b)).status_code == 404


def test_child_cannot_edit_admin_entities(client):
    admin, child_token, _ = register_family(client, "admin-edit-child-denied@test.local")
    aid = _activity(client, admin)
    rid = _reward(client, admin)
    assert client.patch(f"/admin/activities/{aid}", headers=auth(child_token), json={"name": "x"}).status_code == 403
    assert client.delete(f"/admin/activities/{aid}", headers=auth(child_token)).status_code == 403
    assert client.patch(f"/admin/rewards/{rid}", headers=auth(child_token), json={"name": "x"}).status_code == 403
    assert client.delete(f"/admin/rewards/{rid}", headers=auth(child_token)).status_code == 403
