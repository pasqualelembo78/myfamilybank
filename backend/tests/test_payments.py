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


def test_parent_to_child_transfer_flow(client):
    admin, child, child_id = register_family(client, "transfer@test.local")

    # Credito iniziale del genitore (default 100 MVC) dal saldo famiglia.
    r = client.get("/admin/payments/wallet", headers=auth(admin))
    assert r.status_code == 200
    assert r.json()["balance_mvc_cents"] == 100

    # Trasferimento di 60 MVC al figlio (con idempotency_key)
    r = client.post("/admin/payments/transfer", headers=auth(admin), json={
        "child_id": child_id, "amount_mvc_cents": 60, "idempotency_key": "idem-1",
    })
    assert r.status_code == 201, r.text
    out = r.json()
    assert out["ok"] is True and out["already"] is False
    assert out["amount_mvc_cents"] == 60
    assert out["new_parent_balance_cents"] == 40

    # Idempotenza: stessa richiesta con la stessa idempotency_key
    r3 = client.post("/admin/payments/transfer", headers=auth(admin), json={
        "child_id": child_id, "amount_mvc_cents": 60,
        "idempotency_key": "idem-1",
    })
    assert r3.status_code == 201, r3.text
    assert r3.json()["already"] is True

    # Il figlio ha ricevuto i MVC nel wallet
    w = client.get("/wallets", headers=auth(child)).json()
    assert w[0]["balance_cents"] == 60

    # Saldo genitore ridotto
    w2 = client.get("/admin/payments/wallet", headers=auth(admin)).json()
    assert w2["balance_mvc_cents"] == 40

    # Storico transfer per il figlio e per famiglia
    tr = client.get("/admin/payments/transfers?child_id=" + str(child_id), headers=auth(admin)).json()
    assert len(tr) == 1 and tr[0]["amount_cents"] == 60
    tr_all = client.get("/admin/payments/transfers", headers=auth(admin)).json()
    assert len(tr_all) == 1

    # Importo troppo grande -> 400
    assert client.post("/admin/payments/transfer", headers=auth(admin), json={
        "child_id": child_id, "amount_mvc_cents": 1000,
    }).status_code == 400
    # Importo non positivo -> 400
    assert client.post("/admin/payments/transfer", headers=auth(admin), json={
        "child_id": child_id, "amount_mvc_cents": 0,
    }).status_code == 400
    # Figlio non in famiglia -> 404/403
    other_admin, other_child, other_child_id = register_family(client, "transfer-other@test.local")
    assert client.post("/admin/payments/transfer", headers=auth(admin), json={
        "child_id": other_child_id, "amount_mvc_cents": 10,
    }).status_code in (403, 404)
    # Solo admin
    assert client.post("/admin/payments/transfer", headers=auth(child), json={
        "child_id": child_id, "amount_mvc_cents": 10,
    }).status_code == 403


def test_paypal_topup_webhook_confirmation(client, monkeypatch):
    import app as backend

    admin, child, _ = register_family(client, "paypal@test.local")
    monkeypatch.setenv("PAYPAL_CLIENT_ID", "test-client")
    monkeypatch.setenv("PAYPAL_CLIENT_SECRET", "test-secret")
    monkeypatch.setattr("app._paypal_create_order",
                        lambda topup: ("ORDER-123", "https://www.sandbox.paypal.com/checkoutnow?token=EC-1"))

    r = client.post("/admin/payments/topups", headers=auth(admin), json={
        "amount_eur": 20, "provider": "paypal",
    })
    assert r.status_code == 201, r.text
    topup = r.json()
    assert topup["status"] == "awaiting_payment"
    assert topup["provider_ref"] == "ORDER-123"

    monkeypatch.setattr("app._paypal_capture_order",
                        lambda order_id: {"status": "COMPLETED",
                                          "purchase_units": [{"payments": {"captures": [{"id": "CAP-9"}]}}]})

    payload = {"event_type": "CHECKOUT.ORDER.APPROVED", "resource": {"id": "ORDER-123"}}
    w = client.post("/payments/webhooks/paypal", json=payload)
    assert w.status_code == 200, w.text
    assert w.json()["ok"] is True

    listing = client.get("/admin/payments/topups", headers=auth(admin)).json()
    assert listing[0]["status"] == "confirmed"
    assert listing[0]["provider_ref"] == "CAP-9"
    # 2000 EUR -> 2000 MVC
    w2 = client.get("/admin/payments/wallet", headers=auth(admin)).json()
    assert w2["balance_mvc_cents"] == 2100


def test_paypal_return_page(client):
    r = client.get("/payments/paypal/return", params={"token": "ORDER-123"})
    assert r.status_code == 200
    assert "CHECKOUT.ORDER.COMPLETED" in r.text
