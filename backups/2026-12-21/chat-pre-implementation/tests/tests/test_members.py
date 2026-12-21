from conftest import auth, register_family


def test_update_member_changes_name_username_pin_avatar(client):
    admin_token, child_token, child_id = register_family(
        client, "admin-member-update@test.local", child_username="figlioupdate"
    )

    other_admin, _, _ = register_family(client, "admin-member-other@test.local", child_username="occupato")
    taken = client.patch(
        f"/family/members/{child_id}", headers=auth(admin_token),
        json={"username": "occupato"},
    )
    assert taken.status_code == 409, taken.text
    taken_case = client.patch(
        f"/family/members/{child_id}", headers=auth(admin_token),
        json={"username": "OCCUPATO"},
    )
    assert taken_case.status_code == 409, taken_case.text

    r = client.patch(
        f"/family/members/{child_id}", headers=auth(admin_token),
        json={"name": "Nuovo Nome", "username": "nuovofiglio", "pin": "7777", "avatar": "👧"},
    )
    assert r.status_code == 200, r.text
    data = r.json()
    assert data["name"] == "Nuovo Nome"
    assert data["username"] == "nuovofiglio"
    assert data["avatar"] == "👧"

    members = client.get("/family/members", headers=auth(admin_token)).json()
    assert members[0]["username"] == "nuovofiglio"

    login = client.post("/auth/login", json={"identifier": "nuovofiglio", "secret": "7777"})
    assert login.status_code == 200, login.text
    assert login.json()["user"]["name"] == "Nuovo Nome"
    old_login = client.post("/auth/login", json={"identifier": "figlioupdate", "secret": "4321"})
    assert old_login.status_code == 401

    # Il token emesso prima della modifica resta valido (JWT stateless).
    assert client.get("/family/members", headers=auth(child_token)).status_code == 200
    bad = client.patch(f"/family/members/{child_id}", headers=auth(child_token), json={"name": "x"})
    assert bad.status_code == 403
    assert other_admin  # secondo family isolata


def test_delete_member_removes_user_and_child(client):
    admin_token, child_token, child_id = register_family(
        client, "admin-member-delete@test.local", child_username="figliodelete"
    )
    other_admin, _, other_child = register_family(
        client, "admin-member-delete2@test.local", child_username="figlioaltro"
    )

    bad = client.delete(f"/family/members/{child_id}", headers=auth(child_token))
    assert bad.status_code == 403

    r = client.delete(f"/family/members/{child_id}", headers=auth(admin_token))
    assert r.status_code == 200, r.text
    assert r.json()["ok"] is True

    assert client.get("/family/members", headers=auth(admin_token)).json() == []
    login = client.post("/auth/login", json={"identifier": "figliodelete", "secret": "4321"})
    assert login.status_code == 401
    missing = client.delete(f"/family/members/{child_id}", headers=auth(admin_token))
    assert missing.status_code == 404

    # L'altra famiglia non è stata toccata.
    others = client.get("/family/members", headers=auth(other_admin)).json()
    assert [x["id"] for x in others] == [other_child]
