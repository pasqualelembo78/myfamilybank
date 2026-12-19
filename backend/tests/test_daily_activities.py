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


def test_daily_pack_assigns_later_child(client):
    admin, _, child_id = register_family(client, "admin-daily-later@test.local")
    first = client.post("/admin/activities/daily-pack", headers=auth(admin), json={"child_ids": [child_id]})
    assert first.status_code == 201, first.text

    # Nuovo figlio creato dopo il pacchetto
    r = client.post("/family/members", headers=auth(admin), json={
        "name": "Secondo", "username": "secondo", "pin": "1234",
    })
    assert r.status_code == 201, r.text
    child2 = r.json()["id"]

    again = client.post("/admin/activities/daily-pack", headers=auth(admin), json={"child_ids": [child_id, child2]})
    assert again.status_code == 201, again.text
    assert again.json()["created"] == []
    assert len(again.json()["newly_assigned"]) == 7

    for a in client.get("/activities", headers=auth(admin)).json():
        assert child_id in a["child_ids"]
        assert child2 in a["child_ids"]
