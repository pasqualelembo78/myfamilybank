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




def test_giftcard_redeem_flow(client):
    admin, child, _ = register_family(client, "giftcard@test.local")

    # Crea un buono regalo con codice esplicito
    r = client.post("/admin/commercial/giftcards", headers=auth(admin), json={
        "name": "Buono 10 EUR", "value_cents": 1000, "code": "GIFT-ABC-123",
    })
    assert r.status_code == 200, r.text

    cards = client.get("/gift-cards", headers=auth(admin)).json()
    assert len(cards) == 1
    assert cards[0]["code"] == "GIFT-ABC-123"

    # Il figlio (utente child) può riscattare
    r3 = client.post("/gift-cards/redeem", headers=auth(child), json={"code": "GIFT-ABC-123"})
    assert r3.status_code == 201, r3.text
    out = r3.json()
    assert out["ok"] is True
    assert out["amount_mvc"] == "10.00"

    # Il buono è usato
    cards2 = client.get("/gift-cards", headers=auth(admin)).json()
    assert cards2[0]["active"] is False
    # Riscatto duplicato -> 409
    r4 = client.post("/gift-cards/redeem", headers=auth(child), json={"code": "GIFT-ABC-123"})
    assert r4.status_code == 409
    # Codice inesistente -> 404
    r5 = client.post("/gift-cards/redeem", headers=auth(child), json={"code": "NOPE"})
    assert r5.status_code == 404
    # Admin non può riscattare
    assert client.post("/gift-cards/redeem", headers=auth(admin), json={"code": "GIFT-ABC-123"}).status_code == 400


def test_partner_payment_flow(client):
    admin, child, child_id = register_family(client, "partnerpay@test.local")

    # Crea un negozio convenzionato
    r = client.post("/admin/commercial/partners", headers=auth(admin), json={
        "name": "Bar di Roma", "category": "Caffe",
    })
    assert r.status_code == 200, r.text
    partners = client.get("/admin/commercial/partners", headers=auth(admin)).json()
    partner_id = partners[0]["id"]

    # Il figlio richiede di spendere 50 MVC al negozio
    r2 = client.post("/partner-payments", headers=auth(child), json={
        "partner_id": partner_id, "amount_mvc_cents": 5000,
    })
    assert r2.status_code == 201, r2.text
    out = r2.json()
    assert out["status"] == "pending"
    pid = out["id"]

    listing = client.get("/partner-payments", headers=auth(child)).json()
    assert len(listing) == 1

    # Duplicato -> 409
    r3 = client.post("/partner-payments", headers=auth(child), json={
        "partner_id": partner_id, "amount_mvc_cents": 5000,
    })
    assert r3.status_code == 409

    # Prima ricarichiamo il genitore (100 EUR = 10000 MVC) e lo trasferiamo al figlio
    top = client.post("/admin/payments/topups", headers=auth(admin), json={
        "amount_eur": 100, "provider": "manual_cash",
    })
    assert top.status_code == 201, top.text
    c = client.post(f"/admin/payments/topups/{top.json()['id']}/confirm", headers=auth(admin), json={
        "provider_ref": "RICEVUTA",
    })
    assert c.status_code == 200, c.text
    t = client.post("/admin/payments/transfer", headers=auth(admin), json={
        "child_id": child_id, "amount_mvc_cents": 10000,
    })
    assert t.status_code == 201, t.text
    w = client.get("/wallets", headers=auth(child)).json()
    assert w[0]["balance_cents"] == 10000  # 100 MVC = 10000 centesimi

    # Admin approva
    a = client.post(f"/admin/partner-payments/{pid}/approve", headers=auth(admin))
    assert a.status_code == 200, a.text
    assert a.json()["status"] == "approved"
    # Il wallet del figlio ora ha 50 MVC
    w2 = client.get("/wallets", headers=auth(child)).json()
    assert w2[0]["balance_cents"] == 5000

    # Secondo pagamento di 60 MVC → saldo insufficiente → 400
    r4 = client.post("/partner-payments", headers=auth(child), json={
        "partner_id": partner_id, "amount_mvc_cents": 6000,
    })
    assert r4.status_code == 201
    a2 = client.post(f"/admin/partner-payments/{r4.json()['id']}/approve", headers=auth(admin))
    assert a2.status_code == 400

    # Reject il pagamento di 6000 MVC (saldo insufficiente per l'approvazione)
    rej = client.post(f"/admin/partner-payments/{r4.json()['id']}/reject", headers=auth(admin))
    assert rej.status_code == 200, rej.text

    # Reject path
    r5 = client.post("/partner-payments", headers=auth(child), json={
        "partner_id": partner_id, "amount_mvc_cents": 1000,
    })
    assert r5.status_code == 201, r5.text
    pid2 = r5.json()["id"]
    a3 = client.post(f"/admin/partner-payments/{pid2}/reject", headers=auth(admin))
    assert a3.status_code == 200
    assert a3.json()["status"] == "rejected"


def test_partners_list(client):
    admin, child, _ = register_family(client, "partners-list@test.local")
    r = client.post("/admin/commercial/partners", headers=auth(admin), json={"name": "Bar di Roma"})
    assert r.status_code == 200, r.text
    lst = client.get("/partners", headers=auth(child)).json()
    assert len(lst) == 1 and lst[0]["name"] == "Bar di Roma"


def test_virtual_grant_creates_budget_without_real_payment(client):
    admin, child, _ = register_family(client, "grant@test.local")
    r = client.post("/admin/payments/grant", headers=auth(admin), json={
        "amount_mvc_cents": 2500,
        "reason": "Paghetta virtuale",
        "idempotency_key": "g1",
    })
    assert r.status_code == 201, r.text
    body = r.json()
    assert body["ok"] is True
    assert body["grant"]["virtual"] is True
    assert body["grant"]["amount_mvc_cents"] == 2500

    w = client.get("/admin/payments/wallet", headers=auth(admin)).json()
    # initial 100 + 2500
    assert w["balance_mvc_cents"] == 2600

    # idempotent
    r2 = client.post("/admin/payments/grant", headers=auth(admin), json={
        "amount_mvc_cents": 2500,
        "reason": "Paghetta virtuale",
        "idempotency_key": "g1",
    })
    assert r2.status_code == 201
    assert r2.json()["already"] is True
    w2 = client.get("/admin/payments/wallet", headers=auth(admin)).json()
    assert w2["balance_mvc_cents"] == 2600

    grants = client.get("/admin/payments/grants", headers=auth(admin)).json()
    assert len(grants) == 1
    assert grants[0]["reason"] == "Paghetta virtuale"


def test_external_payment_record_is_manual_and_does_not_move_mvc(client):
    admin, child, child_id = register_family(client, "external@test.local")
    before_admin = client.get("/admin/payments/wallet", headers=auth(admin)).json()["balance_mvc_cents"]
    before_child = client.get("/wallets", headers=auth(child)).json()[0]["balance_cents"]

    r = client.post("/admin/payments/external-records", headers=auth(admin), json={
        "child_id": child_id,
        "amount_eur_cents": 1500,
        "payer_label": "genitore@example.com",
        "recipient_label": "figlio@example.com",
        "reference": "PP-123",
        "note": "Regalo compleanno",
        "idempotency_key": "ext1",
    })
    assert r.status_code == 201, r.text
    body = r.json()
    rec = body["record"]
    assert rec["status"] == "declared_unverified"
    assert rec["verified"] is False
    assert rec["unverified"] is True
    assert rec["amount_eur_cents"] == 1500
    assert rec["mvc_equivalent_cents"] == 1500  # default rate 100

    # no MVC movement
    after_admin = client.get("/admin/payments/wallet", headers=auth(admin)).json()["balance_mvc_cents"]
    after_child = client.get("/wallets", headers=auth(child)).json()[0]["balance_cents"]
    assert after_admin == before_admin
    assert after_child == before_child

    # idempotent
    r2 = client.post("/admin/payments/external-records", headers=auth(admin), json={
        "child_id": child_id,
        "amount_eur_cents": 1500,
        "idempotency_key": "ext1",
    })
    assert r2.status_code == 201
    assert r2.json()["already"] is True

    # kid can list own records
    kid_list = client.get("/payments/external-records", headers=auth(child)).json()
    assert len(kid_list) == 1
    assert kid_list[0]["reference"] == "PP-123"

    admin_list = client.get("/admin/payments/external-records", headers=auth(admin)).json()
    assert len(admin_list) == 1
