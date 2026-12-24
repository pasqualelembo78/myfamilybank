import os
import sys
from pathlib import Path

BACKEND_DIR = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(BACKEND_DIR))

TEST_ROOT = Path("/tmp/mfb_backend_tests")
TEST_ROOT.mkdir(parents=True, exist_ok=True)
TEST_DB = TEST_ROOT / "test.db"
if TEST_DB.exists():
    TEST_DB.unlink()
TURN_SECRET_FILE = TEST_ROOT / "turn_secret"
TURN_SECRET_FILE.write_text("test-turn-secret")

os.environ["APP_ENV"] = "dev"
os.environ["DATABASE_URL"] = f"sqlite:///{TEST_DB}"
os.environ["JWT_SECRET"] = "test-jwt-secret-at-least-24-chars"
os.environ["PUBLIC_API_BASE"] = "http://testserver/api"
os.environ["TURN_SECRET_FILE"] = str(TURN_SECRET_FILE)
os.environ["TURN_URLS"] = "turn:turn.example.test:3478,turns:turn.example.test:5349"
os.environ["TURN_TTL_SECONDS"] = "3600"
os.environ["FCM_SERVICE_ACCOUNT_JSON"] = ""
os.environ["FCM_PROJECT_ID"] = ""
os.environ["FCM_SERVER_KEY"] = ""
os.environ["MEDIA_ENGINE"] = "livekit"
os.environ["LIVEKIT_API_KEY"] = "APItestkey123"
os.environ["LIVEKIT_API_SECRET"] = "test-livekit-secret-32-chars-minimum!"
os.environ["LIVEKIT_PUBLIC_URL"] = "wss://www.myfamilybank.it/livekit"
os.environ["LIVEKIT_ADMIN_URL"] = "http://127.0.0.1:1"

import pytest
from fastapi.testclient import TestClient

import app as backend


@pytest.fixture(scope="session")
def client():
    with TestClient(backend.app) as c:
        yield c


@pytest.fixture(autouse=True)
def fresh_db():
    backend.Base.metadata.drop_all(backend.engine)
    backend.Base.metadata.create_all(backend.engine)
    backend._fcm_access_cache["token"] = ""
    backend._fcm_access_cache["expires"] = 0


def auth(token):
    return {"Authorization": f"Bearer {token}"}


def register_family(client, email="admin@test.local", child_username=None):
    username = child_username or "figlio" + str(abs(hash(email)) % 100000)
    r = client.post("/auth/register", json={
        "family_name": "Famiglia Test",
        "admin_name": "Genitore",
        "email": email,
        "password": "Password123",
        "pin": "1234",
        "child_name": "Figlio",
        "child_username": username,
        "child_pin": "4321",
    })
    assert r.status_code == 200, r.text
    data = r.json()
    child = client.post("/auth/login", json={
        "identifier": data["user"]["username"] or "",
        "secret": "4321",
    })
    if child.status_code != 200:
        child = client.post("/auth/login", json={
            "identifier": username,
            "secret": "4321",
        })
    assert child.status_code == 200, child.text
    return data["token"], child.json()["token"], data["child_id"]
