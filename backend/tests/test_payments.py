from conftest import auth, register_family


def test_payment_config_and_manual_topup_flow(client):
    admin, child, _ = register_family(client, "pay@test.local")

    cfg = client.get("/payments/config", headers=auth(admin))
    assert cfg.status_code == 200
    body = cfg.json()
    assert body["rate_mvc_per_eur"] == 100
    providers = {p["id"]: p for p in body["providers"]}
    assert providers["manual_cash"]["enabled"] is True
    assert providers["bank_transfer"]["enabled"] is True
    assert providers["paypal"]["enabled"] is False
    assert providers["stripe"]["enabled"] is False

    # saldo iniziale (default 100 MVC)
    w = client.get("/admin/payments/wallet", headers=auth(admin)).json()
    assert w["balance_mvc_cents"] == 100

    # crea ricarica contanti
    r = client.post("/admin/payments/topups", headers=auth(admin), json={
        "amount_eur": 10,
        "provider": "manual_cash",
        "note": "Tabacchino ricevuta 123",
        "idempotency_key": "cash-001",
    })
    assert r.status_code == 201, r.text
    topup = r.json()
    assert topup["status"] == "pending"
    assert topup["amount_eur_cents"] == 1000
    assert topup["mvc_cents"] == 1000
    assert topup["provider"] == "manual_cash"

    # idempotenza
    r2 = client.post("/admin/payments/topups", headers=auth(admin), json={
        "amount_eur": 10,
        "provider": "manual_cash",
        "note": "dup",
        "idempotency_key": "cash-001",
    })
    assert r2.status_code == 201
    assert r2.json()["id"] == topup["id"]

    # conferma manuale
    c = client.post(f"/admin/payments/topups/{topup['id']}/confirm", headers=auth(admin), json={
        "provider_ref": "RICEVUTA-123",
        "note": "verificata",
    })
    assert c.status_code == 200, c.text
    assert c.json()["status"] == "confirmed"
    assert c.json()["provider_ref"] == "RICEVUTA-123"
    assert c.json()["confirmed_at"]

    w2 = client.get("/admin/payments/wallet", headers=auth(admin)).json()
    assert w2["balance_mvc_cents"] == 1100

    # conferma idempotente
    c2 = client.post(f"/admin/payments/topups/{topup['id']}/confirm", headers=auth(admin), json={})
    assert c2.status_code == 200
    w3 = client.get("/admin/payments/wallet", headers=auth(admin)).json()
    assert w3["balance_mvc_cents"] == 1100

    listing = client.get("/admin/payments/topups", headers=auth(admin)).json()
    assert len(listing) == 1
    assert listing[0]["id"] == topup["id"]

    # figlio non può accedere
    assert client.get("/admin/payments/wallet", headers=auth(child)).status_code == 403
    assert client.post("/admin/payments/topups", headers=auth(child), json={"amount_eur": 1, "provider": "manual_cash"}).status_code == 403


def test_payment_provider_not_configured_and_cancel(client):
    admin, _, _ = register_family(client, "pay2@test.local")
    r = client.post("/admin/payments/topups", headers=auth(admin), json={"amount_eur": 5, "provider": "paypal"})
    assert r.status_code == 400
    r = client.post("/admin/payments/topups", headers=auth(admin), json={"amount_eur": 5, "provider": "stripe"})
    assert r.status_code == 400

    t = client.post("/admin/payments/topups", headers=auth(admin), json={"amount_eur": 5, "provider": "bank_transfer"})
    assert t.status_code == 201
    tid = t.json()["id"]
    canceled = client.post(f"/admin/payments/topups/{tid}/cancel", headers=auth(admin))
    assert canceled.status_code == 200
    assert canceled.json()["status"] == "canceled"
    # non confermabile
    assert client.post(f"/admin/payments/topups/{tid}/confirm", headers=auth(admin), json={}).status_code == 409
