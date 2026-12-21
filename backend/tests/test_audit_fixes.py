"""Verifiche degli audit: isolamento famiglia e permessi sui dispositivi."""
from conftest import auth, register_family





def test_admin_can_sync_installed_apps(client):
    # Dopo l'audit il sync è un merge ed è disponibile anche per l'admin:
    # l'admin può inviare l'elenco delle proprie app del telefono, che vengono
    # aggiunte senza togliere quelle già presenti.
    admin, child_token, child_id = register_family(client, "wb-sync-admin@test.local")
    r = client.post("/wb/installed/sync", headers=auth(admin),
                    json={"child_id": child_id, "packages": ["com.x"]})
    assert r.status_code == 200, r.text
    assert r.json()["added"] == 1
    listed = client.get(f"/admin/wb/installed?child_id={child_id}", headers=auth(admin)).json()
    assert [a["package_name"] for a in listed] == ["com.x"]


def test_sync_installed_is_merge(client):
    admin, child_token, child_id = register_family(client, "wb-sync-merge@test.local")
    r = client.post("/wb/installed", headers=auth(child_token),
                    json={"child_id": child_id, "packages": ["com.a"]})
    assert r.status_code == 200, r.text
    # Sincronizzazione successiva: aggiunge solo le app nuove.
    r = client.post("/wb/installed/sync", headers=auth(admin),
                    json={"child_id": child_id, "packages": ["com.b"]})
    assert r.status_code == 200, r.text
    assert r.json()["added"] == 1
    listed = client.get(f"/admin/wb/installed?child_id={child_id}", headers=auth(admin)).json()
    assert sorted(a["package_name"] for a in listed) == ["com.a", "com.b"]
    # Una seconda sync con lo stesso elenco non toglie nulla.
    r = client.post("/wb/installed/sync", headers=auth(admin),
                    json={"child_id": child_id, "packages": ["com.b"]})
    assert r.status_code == 200, r.text
    assert r.json()["added"] == 0
    listed = client.get(f"/admin/wb/installed?child_id={child_id}", headers=auth(admin)).json()
    assert sorted(a["package_name"] for a in listed) == ["com.a", "com.b"]


def test_cross_family_delete_endpoints_are_blocked(client):
    admin_a, child_token_a, child_id_a = register_family(client, "wb-famA@test.local")
    admin_b, _, child_id_b = register_family(client, "wb-famB@test.local")

    r = client.post("/admin/wb/app-limits", headers=auth(admin_a), json={
        "child_id": child_id_a, "package_name": "com.a", "limit_minutes": 5})
    assert r.status_code == 200, r.text
    limit_id = client.get("/admin/wb/app-limits", headers=auth(admin_a)).json()[0]["id"]
    r = client.delete(f"/admin/wb/app-limits/{limit_id}", headers=auth(admin_b))
    assert r.status_code == 404, r.text

    r = client.post("/admin/wb/time-blocks", headers=auth(admin_a), json={
        "child_id": child_id_a, "start_minute": 540, "end_minute": 1020, "mode": "study"})
    assert r.status_code == 200, r.text
    block_id = client.get("/admin/wb/time-blocks", headers=auth(admin_a)).json()[0]["id"]
    r = client.delete(f"/admin/wb/time-blocks/{block_id}", headers=auth(admin_b))
    assert r.status_code == 404, r.text

    r = client.post("/admin/wb/device-blocks", headers=auth(admin_a), json={
        "child_id": child_id_a, "start": "2030-01-01T00:00:00Z",
        "end": "2030-01-01T23:59:59Z"})
    assert r.status_code == 200, r.text
    db_id = client.get("/admin/wb/device-blocks", headers=auth(admin_a)).json()[0]["id"]
    r = client.delete(f"/admin/wb/device-blocks/{db_id}", headers=auth(admin_b))
    assert r.status_code == 404, r.text

    r = client.post("/admin/wb/remote-blocks", headers=auth(admin_a), json={
        "child_id": child_id_a, "action": "block", "package_name": "com.x"})
    assert r.status_code == 200, r.text
    rb_id = client.get("/admin/wb/remote-blocks", headers=auth(admin_a)).json()[0]["id"]
    r = client.delete(f"/admin/wb/remote-blocks/{rb_id}", headers=auth(admin_b))
    assert r.status_code == 404, r.text

    # Eccezione di fascia: crea nel family A, la rimuove con token del family B.
    client.post("/admin/wb/time-blocks", headers=auth(admin_a), json={
        "child_id": child_id_a, "start_minute": 540, "end_minute": 1020, "mode": "study"})
    client.post("/admin/wb/time-blocks/1/exceptions", headers=auth(admin_a), json={
        "child_id": child_id_a, "package_name": "com.phone"})
    from sqlalchemy import select as sa_select
    from app import SessionLocal, BlockException
    with SessionLocal() as s:
        row = s.execute(sa_select(BlockException).where(
            BlockException.package_name == "com.phone")).scalar_one()
        exc_id = row.id
    r = client.delete(f"/admin/wb/time-blocks/1/exceptions/{exc_id}",
                       headers=auth(admin_b))
    assert r.status_code == 404, r.text


def test_remote_block_blocking_sends_notification_to_child(client, monkeypatch):
    admin, child_token, child_id = register_family(client, "wb-remote-push@test.local")
    captured = []

    def capture(db, user_id, title, body, data=None):
        captured.append((user_id, title, body, data))

    monkeypatch.setattr("app.push_to_user", capture)
    r = client.post("/admin/wb/remote-blocks", headers=auth(admin), json={
        "child_id": child_id, "action": "block", "package_name": "com.example.game"})
    assert r.status_code == 200, r.text
    assert captured, "il blocco remoto attivo deve avvisare il figlio"
    assert "com.example.game" in captured[-1][2]
    assert captured[-1][3]["kind"] == "wb_block"
    assert captured[-1][3]["call_status"] == "block"
