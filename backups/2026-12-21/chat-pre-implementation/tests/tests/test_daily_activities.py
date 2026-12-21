from conftest import auth, register_family


def test_daily_pack_creates_expected_mvc_activities(client):
    admin, _, child_id = register_family(client, "admin-daily-pack@test.local")
    r = client.post("/admin/activities/daily-pack", headers=auth(admin), json={"child_ids": [child_id]})
    assert r.status_code == 201, r.text
    data = r.json()
    assert len(data["created"]) == 7
    assert data["existing"] == []

    acts = client.get("/activities", headers=auth(admin)).json()
    by_name = {a["name"]: a for a in acts}
    expected = {
        "Rifare il letto": 10,
        "Riordinare la camera": 20,
        "Igiene personale mattina e sera": 10,
        "Svolgere tutti i compiti": 40,
        "Preparare lo zaino": 10,
        "Apparecchiare o sparecchiare": 10,
        "Riordinare dopo aver utilizzato qualcosa": 10,
    }
    for name, mvc in expected.items():
        assert by_name[name]["reward_cents"] == mvc
        assert by_name[name]["frequency"] == "giornaliera"
        assert child_id in by_name[name]["child_ids"]

    again = client.post("/admin/activities/daily-pack", headers=auth(admin), json={"child_ids": [child_id]})
    assert again.status_code == 201
    assert again.json()["created"] == []
    assert len(again.json()["existing"]) == 7


def test_daily_pack_restores_removed_assignments(client):
    admin, _, child_id = register_family(client, "admin-daily-later@test.local")
    first = client.post("/admin/activities/daily-pack", headers=auth(admin), json={"child_ids": [child_id]})
    assert first.status_code == 201, first.text

    # L'admin rimuove l'assegnazione di un'attività con "Modifica"
    acts = client.get("/activities", headers=auth(admin)).json()
    aid = acts[0]["id"]
    r = client.patch(f"/admin/activities/{aid}", headers=auth(admin), json={"child_ids": []})
    assert r.status_code == 200, r.text

    # Il pacchetto ripristina solo l'assegnazione mancante
    again = client.post("/admin/activities/daily-pack", headers=auth(admin), json={"child_ids": [child_id]})
    assert again.status_code == 201, again.text
    assert again.json()["created"] == []
    assert [x["activity"] for x in again.json()["newly_assigned"]] == [acts[0]["name"]]

    for a in client.get("/activities", headers=auth(admin)).json():
        assert child_id in a["child_ids"]


def test_new_child_inherits_activities_immediately(client):
    admin, _, child_id = register_family(client, "admin-new-child@test.local")
    r = client.post("/admin/activities/daily-pack", headers=auth(admin), json={"child_ids": [child_id]})
    assert r.status_code == 201, r.text

    # Il nuovo figlio non deve dover cliccare nulla per vedere le attività
    r = client.post("/family/members", headers=auth(admin), json={
        "name": "Nuovo", "username": "nuovofiglio", "pin": "1234",
    })
    assert r.status_code == 201, r.text
    new_child = r.json()["id"]

    login = client.post("/auth/login", json={"identifier": "nuovofiglio", "secret": "1234"})
    assert login.status_code == 200, login.text
    token = login.json()["token"]

    acts = client.get("/activities", headers=auth(token)).json()
    assert len(acts) == 7
    assert all(new_child in a["child_ids"] for a in acts)
