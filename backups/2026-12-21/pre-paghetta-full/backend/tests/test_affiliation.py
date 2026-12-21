"""Test del sistema di affiliazione."""
from conftest import auth
import datetime as dt


def make_family(client, email, child_username=None):
    payload = {"family_name": "F", "admin_name": "A", "email": email,
               "password": "Password123"}
    if child_username:
        payload.update({"child_name": "Figlio0", "child_username": child_username,
                         "child_pin": "4321"})
    r = client.post("/auth/register", json=payload)
    assert r.status_code == 200, r.text
    return r.json()


def child_code(client, token, child_username):
    r = client.post("/auth/login", headers=auth(token), json={
        "identifier": child_username, "secret": "4321"})
    assert r.status_code == 200, r.text
    r = client.get("/affiliation", headers=auth(r.json()["token"]))
    assert r.status_code == 200, r.text
    return r.json()["code"]


def test_code_generated_and_unique(client):
    r1 = client.post("/auth/register", json={
        "family_name": "F1", "admin_name": "A", "email": "a1@test.local",
        "password": "Password123"})
    assert r1.status_code == 200, r1.text
    r = client.get("/affiliation", headers=auth(r1.json()["token"]))
    code1 = r.json()["code"]
    assert code1 and code1.startswith("MFB-")
    r2 = client.post("/auth/register", json={
        "family_name": "F2", "admin_name": "B", "email": "a2@test.local",
        "password": "Password123"})
    r = client.get("/affiliation", headers=auth(r2.json()["token"]))
    code2 = r.json()["code"]
    assert code1 != code2


def test_invalid_code_rejected(client):
    r = client.post("/auth/register", json={
        "family_name": "F", "admin_name": "A", "email": "z1@test.local",
        "password": "Password123", "invite_code": "MFB-XXXX"})
    assert r.status_code == 400, r.text


def test_duplicate_code_rejected(client):
    r = make_family(client, "d0@test.local", child_username="fig_d0")
    token0 = r["token"]
    code = child_code(client, token0, "fig_d0")
    r = client.post("/auth/register", headers=auth(token0), json={
        "family_name": "F1", "admin_name": "Gen", "email": "d1@test.local",
        "password": "Password123", "invite_code": code})
    assert r.status_code == 200, r.text
    r = client.post("/auth/register", headers=auth(token0), json={
        "family_name": "F2", "admin_name": "Gen2", "email": "d2@test.local",
        "password": "Password123", "invite_code": code})
    assert r.status_code == 409, r.text


def test_registration_without_code_ok(client):
    r = make_family(client, "n1@test.local", child_username="fig_n1")
    ra = client.get("/affiliation/admin", headers=auth(r["token"]))
    assert ra.status_code == 200
    assert ra.json()["total_distributed_mvc"] == 0


def test_affiliation_credits_20_and_10(client):
    r = make_family(client, "c0@test.local", child_username="fig_c0")
    token0 = r["token"]
    code = child_code(client, token0, "fig_c0")
    r = client.post("/auth/register", headers=auth(token0), json={
        "family_name": "F1", "admin_name": "Gen", "email": "c1@test.local",
        "password": "Password123", "child_name": "Figlio", "child_username": "fig_c1",
        "child_pin": "4321", "invite_code": code})
    assert r.status_code == 200, r.text
    ra = client.get("/affiliation/admin", headers=auth(token0))
    assert ra.status_code == 200, ra.text
    ops = ra.json()["operations"]
    assert len(ops) == 2, ops
    total = sum(o["amount_cents"] for o in ops)
    assert total == 30 * 100, total
    reasons = sorted(o["reason"] for o in ops)
    assert "Bonus affiliazione" in reasons and "Bonus benvenuto" in reasons


def test_self_affiliation_rejected(client):
    r = make_family(client, "s0@test.local", child_username="fig_s0")
    token0 = r["token"]
    code = child_code(client, token0, "fig_s0")
    # registrazione con lo stesso codice ma email uguale all'admin → 409 email
    r = client.post("/auth/register", headers=auth(token0), json={
        "family_name": "F1", "admin_name": "Gen", "email": "s0@test.local",
        "password": "Password123", "invite_code": code})
    assert r.status_code == 409, r.text
