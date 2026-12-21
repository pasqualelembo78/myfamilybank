"""Test correzioni della sezione paghetta."""
from conftest import auth, register_family


def _mk_activity(client, token, name, mvc, child_ids, frequency="giornaliera", verification="nessuna"):
    r = client.post("/admin/activities", headers=auth(token), json={
        "name": name, "description": "d", "reward_mvc": mvc,
        "frequency": frequency, "verification": verification, "child_ids": child_ids,
    })
    assert r.status_code == 201, r.text
    return r.json()["id"]


def _submit(client, child_token, activity_id):
    r = client.post("/submissions", headers=auth(child_token),
                    data={"activity_id": activity_id, "note": "fatto", "proof_type": "none"})
    assert r.status_code in (200, 201), r.text
    return r.json().get("id")


def test_activity_invalid_frequency_rejected(client):
    admin, _, child_id = register_family(client, "pg-freq-invalid@test.local")
    r = client.post("/admin/activities", headers=auth(admin), json={
        "name": "X", "description": "", "reward_mvc": 5,
        "frequency": "settimanasciale", "child_ids": [child_id]})
    assert r.status_code == 400, r.text


def test_weekly_activity_dedupe_one_per_week(client):
    admin, child_token, child_id = register_family(client, "pg-freq-week@test.local")
    a = _mk_activity(client, admin, "Settimanale", 10, [child_id], frequency="settimanale")
    s1 = _submit(client, child_token, a)
    assert s1 is not None
    # seconda invio nella stessa settimana → 409
    r = client.post("/submissions", headers=auth(child_token),
                    data={"activity_id": a, "note": "t2", "proof_type": "none"})
    assert r.status_code == 409, r.text


def test_once_activity_allows_multiple_submissions(client):
    admin, child_token, child_id = register_family(client, "pg-freq-once@test.local")
    a = _mk_activity(client, admin, "Una tantum", 10, [child_id], frequency="una tantum")
    s1 = _submit(client, child_token, a)
    s2 = _submit(client, child_token, a)
    assert s1 is not None and s2 is not None


def test_activity_reactivation_keeps_assignments(client):
    admin, child_token, child_id = register_family(client, "pg-reactivate@test.local")
    r = client.post("/admin/activities", headers=auth(admin), json={
        "name": "T", "description": "", "reward_mvc": 5, "child_ids": [child_id]})
    aid = r.json()["id"]
    r = client.delete(f"/admin/activities/{aid}", headers=auth(admin))
    assert r.status_code == 200
    r = client.patch(f"/admin/activities/{aid}", headers=auth(admin), json={"active": True})
    assert r.status_code == 200, r.text
    acts = client.get("/activities", headers=auth(admin)).json()
    assert any(x["id"] == aid for x in acts)
    # dopo la riattivazione l'attività è di nuovo inviabile per il figlio
    r = client.post("/submissions", headers=auth(child_token),
                    data={"activity_id": aid, "note": "fatto", "proof_type": "none"})
    assert r.status_code == 201, r.text
    r = client.post("/admin/activities", headers=auth(admin), json={
        "name": "Altra", "description": "", "reward_mvc": 5, "child_ids": [child_id]})
    aid2 = r.json()["id"]
    r = client.patch(f"/admin/activities/{aid2}", headers=auth(admin), json={"active": False})
    assert r.status_code == 200, r.text
    # attività disattivata non compare
    acts = client.get("/activities", headers=auth(admin)).json()
    assert all(x["id"] != aid2 for x in acts)


def _mk_reward(client, token, name, available=1, mvc=1):
    r = client.post("/rewards", headers=auth(token), json={
        "name": name, "description": "", "price_mvc": mvc, "available": available})
    assert r.status_code == 201, r.text
    return r.json()["id"]


def test_reward_stock_exhausted_blocks_riscatto(client):
    admin, child_token, child_id = register_family(client, "pg-reward-stock@test.local")
    rid = _mk_reward(client, admin, "Premio X", available=1, mvc=1)
    # il figlio parte da saldo 0: accredito 1 EUR
    r = client.post("/admin/transactions", headers=auth(admin), json={
        "child_id": child_id, "amount_eur": 1.0, "kind": "credit", "reason": "Acconto"})
    assert r.status_code == 201, r.text
    # richiesta
    r = client.post("/redemptions", headers=auth(child_token), data={"reward_id": rid})
    assert r.status_code == 201, r.text
    red_id = r.json()["id"]
    # seconda richiesta con lo stesso premio → 409 scorte esaurite
    r = client.post("/redemptions", headers=auth(child_token), data={"reward_id": rid})
    assert r.status_code == 409, r.text
    # approva
    r = client.post(f"/admin/redemptions/{red_id}/approve", headers=auth(admin))
    assert r.status_code == 200, r.text
    rewards = client.get("/rewards", headers=auth(admin)).json()
    assert next(x for x in rewards if x["id"] == rid)["available"] == 0
    # una volta esaurita, non si può più richiedere
    r = client.post("/redemptions", headers=auth(child_token), data={"reward_id": rid})
    assert r.status_code == 409, r.text


def test_reward_invalid_name_rejected(client):
    admin, _, _ = register_family(client, "pg-reward-name@test.local")
    r = client.post("/rewards", headers=auth(admin), json={
        "name": "   ", "description": "", "price_mvc": 100})
    assert r.status_code == 400, r.text
