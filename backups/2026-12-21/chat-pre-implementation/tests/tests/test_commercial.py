from conftest import auth, register_family


def test_campaign_sponsor_product_coupon_plan_stats(client):
    admin, child_token, child_id = register_family(client, "comm-admin@test.local")
    r = client.post("/admin/commercial/campaigns", headers=auth(admin), json={"name": "Camp 1", "description": "d", "commission_percent": 20})
    assert r.status_code == 200, r.text
    r = client.post("/admin/commercial/sponsors", headers=auth(admin), json={"name": "Sponsor A", "contact": "x"})
    assert r.status_code == 200, r.text
    r = client.post("/admin/commercial/campaigns/1/sponsors", headers=auth(admin), json={"sponsor_id": 1})
    assert r.status_code == 200, r.text
    r = client.post("/admin/commercial/products", headers=auth(admin), json={"name": "Prod 1", "description": "d", "category": "cat", "price_cents": 500})
    assert r.status_code == 200, r.text
    r = client.post("/admin/commercial/coupons", headers=auth(admin), json={"code": "SCONTO10", "discount_percent": 10})
    assert r.status_code == 200, r.text
    r = client.post("/admin/commercial/plans", headers=auth(admin), json={"name": "Basic", "price_cents": 499, "interval": "monthly", "features": ["Funz 1"]})
    assert r.status_code == 200, r.text
    r = client.post("/admin/commercial/plans/1/features", headers=auth(admin), json={"name": "Funz 2"})
    assert r.status_code == 200, r.text
    r = client.post("/admin/commercial/giftcards", headers=auth(admin), json={"name": "GC1", "provider": "Amazon", "value_cents": 1000})
    assert r.status_code == 200, r.text
    r = client.post("/admin/commercial/partners", headers=auth(admin), json={"name": "Partner X", "category": "cat"})
    assert r.status_code == 200, r.text
    r = client.post("/admin/commercial/placements", headers=auth(admin), json={"position": "banner", "rule": {"context": "home"}})
    assert r.status_code == 200, r.text
    lst = client.get("/admin/commercial/products", headers=auth(admin)).json()
    assert lst[0]["name"] == "Prod 1"
    plans = client.get("/commercial/plans", headers=auth(child_token)).json()
    assert plans[0]["features"] == ["Funz 1", "Funz 2"]
    coupons = client.get("/commercial/coupons", headers=auth(child_token)).json()
    assert coupons[0]["code"] == "SCONTO10"


def test_subscription_verify_and_premium_status(client):
    admin, child_token, child_id = register_family(client, "comm-sub@test.local")
    r = client.post("/admin/commercial/plans", headers=auth(admin), json={"name": "Mensile", "price_cents": 499, "interval": "monthly"})
    assert r.status_code == 200, r.text
    r = client.post("/admin/commercial/subscriptions/verify", headers=auth(admin), json={
        "child_id": child_id, "product_id": 1, "purchase_token": "tok-123"})
    assert r.status_code == 200, r.text
    state = client.get("/family/premium", headers=auth(child_token)).json()
    assert state["active"] is True
    assert state["plan"]["name"] == "Mensile"
    plans = client.get("/commercial/plans", headers=auth(child_token)).json()
    assert plans[0]["name"] == "Mensile"


def test_ad_events_and_stats(client):
    admin, child_token, child_id = register_family(client, "comm-ads@test.local")
    client.post("/admin/commercial/campaigns", headers=auth(admin), json={"name": "C1", "commission_percent": 10})
    r = client.post("/admin/commercial/placements", headers=auth(admin), json={"position": "rewarded", "campaign_id": 1})
    assert r.status_code == 200, r.text
    pl = client.get("/admin/commercial/placements", headers=auth(admin)).json()
    placement_id = pl[0]["id"]
    for t, v in [("impression", 0), ("click", 0), ("conversion", 1000)]:
        r = client.post("/ad/events", headers=auth(child_token), json={
            "placement_id": placement_id, "type": t, "value_cents": v})
        assert r.status_code == 200, r.text
    st = client.get("/admin/commercial/stats", headers=auth(admin)).json()
    assert st["conversions"] == 1 and st["revenue_cents"] == 1000
    assert st["commission_cents"] == 100  # 10% di 1000
    assert st["impressions"] == 1 and st["clicks"] == 1
