import base64
import hashlib
import hmac
import json
import os
import secrets
import threading
import time
import urllib.parse
import urllib.request
from datetime import datetime, timedelta
from decimal import Decimal, ROUND_HALF_UP
from pathlib import Path

import jwt
from fastapi import Depends, FastAPI, File, Form, Header, HTTPException, Request, UploadFile
from fastapi.responses import FileResponse, JSONResponse
from passlib.context import CryptContext
from pydantic import BaseModel
from sqlalchemy import (
    BigInteger, Boolean, Column, DateTime, ForeignKey, Index, Integer, String, Text,
    UniqueConstraint, create_engine, func, select,
)
from sqlalchemy.exc import IntegrityError
from sqlalchemy.orm import Session, declarative_base, sessionmaker

BASE = Path(__file__).resolve().parent


def load_env():
    path = BASE / ".env"
    if not path.exists():
        return
    for line in path.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        k, v = line.split("=", 1)
        os.environ.setdefault(k.strip(), v.strip())


load_env()

DATABASE_URL = os.environ.get(
    "DATABASE_URL", "postgresql+psycopg2://myfamilybank@localhost:5432/myfamilybank"
)
JWT_SECRET = os.environ.get("JWT_SECRET", "")
JWT_TTL_MIN = int(os.environ.get("JWT_TTL_MIN", "43200"))
PUBLIC_API_BASE = os.environ.get("PUBLIC_API_BASE", "https://mail.mevacoin.com/myfamilybank/api")
APP_ENV = os.environ.get("APP_ENV", "production").lower()
if not JWT_SECRET or JWT_SECRET == "change-me" or (APP_ENV != "dev" and len(JWT_SECRET) < 24):
    raise RuntimeError("JWT_SECRET mancante o insicuro. Imposta JWT_SECRET in backend/.env")
PHOTO_DIR = BASE / "data" / "photos"
PHOTO_DIR.mkdir(parents=True, exist_ok=True)

engine = create_engine(DATABASE_URL, pool_pre_ping=True, future=True)
SessionLocal = sessionmaker(bind=engine, autoflush=False, expire_on_commit=False, future=True)
Base = declarative_base()
pwd_context = CryptContext(schemes=["bcrypt"], deprecated="auto")

app = FastAPI(title="MyFamilyBank API", version="2.0")


# ───────────────────────── Modelli ─────────────────────────

class Family(Base):
    __tablename__ = "families"
    id = Column(Integer, primary_key=True)
    name = Column(String(120), nullable=False)
    settings_json = Column(Text, default="{}", nullable=False)
    created_at = Column(DateTime, default=datetime.utcnow, nullable=False)


class User(Base):
    __tablename__ = "users"
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    role = Column(String(16), nullable=False)
    name = Column(String(120), nullable=False)
    email = Column(String(200), unique=True, nullable=True)
    username = Column(String(120), unique=True, nullable=True)
    password_hash = Column(Text, nullable=True)
    pin_hash = Column(Text, nullable=True)
    active = Column(Boolean, default=True, nullable=False)
    created_at = Column(DateTime, default=datetime.utcnow, nullable=False)


class Child(Base):
    __tablename__ = "children"
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    user_id = Column(Integer, ForeignKey("users.id", ondelete="SET NULL"), nullable=True)
    name = Column(String(120), nullable=False)
    avatar = Column(String(40), default="👦", nullable=False)
    created_at = Column(DateTime, default=datetime.utcnow, nullable=False)


class Wallet(Base):
    __tablename__ = "wallets"
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    child_id = Column(Integer, ForeignKey("children.id", ondelete="CASCADE"), nullable=False, unique=True)
    withholding_cents = Column(Integer, default=0, nullable=False)
    created_at = Column(DateTime, default=datetime.utcnow, nullable=False)


class LedgerEntry(Base):
    __tablename__ = "transactions"
    __table_args__ = (
        UniqueConstraint("idempotency_key", name="uq_transaction_idempotency"),
        Index("ix_tx_family_child", "family_id", "child_id"),
    )
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    wallet_id = Column(Integer, ForeignKey("wallets.id", ondelete="CASCADE"), nullable=False)
    child_id = Column(Integer, ForeignKey("children.id", ondelete="CASCADE"), nullable=False)
    amount_cents = Column(BigInteger, nullable=False)
    kind = Column(String(32), nullable=False)
    reason = Column(String(300), nullable=False)
    actor_id = Column(Integer, ForeignKey("users.id", ondelete="SET NULL"), nullable=True)
    ref_type = Column(String(32), nullable=True)
    ref_id = Column(Integer, nullable=True)
    idempotency_key = Column(String(120), nullable=True)
    created_at = Column(DateTime, default=datetime.utcnow, nullable=False)


class Activity(Base):
    __tablename__ = "activities"
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    name = Column(String(160), nullable=False)
    description = Column(Text, default="", nullable=False)
    reward_cents = Column(Integer, nullable=False)
    frequency = Column(String(24), default="giornaliera", nullable=False)
    due_date = Column(String(10), nullable=True)
    verification = Column(String(24), default="foto_facoltativa", nullable=False)  # nessuna|foto_facoltativa|foto_obbligatoria|videochiamata|manuale
    active = Column(Boolean, default=True, nullable=False)
    created_by = Column(Integer, ForeignKey("users.id", ondelete="SET NULL"), nullable=True)
    created_at = Column(DateTime, default=datetime.utcnow, nullable=False)


class ActivityAssignment(Base):
    __tablename__ = "activity_assignments"
    __table_args__ = (UniqueConstraint("activity_id", "child_id", name="uq_assignment"),)
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    activity_id = Column(Integer, ForeignKey("activities.id", ondelete="CASCADE"), nullable=False)
    child_id = Column(Integer, ForeignKey("children.id", ondelete="CASCADE"), nullable=False)


class Submission(Base):
    __tablename__ = "submissions"
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    activity_id = Column(Integer, ForeignKey("activities.id", ondelete="CASCADE"), nullable=False)
    child_id = Column(Integer, ForeignKey("children.id", ondelete="CASCADE"), nullable=False)
    day_key = Column(String(10), nullable=False)
    note = Column(Text, default="", nullable=False)
    photo_path = Column(String(300), nullable=True)
    proof_type = Column(String(16), default="none", nullable=False)  # none|photo|audio|video
    proof_path = Column(String(300), nullable=True)
    status = Column(String(16), default="pending", nullable=False)  # pending|approved|rejected|proof_requested
    created_at = Column(DateTime, default=datetime.utcnow, nullable=False)
    reviewed_at = Column(DateTime, nullable=True)
    reviewed_by = Column(Integer, ForeignKey("users.id", ondelete="SET NULL"), nullable=True)


class Reward(Base):
    __tablename__ = "rewards"
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    name = Column(String(160), nullable=False)
    description = Column(Text, default="", nullable=False)
    price_cents = Column(Integer, nullable=False)
    available = Column(Integer, default=1, nullable=False)
    allowed_child_id = Column(Integer, ForeignKey("children.id", ondelete="SET NULL"), nullable=True)
    image_path = Column(String(300), nullable=True)
    active = Column(Boolean, default=True, nullable=False)


class Redemption(Base):
    __tablename__ = "redemptions"
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    reward_id = Column(Integer, ForeignKey("rewards.id", ondelete="CASCADE"), nullable=False)
    child_id = Column(Integer, ForeignKey("children.id", ondelete="CASCADE"), nullable=False)
    status = Column(String(16), default="pending", nullable=False)
    requested_at = Column(DateTime, default=datetime.utcnow, nullable=False)
    reviewed_at = Column(DateTime, nullable=True)
    reviewed_by = Column(Integer, ForeignKey("users.id", ondelete="SET NULL"), nullable=True)


class SavingsGoal(Base):
    __tablename__ = "savings_goals"
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    child_id = Column(Integer, ForeignKey("children.id", ondelete="CASCADE"), nullable=False)
    name = Column(String(160), nullable=False)
    target_cents = Column(Integer, nullable=False)
    created_at = Column(DateTime, default=datetime.utcnow, nullable=False)


class Notification(Base):
    __tablename__ = "notifications"
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    user_id = Column(Integer, ForeignKey("users.id", ondelete="CASCADE"), nullable=False)
    sender_id = Column(Integer, ForeignKey("users.id", ondelete="SET NULL"), nullable=True)
    kind = Column(String(32), default="info", nullable=False)
    title = Column(String(160), nullable=False)
    body = Column(Text, default="", nullable=False)
    read = Column(Boolean, default=False, nullable=False)
    created_at = Column(DateTime, default=datetime.utcnow, nullable=False)
    expires_at = Column(DateTime, nullable=True)


class DeviceToken(Base):
    __tablename__ = "device_tokens"
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    user_id = Column(Integer, ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True)
    token = Column(Text, nullable=False, unique=True)
    platform = Column(String(20), default="android", nullable=False)
    updated_at = Column(DateTime, default=datetime.utcnow, nullable=False)


class AuditLog(Base):
    __tablename__ = "audit_logs"
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, nullable=False, index=True)
    actor_id = Column(Integer, nullable=True)
    action = Column(String(80), nullable=False)
    target = Column(String(160), default="", nullable=False)
    detail = Column(Text, default="{}", nullable=False)
    created_at = Column(DateTime, default=datetime.utcnow, nullable=False)


class Device(Base):
    __tablename__ = "devices"
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    child_id = Column(Integer, ForeignKey("children.id", ondelete="CASCADE"), nullable=False, index=True)
    name = Column(String(120), default="Dispositivo", nullable=False)
    platform = Column(String(20), default="android", nullable=False)
    last_seen = Column(DateTime, default=datetime.utcnow, nullable=False)
    status = Column(String(24), default="active", nullable=False)


class LocationPing(Base):
    __tablename__ = "location_pings"
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    child_id = Column(Integer, ForeignKey("children.id", ondelete="CASCADE"), nullable=False, index=True)
    lat = Column(String(32), nullable=False)
    lon = Column(String(32), nullable=False)
    accuracy = Column(String(32), nullable=True)
    created_at = Column(DateTime, default=datetime.utcnow, nullable=False)


class UsageStat(Base):
    __tablename__ = "usage_stats"
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    child_id = Column(Integer, ForeignKey("children.id", ondelete="CASCADE"), nullable=False, index=True)
    day = Column(String(10), nullable=False)
    package_name = Column(String(200), nullable=False)
    minutes = Column(Integer, default=0, nullable=False)
    updated_at = Column(DateTime, default=datetime.utcnow, nullable=False)


class DeviceRule(Base):
    __tablename__ = "device_rules"
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    child_id = Column(Integer, ForeignKey("children.id", ondelete="CASCADE"), nullable=False, index=True)
    daily_limit_minutes = Column(Integer, default=0, nullable=False)
    bedtime_start = Column(String(5), nullable=True)
    bedtime_end = Column(String(5), nullable=True)
    notes = Column(Text, default="", nullable=False)


class CallSession(Base):
    __tablename__ = "call_sessions"
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    child_id = Column(Integer, ForeignKey("children.id", ondelete="CASCADE"), nullable=False, index=True)
    requested_by = Column(Integer, ForeignKey("users.id", ondelete="SET NULL"), nullable=True)
    type = Column(String(16), nullable=False)  # audio|video
    reason = Column(String(300), default="", nullable=False)
    status = Column(String(16), default="pending", nullable=False)  # pending|accepted|rejected|cancelled|ended|expired
    created_at = Column(DateTime, default=datetime.utcnow, nullable=False)
    expires_at = Column(DateTime, nullable=False)
    accepted_at = Column(DateTime, nullable=True)
    ended_at = Column(DateTime, nullable=True)
    ended_by = Column(Integer, nullable=True)
    max_seconds = Column(Integer, default=300, nullable=False)
    consent_at = Column(DateTime, nullable=True)


class CallSignal(Base):
    __tablename__ = "call_signals"
    id = Column(Integer, primary_key=True)
    call_id = Column(Integer, ForeignKey("call_sessions.id", ondelete="CASCADE"), nullable=False, index=True)
    family_id = Column(Integer, nullable=False, index=True)
    sender_role = Column(String(16), nullable=False)
    kind = Column(String(32), nullable=False)  # offer|answer|ice|hangup|ready
    payload = Column(Text, default="", nullable=False)
    created_at = Column(DateTime, default=datetime.utcnow, nullable=False)


Base.metadata.create_all(engine)


def _migrate():
    # lightweight migrations for existing installs
    stmts = [
        "ALTER TABLE submissions ADD COLUMN IF NOT EXISTS proof_type VARCHAR(16) NOT NULL DEFAULT 'none'",
        "ALTER TABLE submissions ADD COLUMN IF NOT EXISTS proof_path VARCHAR(300)",
        "ALTER TABLE submissions ALTER COLUMN status TYPE VARCHAR(24)",
        "ALTER TABLE notifications ADD COLUMN IF NOT EXISTS expires_at TIMESTAMP NULL",
        "ALTER TABLE notifications ADD COLUMN IF NOT EXISTS kind VARCHAR(32) NOT NULL DEFAULT 'info'",
        "ALTER TABLE notifications ADD COLUMN IF NOT EXISTS sender_id INTEGER NULL",
        "ALTER TABLE device_tokens ADD COLUMN IF NOT EXISTS platform VARCHAR(20) NOT NULL DEFAULT 'android'",
        "ALTER TABLE device_tokens ADD COLUMN IF NOT EXISTS updated_at TIMESTAMP NOT NULL DEFAULT NOW()",
    ]
    with engine.begin() as conn:
        for stmt in stmts:
            try:
                conn.exec_driver_sql(stmt)
            except Exception:
                pass

_migrate()


# ───────────────────────── Helper ─────────────────────────

class Auth:
    def __init__(self, user_id: int, family_id: int, role: str, name: str):
        self.user_id = user_id
        self.family_id = family_id
        self.role = role
        self.name = name

    @property
    def is_admin(self) -> bool:
        return self.role == "admin"


def get_db():
    db = SessionLocal()
    try:
        yield db
    finally:
        db.close()


def current_auth(authorization: str | None = Header(default=None)) -> Auth:
    if not authorization or not authorization.lower().startswith("bearer "):
        raise HTTPException(401, "Token mancante")
    try:
        payload = jwt.decode(authorization.split(" ", 1)[1], JWT_SECRET, algorithms=["HS256"])
        return Auth(
            int(payload["sub"]), int(payload["fam"]), payload["role"], payload.get("name", "")
        )
    except Exception:
        raise HTTPException(401, "Token non valido o scaduto")


def admin_only(auth: Auth = Depends(current_auth)) -> Auth:
    if not auth.is_admin:
        raise HTTPException(403, "Operazione riservata agli amministratori")
    return auth


def cents(value: float | int | str) -> int:
    return int((Decimal(str(value)) * 100).quantize(Decimal("1"), rounding=ROUND_HALF_UP))


def euro(c: int) -> str:
    return f"{c / 100:.2f}"


def hash_secret(value: str) -> str:
    return pwd_context.hash(value)


def verify_secret(value: str, hashed: str | None) -> bool:
    if not hashed:
        return False
    try:
        return pwd_context.verify(value, hashed)
    except Exception:
        return False


def token_for(user: User) -> str:
    payload = {
        "sub": str(user.id),
        "fam": user.family_id,
        "role": user.role,
        "name": user.name,
        "iat": int(time.time()),
        "exp": int(time.time()) + JWT_TTL_MIN * 60,
    }
    return jwt.encode(payload, JWT_SECRET, algorithm="HS256")


def user_payload(user: User, child_id: int | None = None) -> dict:
    return {
        "id": user.id,
        "name": user.name,
        "role": user.role,
        "family_id": user.family_id,
        "child_id": child_id,
        "username": user.username,
        "email": user.email,
    }


def child_in_family(db: Session, family_id: int, child_id: int) -> Child:
    child = db.execute(
        select(Child).where(Child.id == child_id, Child.family_id == family_id)
    ).scalar_one_or_none()
    if child is None:
        raise HTTPException(404, "Figlio non trovato")
    return child


def wallet_for(db: Session, family_id: int, child_id: int, lock: bool = False) -> Wallet:
    stmt = select(Wallet).where(Wallet.family_id == family_id, Wallet.child_id == child_id)
    if lock:
        stmt = stmt.with_for_update()
    wallet = db.execute(stmt).scalar_one_or_none()
    if wallet is None:
        raise HTTPException(404, "Portafoglio non trovato")
    return wallet


def balance_of(db: Session, wallet_id: int) -> int:
    return int(
        db.execute(
            select(func.coalesce(func.sum(LedgerEntry.amount_cents), 0)).where(
                LedgerEntry.wallet_id == wallet_id
            )
        ).scalar_one()
    )


def add_ledger(
    db: Session, auth: Auth, wallet: Wallet, child_id: int, amount: int,
    kind: str, reason: str, ref_type: str | None = None,
    ref_id: int | None = None, idem: str | None = None,
) -> LedgerEntry:
    if idem:
        exists = db.execute(
            select(LedgerEntry).where(LedgerEntry.idempotency_key == idem)
        ).scalar_one_or_none()
        if exists:
            return exists
    entry = LedgerEntry(
        family_id=auth.family_id, wallet_id=wallet.id, child_id=child_id,
        amount_cents=amount, kind=kind, reason=reason, actor_id=auth.user_id,
        ref_type=ref_type, ref_id=ref_id, idempotency_key=idem,
    )
    db.add(entry)
    db.flush()
    return entry


def audit(db: Session, auth: Auth, action: str, target: str = "", detail: dict | None = None):
    db.add(AuditLog(
        family_id=auth.family_id, actor_id=auth.user_id, action=action,
        target=target, detail=str(detail or {}),
    ))


_fcm_lock = threading.Lock()
_fcm_access_cache = {"token": "", "expires": 0}


def _fcm_access_token() -> str:
    now = int(time.time())
    with _fcm_lock:
        if _fcm_access_cache["token"] and _fcm_access_cache["expires"] > now + 60:
            return _fcm_access_cache["token"]
        path = os.environ.get("FCM_SERVICE_ACCOUNT_JSON", "").strip()
        if not path or not Path(path).exists():
            return ""
        try:
            info = json.loads(Path(path).read_text(encoding="utf-8"))
            claim = {
                "iss": info["client_email"],
                "scope": "https://www.googleapis.com/auth/firebase.messaging",
                "aud": info.get("token_uri", "https://oauth2.googleapis.com/token"),
                "iat": now,
                "exp": now + 3600,
            }
            assertion = jwt.encode(claim, info["private_key"], algorithm="RS256")
            body = urllib.parse.urlencode({
                "grant_type": "urn:ietf:params:oauth:grant-type:jwt-bearer",
                "assertion": assertion,
            }).encode()
            req = urllib.request.Request(
                info.get("token_uri", "https://oauth2.googleapis.com/token"), data=body,
                headers={"Content-Type": "application/x-www-form-urlencoded"})
            result = json.loads(urllib.request.urlopen(req, timeout=10).read())
            _fcm_access_cache["token"] = result["access_token"]
            _fcm_access_cache["expires"] = now + int(result.get("expires_in", 3600))
            return _fcm_access_cache["token"]
        except Exception:
            return ""


def notify(db: Session, user_id: int, title: str, body: str, family_id: int,
           kind: str = "info", sender_id: int | None = None, expires_at: datetime | None = None,
           data_extra: dict | None = None):
    n = Notification(family_id=family_id, user_id=user_id, title=title, body=body,
                     kind=kind, sender_id=sender_id, expires_at=expires_at)
    db.add(n)
    db.flush()
    data = {"notification_id": str(n.id), "kind": kind}
    if data_extra:
        data.update({str(k): str(v) for k, v in data_extra.items()})
    push_to_user(db, user_id, title, body, data)
    return n


def _send_fcm_one(token: str, title: str, body: str, data: dict | None):
    access = _fcm_access_token()
    project = os.environ.get("FCM_PROJECT_ID", "").strip()
    if access and project:
        payload = json.dumps({
            "message": {
                "token": token,
                "notification": {"title": title, "body": body},
                "data": {str(k): str(v) for k, v in (data or {}).items()},
                "android": {"priority": "HIGH"},
            }
        }).encode()
        req = urllib.request.Request(
            f"https://fcm.googleapis.com/v1/projects/{urllib.parse.quote(project)}/messages:send",
            data=payload,
            headers={"Authorization": f"Bearer {access}", "Content-Type": "application/json"})
        urllib.request.urlopen(req, timeout=10).read()
        return
    server_key = os.environ.get("FCM_SERVER_KEY", "").strip()
    if not server_key:
        return
    payload = json.dumps({
        "to": token,
        "priority": "high",
        "notification": {"title": title, "body": body},
        "data": data or {},
    }).encode()
    req = urllib.request.Request(
        "https://fcm.googleapis.com/fcm/send", data=payload,
        headers={"Authorization": f"key={server_key}", "Content-Type": "application/json"})
    urllib.request.urlopen(req, timeout=10).read()


def push_to_user(db: Session, user_id: int, title: str, body: str, data: dict | None = None):
    tokens = db.execute(select(DeviceToken.token).where(DeviceToken.user_id == user_id)).scalars().all()
    if not tokens:
        return
    for tok in tokens:
        threading.Thread(target=_send_fcm_one, args=(tok, title, body, data), daemon=True).start()


def call_public(c: CallSession) -> dict:
    return {
        "id": c.id, "child_id": c.child_id, "type": c.type, "reason": c.reason,
        "status": c.status, "created_at": c.created_at.strftime("%d/%m/%Y %H:%M"),
        "expires_at": c.expires_at.strftime("%d/%m/%Y %H:%M:%S"),
        "accepted_at": c.accepted_at.isoformat() + "Z" if c.accepted_at else None,
        "consent_at": c.consent_at.isoformat() + "Z" if c.consent_at else None,
        "ended_at": c.ended_at.isoformat() + "Z" if c.ended_at else None,
        "ended_by": c.ended_by,
        "max_seconds": c.max_seconds,
    }

def expire_calls(db: Session, family_id: int | None = None):
    now = datetime.utcnow()
    q = select(CallSession).where(CallSession.status.in_(["pending", "accepted"]))
    if family_id:
        q = q.where(CallSession.family_id == family_id)
    for c in db.execute(q).scalars().all():
        if c.status == "pending" and c.expires_at <= now:
            c.status = "expired"; c.ended_at = now
        elif c.status == "accepted":
            start = c.accepted_at or c.created_at
            if (now - start).total_seconds() > c.max_seconds + 30:
                c.status = "ended"; c.ended_at = now

def visible_child_ids(db: Session, auth: Auth) -> list[int]:
    if auth.is_admin:
        rows = db.execute(select(Child.id).where(Child.family_id == auth.family_id)).all()
        return [r[0] for r in rows]
    row = db.execute(
        select(Child.id).where(Child.family_id == auth.family_id, Child.user_id == auth.user_id)
    ).scalar_one_or_none()
    return [row] if row else []


def require_own_child(db: Session, auth: Auth, child_id: int) -> Child:
    child = child_in_family(db, auth.family_id, child_id)
    if not auth.is_admin and child.user_id != auth.user_id:
        raise HTTPException(403, "Puoi accedere solo al tuo portafoglio")
    return child


_failed_logins: dict[str, tuple[int, float]] = {}
_login_lock = threading.Lock()


def check_login_limit(key: str):
    now = time.time()
    with _login_lock:
        count, last = _failed_logins.get(key, (0, 0))
        if count >= 5 and now - last < 300:
            raise HTTPException(429, "Troppi tentativi. Riprova tra pochi minuti.")


def login_failed(key: str):
    now = time.time()
    with _login_lock:
        count, _ = _failed_logins.get(key, (0, 0))
        _failed_logins[key] = (count + 1, now)


def login_ok(key: str):
    with _login_lock:
        _failed_logins.pop(key, None)


# ───────────────────────── Schema ─────────────────────────

class RegisterIn(BaseModel):
    family_name: str
    admin_name: str
    email: str
    password: str
    pin: str | None = None
    child_name: str | None = None
    child_username: str | None = None
    child_pin: str | None = None


class LoginIn(BaseModel):
    identifier: str
    secret: str


class MemberIn(BaseModel):
    name: str
    username: str
    pin: str
    avatar: str = "👦"


class TransactionIn(BaseModel):
    child_id: int
    amount_eur: float
    kind: str = "credit"
    reason: str = "Operazione amministrativa"
    idempotency_key: str | None = None


class ActivityIn(BaseModel):
    name: str
    description: str = ""
    reward_eur: float
    frequency: str = "giornaliera"
    due_date: str | None = None
    verification: str = "foto_facoltativa"  # nessuna|foto_facoltativa|foto_obbligatoria|videochiamata|manuale
    child_ids: list[int] = []


class GoalIn(BaseModel):
    child_id: int
    name: str
    target_eur: float


class RewardIn(BaseModel):
    name: str
    description: str = ""
    price_eur: float
    available: int = 1
    allowed_child_id: int | None = None


class MessageIn(BaseModel):
    child_id: int
    message: str
    expires_hours: int = 24


class DeviceTokenIn(BaseModel):
    token: str
    platform: str = "android"


class CallRequestIn(BaseModel):
    child_id: int
    type: str  # audio|video
    reason: str = ""
    max_minutes: int = 5


class CallRespondIn(BaseModel):
    action: str  # accept|reject|cancel|end


class SignalIn(BaseModel):
    kind: str  # offer|answer|ice|hangup|ready
    payload: str = ""


class ProofReviewIn(BaseModel):
    action: str  # approve|reject


class LocationIn(BaseModel):
    child_id: int
    lat: str
    lon: str
    accuracy: str | None = None


class UsageIn(BaseModel):
    child_id: int
    day: str
    package_name: str
    minutes: int


class RuleIn(BaseModel):
    child_id: int
    daily_limit_minutes: int = 0
    bedtime_start: str | None = None
    bedtime_end: str | None = None
    notes: str = ""


# ───────────────────────── Endpoint base ─────────────────────────

@app.get("/api/health")
@app.get("/health")
def health():
    return {
        "status": "ok",
        "service": "myfamilybank",
        "api": PUBLIC_API_BASE,
        "time": datetime.utcnow().isoformat() + "Z",
    }


@app.post("/auth/register")
def register(payload: RegisterIn, db: Session = Depends(get_db)):
    email = payload.email.strip().lower()
    if db.execute(select(User).where(User.email == email)).scalar_one_or_none():
        raise HTTPException(409, "Email già registrata")
    family = Family(name=payload.family_name.strip())
    db.add(family)
    db.flush()
    admin = User(
        family_id=family.id, role="admin", name=payload.admin_name.strip(),
        email=email, password_hash=hash_secret(payload.password),
        pin_hash=hash_secret(payload.pin) if payload.pin else None,
    )
    db.add(admin)
    db.flush()

    child_id = None
    if payload.child_name:
        username = (payload.child_username or payload.child_name.strip().lower().replace(" ", "."))
        if db.execute(select(User).where(User.username == username)).scalar_one_or_none():
            raise HTTPException(409, "Username figlio già usato")
        cu = User(
            family_id=family.id, role="child", name=payload.child_name.strip(),
            username=username,
            pin_hash=hash_secret(payload.child_pin or "1234"),
        )
        db.add(cu)
        db.flush()
        child = Child(family_id=family.id, user_id=cu.id, name=cu.name)
        db.add(child)
        db.flush()
        db.add(Wallet(family_id=family.id, child_id=child.id))
        child_id = child.id

    try:
        db.commit()
    except IntegrityError:
        db.rollback()
        raise HTTPException(409, "Dati già presenti")
    return {
        "token": token_for(admin),
        "family": {"id": family.id, "name": family.name},
        "user": user_payload(admin),
        "child_id": child_id,
        "api_base": PUBLIC_API_BASE,
    }


@app.post("/auth/login")
def login(payload: LoginIn, request: Request, db: Session = Depends(get_db)):
    ident = payload.identifier.strip().lower()
    key = f"{ident}:{request.client.host if request.client else 'unknown'}"
    check_login_limit(key)
    user = db.execute(
        select(User).where(
            (func.lower(User.email) == ident) | (func.lower(User.username) == ident)
        )
    ).scalar_one_or_none()
    if not user or not user.active or not verify_secret(payload.secret, user.password_hash or user.pin_hash):
        login_failed(key)
        raise HTTPException(401, "Credenziali non valide")
    login_ok(key)
    child_id = None
    if user.role == "child":
        row = db.execute(select(Child.id).where(Child.family_id == user.family_id, Child.user_id == user.id)).scalar_one_or_none()
        child_id = row
    family = db.get(Family, user.family_id)
    return {
        "token": token_for(user),
        "family": {"id": family.id, "name": family.name},
        "user": user_payload(user, child_id),
        "child_id": child_id,
        "api_base": PUBLIC_API_BASE,
    }


@app.get("/families/current")
def current_family(db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    fam = db.get(Family, auth.family_id)
    if fam is None:
        raise HTTPException(404, "Famiglia non trovata")
    return {"id": fam.id, "name": fam.name, "settings": fam.settings_json, "created_at": fam.created_at}


def serialize_child(db: Session, c: Child) -> dict:
    w = wallet_for(db, c.family_id, c.id)
    return {
        "id": c.id, "name": c.name, "avatar": c.avatar,
        "wallet_id": w.id,
        "balance_cents": balance_of(db, w.id),
        "balance_eur": euro(balance_of(db, w.id)),
        "withholding_cents": w.withholding_cents,
    }


@app.get("/family/members")
def family_members(db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    ids = visible_child_ids(db, auth)
    if not ids:
        return []
    rows = db.execute(select(Child).where(Child.id.in_(ids))).scalars().all()
    return [serialize_child(db, c) for c in rows]


@app.post("/family/members", status_code=201)
def create_member(payload: MemberIn, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    if db.execute(select(User).where(User.username == payload.username.strip().lower())).scalar_one_or_none():
        raise HTTPException(409, "Username già usato")
    u = User(
        family_id=auth.family_id, role="child", name=payload.name.strip(),
        username=payload.username.strip().lower(), pin_hash=hash_secret(payload.pin),
    )
    db.add(u)
    db.flush()
    child = Child(family_id=auth.family_id, user_id=u.id, name=u.name, avatar=payload.avatar)
    db.add(child)
    db.flush()
    db.add(Wallet(family_id=auth.family_id, child_id=child.id))
    audit(db, auth, "family.member.create", child.name)
    db.commit()
    return serialize_child(db, child)


@app.get("/wallets")
def wallets(db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    ids = visible_child_ids(db, auth)
    if not ids:
        return []
    rows = db.execute(select(Wallet).where(Wallet.family_id == auth.family_id, Wallet.child_id.in_(ids))).scalars().all()
    return [{
        "id": w.id, "child_id": w.child_id,
        "balance_cents": balance_of(db, w.id),
        "balance_eur": euro(balance_of(db, w.id)),
        "withholding_cents": w.withholding_cents,
    } for w in rows]


@app.get("/wallets/{wallet_id}")
def wallet_detail(wallet_id: int, db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    w = db.execute(select(Wallet).where(Wallet.id == wallet_id, Wallet.family_id == auth.family_id)).scalar_one_or_none()
    if w is None:
        raise HTTPException(404, "Portafoglio non trovato")
    if not auth.is_admin and w.child_id not in visible_child_ids(db, auth):
        raise HTTPException(403, "Non autorizzato")
    bal = balance_of(db, w.id)
    return {
        "id": w.id, "child_id": w.child_id, "balance_cents": bal,
        "balance_eur": euro(bal), "withholding_cents": w.withholding_cents,
    }


@app.get("/transactions")
def transactions(child_id: int | None = None, limit: int = 100,
                 db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    allowed = visible_child_ids(db, auth)
    stmt = select(LedgerEntry).where(LedgerEntry.family_id == auth.family_id)
    if child_id is not None:
        if child_id not in allowed:
            raise HTTPException(403, "Non autorizzato")
        stmt = stmt.where(LedgerEntry.child_id == child_id)
    elif not auth.is_admin:
        stmt = stmt.where(LedgerEntry.child_id.in_(allowed))
    stmt = stmt.order_by(LedgerEntry.created_at.desc(), LedgerEntry.id.desc()).limit(min(limit, 500))
    rows = db.execute(stmt).scalars().all()
    return [{
        "id": t.id, "child_id": t.child_id, "amount_cents": t.amount_cents,
        "amount_eur": euro(abs(t.amount_cents)), "sign": "-" if t.amount_cents < 0 else "+",
        "kind": t.kind, "reason": t.reason,
        "date": t.created_at.strftime("%d/%m/%Y %H:%M"),
    } for t in rows]


@app.post("/admin/transactions", status_code=201)
def admin_transaction(payload: TransactionIn, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    child = child_in_family(db, auth.family_id, payload.child_id)
    amount = cents(payload.amount_eur)
    if amount <= 0:
        raise HTTPException(400, "Importo deve essere positivo")
    kind = payload.kind if payload.kind in ("credit", "penalty", "withholding", "adjustment") else "credit"
    idem = f"{auth.family_id}:{payload.idempotency_key}" if payload.idempotency_key else None
    w = wallet_for(db, auth.family_id, child.id, lock=True)
    if kind == "withholding":
        w.withholding_cents += amount
        entry = None
    else:
        bal = balance_of(db, w.id)
        if kind == "penalty":
            immediate = min(amount, max(bal, 0))
            deferred = amount - immediate
            if immediate > 0:
                entry = add_ledger(db, auth, w, child.id, -immediate, "penalty", payload.reason,
                                   idem=idem)
            else:
                entry = None
            if deferred > 0:
                w.withholding_cents += deferred
        else:
            entry = add_ledger(db, auth, w, child.id, amount, kind, payload.reason,
                               idem=idem)
    audit(db, auth, "admin.transaction", child.name, {"kind": kind, "amount_eur": payload.amount_eur})
    notify(db, child.user_id or auth.user_id, "Movimento registrato", payload.reason, auth.family_id)
    db.commit()
    return {
        "ok": True, "child_id": child.id, "kind": kind,
        "balance_cents": balance_of(db, w.id), "withholding_cents": w.withholding_cents,
        "transaction_id": entry.id if entry else None,
    }


@app.get("/admin/stats")
def stats(db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    children = db.execute(select(Child).where(Child.family_id == auth.family_id)).scalars().all()
    return {
        "children": len(children),
        "pending_submissions": db.execute(
            select(func.count(Submission.id)).where(Submission.family_id == auth.family_id, Submission.status == "pending")
        ).scalar_one(),
        "pending_redemptions": db.execute(
            select(func.count(Redemption.id)).where(Redemption.family_id == auth.family_id, Redemption.status == "pending")
        ).scalar_one(),
        "total_balance_cents": sum(balance_of(db, wallet_for(db, auth.family_id, c.id).id) for c in children),
    }


@app.get("/activities")
def activities(db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    stmt = select(Activity).where(Activity.family_id == auth.family_id, Activity.active == True)
    rows = db.execute(stmt.order_by(Activity.id)).scalars().all()
    result = []
    for a in rows:
        assigned = db.execute(
            select(ActivityAssignment.child_id).where(ActivityAssignment.activity_id == a.id)
        ).scalars().all()
        if not auth.is_admin and auth.user_id is not None:
            own = visible_child_ids(db, auth)
            if not any(c in assigned for c in own):
                continue
        result.append({
            "id": a.id, "name": a.name, "description": a.description,
            "reward_cents": a.reward_cents, "reward_eur": euro(a.reward_cents),
            "frequency": a.frequency, "due_date": a.due_date,
            "verification": a.verification, "child_ids": assigned,
        })
    return result


@app.post("/admin/activities", status_code=201)
def create_activity(payload: ActivityIn, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    reward = cents(payload.reward_eur)
    if reward <= 0:
        raise HTTPException(400, "Compenso non valido")
    ver = payload.verification if payload.verification in ("nessuna","foto_facoltativa","foto_obbligatoria","videochiamata","manuale") else "foto_facoltativa"
    a = Activity(
        family_id=auth.family_id, name=payload.name.strip(), description=payload.description,
        reward_cents=reward, frequency=payload.frequency, due_date=payload.due_date,
        verification=ver, created_by=auth.user_id,
    )
    db.add(a)
    db.flush()
    for cid in payload.child_ids:
        child_in_family(db, auth.family_id, cid)
        db.add(ActivityAssignment(family_id=auth.family_id, activity_id=a.id, child_id=cid))
    audit(db, auth, "admin.activity.create", a.name)
    db.commit()
    return {"id": a.id, "name": a.name, "reward_cents": a.reward_cents}


def _save_upload(photo: UploadFile | None, max_bytes: int = 5 * 1024 * 1024) -> str | None:
    if not photo or not photo.filename:
        return None
    suffix = Path(photo.filename).suffix.lower()[:8] or ".bin"
    name = secrets.token_hex(16) + suffix
    target = PHOTO_DIR / name
    data = photo.file.read(max_bytes + 1)
    if len(data) > max_bytes:
        raise HTTPException(413, "File troppo grande")
    target.write_bytes(data)
    try: target.chmod(0o600)
    except Exception: pass
    return name


@app.post("/submissions", status_code=201)
async def create_submission(
    activity_id: int = Form(...), note: str = Form(""),
    photo: UploadFile | None = File(None),
    proof: UploadFile | None = File(None),
    proof_type: str = Form("photo"),
    db: Session = Depends(get_db), auth: Auth = Depends(current_auth),
):
    a = db.execute(
        select(Activity).where(Activity.id == activity_id, Activity.family_id == auth.family_id)
    ).scalar_one_or_none()
    if a is None or not a.active:
        raise HTTPException(404, "Attività non disponibile")
    if auth.is_admin:
        raise HTTPException(400, "Usa l'app User per inviare completamenti")
    child_ids = visible_child_ids(db, auth)
    if not child_ids:
        raise HTTPException(403, "Profilo figlio non associato")
    child_id = child_ids[0]
    assigned = db.execute(
        select(ActivityAssignment).where(
            ActivityAssignment.activity_id == a.id, ActivityAssignment.child_id == child_id
        )
    ).scalar_one_or_none()
    if assigned is None:
        raise HTTPException(403, "Attività non assegnata a te")
    day = datetime.now().strftime("%Y-%m-%d")
    exists = db.execute(
        select(Submission).where(
            Submission.family_id == auth.family_id, Submission.activity_id == a.id,
            Submission.child_id == child_id, Submission.day_key == day,
            Submission.status.in_(["pending", "approved", "proof_requested"]),
        )
    ).scalar_one_or_none()
    if exists:
        raise HTTPException(409, "Richiesta già inviata per oggi")

    upload = proof or photo
    saved = _save_upload(upload)
    ptype = "none"
    if saved:
        ptype = proof_type if proof_type in ("photo","audio","video") else "photo"

    if a.verification == "foto_obbligatoria" and ptype != "photo":
        raise HTTPException(400, "Per questa attività è richiesta una foto")
    if a.verification == "videochiamata":
        # child marks done; admin will request/perform live verification
        pass

    status = "pending"
    if a.verification == "manuale" and not saved:
        status = "pending"
    sub = Submission(
        family_id=auth.family_id, activity_id=a.id, child_id=child_id,
        day_key=day, note=note[:1000], photo_path=saved if ptype=="photo" else None,
        proof_type=ptype, proof_path=saved, status=status,
    )
    db.add(sub)
    db.flush()
    admin = db.execute(
        select(User).where(User.family_id == auth.family_id, User.role == "admin")
    ).scalar_one_or_none()
    if admin:
        notify(db, admin.id, "Nuova richiesta", f"{a.name} completata (verifica: {a.verification})", auth.family_id)
    db.commit()
    return {"id": sub.id, "status": sub.status, "day": day, "proof_type": ptype, "has_proof": bool(saved)}


@app.get("/submissions")
def submissions(db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    stmt = select(Submission).where(Submission.family_id == auth.family_id)
    if not auth.is_admin:
        stmt = stmt.where(Submission.child_id.in_(visible_child_ids(db, auth)))
    rows = db.execute(stmt.order_by(Submission.created_at.desc(), Submission.id.desc()).limit(200)).scalars().all()
    out = []
    for s in rows:
        act = db.get(Activity, s.activity_id)
        child = db.get(Child, s.child_id)
        out.append({
            "id": s.id, "activity_id": s.activity_id, "activity": act.name if act else "",
            "child_id": s.child_id, "child": child.name if child else "",
            "note": s.note, "status": s.status, "day": s.day_key,
            "has_photo": bool(s.photo_path or s.proof_path),
            "proof_type": s.proof_type or ("photo" if s.photo_path else "none"),
            "date": s.created_at.strftime("%d/%m/%Y %H:%M"),
            "reward_cents": act.reward_cents if act else 0,
            "verification": act.verification if act else "manuale",
        })
    return out


@app.get("/submissions/{submission_id}/photo")
def submission_photo(submission_id: int, db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    s = db.execute(
        select(Submission).where(Submission.id == submission_id, Submission.family_id == auth.family_id)
    ).scalar_one_or_none()
    name = s.photo_path or (s.proof_path if s and s.proof_type == "photo" else None) if s else None
    if s is None or not name:
        raise HTTPException(404, "Foto non trovata")
    if not auth.is_admin and s.child_id not in visible_child_ids(db, auth):
        raise HTTPException(403, "Non autorizzato")
    path = PHOTO_DIR / Path(name).name
    if not path.exists():
        raise HTTPException(404, "File non trovato")
    return FileResponse(path)


def review_submission(submission_id: int, approve: bool, db: Session, auth: Auth) -> dict:
    s = db.execute(
        select(Submission).where(Submission.id == submission_id, Submission.family_id == auth.family_id)
    ).scalar_one_or_none()
    if s is None:
        raise HTTPException(404, "Richiesta non trovata")
    if s.status != "pending":
        raise HTTPException(409, "Richiesta già gestita")
    child = child_in_family(db, auth.family_id, s.child_id)
    a = db.get(Activity, s.activity_id)
    tx_id = None
    net = 0
    if approve and a:
        w = wallet_for(db, auth.family_id, child.id, lock=True)
        gross = a.reward_cents
        used = min(w.withholding_cents, gross)
        w.withholding_cents -= used
        net = gross - used
        if net > 0:
            tx = add_ledger(
                db, auth, w, child.id, net, "activity", f"Attività: {a.name}",
                ref_type="submission", ref_id=s.id, idem=f"submission:{s.id}",
            )
            tx_id = tx.id
    s.status = "approved" if approve else "rejected"
    s.reviewed_at = datetime.utcnow()
    s.reviewed_by = auth.user_id
    audit(db, auth, "admin.submission.approve" if approve else "admin.submission.reject", str(s.id))
    if child.user_id:
        notify(db, child.user_id, "Richiesta approvata" if approve else "Richiesta rifiutata",
               f"{a.name if a else 'Attività'}: {euro(net)} €" if approve else "La richiesta è stata rifiutata",
               auth.family_id)
    db.commit()
    return {"id": s.id, "status": s.status, "credited_cents": net, "transaction_id": tx_id}


@app.post("/admin/submissions/{submission_id}/approve")
def approve_submission(submission_id: int, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    return review_submission(submission_id, True, db, auth)


@app.post("/admin/submissions/{submission_id}/reject")
def reject_submission(submission_id: int, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    return review_submission(submission_id, False, db, auth)


@app.get("/rewards")
def rewards(db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    stmt = select(Reward).where(Reward.family_id == auth.family_id, Reward.active == True)
    if not auth.is_admin:
        ids = visible_child_ids(db, auth)
        stmt = stmt.where((Reward.allowed_child_id.is_(None)) | (Reward.allowed_child_id.in_(ids)))
    rows = db.execute(stmt.order_by(Reward.id)).scalars().all()
    return [{
        "id": r.id, "name": r.name, "description": r.description,
        "price_cents": r.price_cents, "price_eur": euro(r.price_cents),
        "available": r.available, "allowed_child_id": r.allowed_child_id,
    } for r in rows]


@app.post("/rewards", status_code=201)
def create_reward(payload: RewardIn, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    price = cents(payload.price_eur)
    if price <= 0:
        raise HTTPException(400, "Prezzo non valido")
    if payload.allowed_child_id is not None:
        child_in_family(db, auth.family_id, payload.allowed_child_id)
    r = Reward(
        family_id=auth.family_id, name=payload.name.strip(), description=payload.description,
        price_cents=price, available=payload.available, allowed_child_id=payload.allowed_child_id,
    )
    db.add(r)
    audit(db, auth, "admin.reward.create", r.name)
    db.commit()
    return {"id": r.id, "name": r.name, "price_cents": r.price_cents}


@app.post("/redemptions", status_code=201)
def create_redemption(reward_id: int = Form(...), db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    r = db.execute(select(Reward).where(Reward.id == reward_id, Reward.family_id == auth.family_id, Reward.active == True)).scalar_one_or_none()
    if r is None:
        raise HTTPException(404, "Premio non trovato")
    if auth.is_admin:
        raise HTTPException(400, "Usa l'app User per richiedere premi")
    child_ids = visible_child_ids(db, auth)
    if not child_ids:
        raise HTTPException(403, "Profilo figlio non associato")
    child_id = child_ids[0]
    if r.allowed_child_id is not None and r.allowed_child_id != child_id:
        raise HTTPException(403, "Premio non disponibile per te")
    pending = db.execute(
        select(Redemption).where(Redemption.reward_id == r.id, Redemption.child_id == child_id, Redemption.status == "pending")
    ).scalar_one_or_none()
    if pending:
        raise HTTPException(409, "Richiesta già in attesa")
    red = Redemption(family_id=auth.family_id, reward_id=r.id, child_id=child_id)
    db.add(red)
    db.flush()
    admin = db.execute(select(User).where(User.family_id == auth.family_id, User.role == "admin")).scalar_one_or_none()
    if admin:
        notify(db, admin.id, "Richiesta premio", r.name, auth.family_id)
    db.commit()
    return {"id": red.id, "status": red.status, "reward": r.name}


@app.get("/redemptions")
def redemptions(db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    stmt = select(Redemption).where(Redemption.family_id == auth.family_id)
    if not auth.is_admin:
        stmt = stmt.where(Redemption.child_id.in_(visible_child_ids(db, auth)))
    rows = db.execute(stmt.order_by(Redemption.requested_at.desc(), Redemption.id.desc()).limit(200)).scalars().all()
    return [{
        "id": x.id, "reward_id": x.reward_id, "child_id": x.child_id, "status": x.status,
        "date": x.requested_at.strftime("%d/%m/%Y %H:%M"),
    } for x in rows]


def review_redemption(redemption_id: int, approve: bool, db: Session, auth: Auth) -> dict:
    red = db.execute(
        select(Redemption).where(Redemption.id == redemption_id, Redemption.family_id == auth.family_id)
    ).scalar_one_or_none()
    if red is None:
        raise HTTPException(404, "Richiesta non trovata")
    if red.status != "pending":
        raise HTTPException(409, "Richiesta già gestita")
    reward = db.get(Reward, red.reward_id)
    child = child_in_family(db, auth.family_id, red.child_id)
    tx_id = None
    if approve:
        if reward is None:
            raise HTTPException(404, "Premio non trovato")
        w = wallet_for(db, auth.family_id, child.id, lock=True)
        if balance_of(db, w.id) < reward.price_cents:
            raise HTTPException(400, "Saldo insufficiente")
        tx = add_ledger(
            db, auth, w, child.id, -reward.price_cents, "redemption",
            f"Premio: {reward.name}", ref_type="redemption", ref_id=red.id,
            idem=f"redemption:{red.id}",
        )
        tx_id = tx.id
    red.status = "approved" if approve else "rejected"
    red.reviewed_at = datetime.utcnow()
    red.reviewed_by = auth.user_id
    audit(db, auth, "admin.redemption.approve" if approve else "admin.redemption.reject", str(red.id))
    if child.user_id:
        notify(db, child.user_id, "Premio approvato" if approve else "Premio rifiutato",
               reward.name if reward else "", auth.family_id)
    db.commit()
    return {"id": red.id, "status": red.status, "transaction_id": tx_id}


@app.post("/admin/redemptions/{redemption_id}/approve")
def approve_redemption(redemption_id: int, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    return review_redemption(redemption_id, True, db, auth)


@app.post("/admin/redemptions/{redemption_id}/reject")
def reject_redemption(redemption_id: int, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    return review_redemption(redemption_id, False, db, auth)


@app.get("/notifications")
def notifications(db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    now = datetime.utcnow()
    rows = db.execute(
        select(Notification).where(
            Notification.family_id == auth.family_id,
            Notification.user_id == auth.user_id,
            ((Notification.expires_at.is_(None)) | (Notification.expires_at > now)),
        ).order_by(Notification.created_at.desc(), Notification.id.desc()).limit(100)
    ).scalars().all()
    out = [{"id": n.id, "title": n.title, "body": n.body, "read": n.read, "kind": n.kind,
            "date": n.created_at.strftime("%d/%m/%Y %H:%M"),
            "expires_at": n.expires_at.strftime("%d/%m/%Y %H:%M") if n.expires_at else None} for n in rows]
    for n in rows:
        n.read = True
    db.commit()
    return out


@app.post("/admin/messages", status_code=201)
def send_message(payload: MessageIn, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    child = child_in_family(db, auth.family_id, payload.child_id)
    if not child.user_id:
        raise HTTPException(400, "Il profilo figlio non ha un account utente")
    msg = (payload.message or "").strip()
    if not msg:
        raise HTTPException(400, "Messaggio vuoto")
    hours = max(1, min(int(payload.expires_hours or 24), 24 * 30))
    expires = datetime.utcnow() + timedelta(hours=hours)
    n = notify(db, child.user_id, "Messaggio da " + auth.name, msg[:1000], auth.family_id,
               kind="message", sender_id=auth.user_id, expires_at=expires)
    audit(db, auth, "admin.message", child.name, {"expires_hours": hours})
    db.commit()
    return {"ok": True, "id": n.id, "expires_at": expires.isoformat() + "Z"}

# ───────────────────────── Dispositivi / posizione / uso / regole ─────────────────────────

@app.post("/devices/heartbeat")
def device_heartbeat(name: str = Form("Telefono"), platform: str = Form("android"),
                     db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    ids = visible_child_ids(db, auth)
    if not ids:
        raise HTTPException(403, "Solo un profilo figlio può registrare il dispositivo")
    child_id = ids[0]
    dev = db.execute(select(Device).where(Device.family_id==auth.family_id, Device.child_id==child_id)).scalar_one_or_none()
    if dev is None:
        dev = Device(family_id=auth.family_id, child_id=child_id, name=name[:120], platform=platform[:20])
        db.add(dev)
    else:
        dev.name = name[:120]; dev.platform = platform[:20]; dev.last_seen = datetime.utcnow(); dev.status = "active"
    db.commit()
    return {"ok": True, "device_id": dev.id, "last_seen": dev.last_seen.isoformat()+"Z"}


@app.get("/admin/devices")
def admin_devices(db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    rows = db.execute(select(Device).where(Device.family_id==auth.family_id).order_by(Device.last_seen.desc())).scalars().all()
    out = []
    for d in rows:
        child = db.get(Child, d.child_id)
        out.append({"id": d.id, "child_id": d.child_id, "child": child.name if child else "", "name": d.name,
                    "platform": d.platform, "status": d.status, "last_seen": d.last_seen.strftime("%d/%m/%Y %H:%M")})
    return out


@app.post("/locations")
def post_location(payload: LocationIn, db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    child = require_own_child(db, auth, payload.child_id)
    row = LocationPing(family_id=auth.family_id, child_id=child.id, lat=str(payload.lat)[:32], lon=str(payload.lon)[:32],
                       accuracy=str(payload.accuracy)[:32] if payload.accuracy else None)
    db.add(row); db.commit()
    return {"ok": True}


@app.get("/admin/locations/{child_id}")
def get_locations(child_id: int, limit: int = 20, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    child_in_family(db, auth.family_id, child_id)
    rows = db.execute(select(LocationPing).where(LocationPing.family_id==auth.family_id, LocationPing.child_id==child_id)
                      .order_by(LocationPing.created_at.desc()).limit(min(limit,200))).scalars().all()
    return [{"lat":r.lat,"lon":r.lon,"accuracy":r.accuracy,"date":r.created_at.strftime("%d/%m/%Y %H:%M")} for r in rows]


@app.post("/usage")
def post_usage(payload: UsageIn, db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    child = require_own_child(db, auth, payload.child_id)
    row = db.execute(select(UsageStat).where(UsageStat.family_id==auth.family_id, UsageStat.child_id==child.id,
                     UsageStat.day==payload.day[:10], UsageStat.package_name==payload.package_name[:200])).scalar_one_or_none()
    if row is None:
        row = UsageStat(family_id=auth.family_id, child_id=child.id, day=payload.day[:10], package_name=payload.package_name[:200], minutes=max(0,int(payload.minutes)))
        db.add(row)
    else:
        row.minutes = max(0,int(payload.minutes)); row.updated_at = datetime.utcnow()
    db.commit(); return {"ok": True}


@app.get("/admin/usage/{child_id}")
def get_usage(child_id: int, day: str | None = None, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    child_in_family(db, auth.family_id, child_id)
    stmt = select(UsageStat).where(UsageStat.family_id==auth.family_id, UsageStat.child_id==child_id)
    if day: stmt = stmt.where(UsageStat.day==day)
    rows = db.execute(stmt.order_by(UsageStat.minutes.desc()).limit(200)).scalars().all()
    return [{"day":r.day,"package_name":r.package_name,"minutes":r.minutes} for r in rows]


@app.post("/admin/rules")
def set_rule(payload: RuleIn, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    child = child_in_family(db, auth.family_id, payload.child_id)
    row = db.execute(select(DeviceRule).where(DeviceRule.family_id==auth.family_id, DeviceRule.child_id==child.id)).scalar_one_or_none()
    if row is None:
        row = DeviceRule(family_id=auth.family_id, child_id=child.id); db.add(row)
    row.daily_limit_minutes=max(0,int(payload.daily_limit_minutes)); row.bedtime_start=payload.bedtime_start; row.bedtime_end=payload.bedtime_end; row.notes=(payload.notes or "")[:1000]
    db.commit(); return {"ok": True}


@app.get("/rules")
def get_rules(child_id: int | None = None, db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    ids = visible_child_ids(db, auth)
    stmt = select(DeviceRule).where(DeviceRule.family_id==auth.family_id)
    if child_id is not None:
        if child_id not in ids: raise HTTPException(403, "Non autorizzato")
        stmt = stmt.where(DeviceRule.child_id==child_id)
    elif not auth.is_admin:
        stmt = stmt.where(DeviceRule.child_id.in_(ids))
    rows = db.execute(stmt).scalars().all()
    return [{"child_id":r.child_id,"daily_limit_minutes":r.daily_limit_minutes,"bedtime_start":r.bedtime_start,"bedtime_end":r.bedtime_end,"notes":r.notes} for r in rows]


@app.post("/devices/register")
def register_device(payload: DeviceTokenIn, db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    tok = (payload.token or "").strip()
    if not tok:
        raise HTTPException(400, "Token mancante")
    existing = db.execute(select(DeviceToken).where(DeviceToken.token == tok)).scalar_one_or_none()
    if existing:
        existing.user_id = auth.user_id
        existing.family_id = auth.family_id
        existing.platform = (payload.platform or "android")[:20]
        existing.updated_at = datetime.utcnow()
    else:
        db.add(DeviceToken(family_id=auth.family_id, user_id=auth.user_id, token=tok, platform=(payload.platform or "android")[:20]))
    db.commit()
    return {"ok": True}

# ───────────────────────── Chiamate / verifica live (consenso esplicito) ─────────────────────────

def _turn_credentials(user_id: int) -> tuple[str, str]:
    secret_path = os.environ.get("TURN_SECRET_FILE", "").strip()
    secret = ""
    if secret_path and Path(secret_path).exists():
        secret = Path(secret_path).read_text(encoding="utf-8").strip()
    if not secret:
        secret = os.environ.get("TURN_SECRET", "").strip()
    if not secret:
        return "", ""
    ttl = max(300, min(int(os.environ.get("TURN_TTL_SECONDS", "3600")), 86400))
    username = f"{int(time.time()) + ttl}:{user_id}"
    credential = base64.b64encode(
        hmac.new(secret.encode("utf-8"), username.encode("utf-8"), hashlib.sha1).digest()
    ).decode("ascii")
    return username, credential


def _ice_servers(user_id: int | None = None):
    urls = [u.strip() for u in os.environ.get("TURN_URLS", "").split(",") if u.strip()]
    stun = [u.strip() for u in os.environ.get("STUN_URLS", "stun:stun.l.google.com:19302").split(",") if u.strip()]
    servers = []
    if stun:
        servers.append({"urls": stun})
    if urls:
        entry = {"urls": urls}
        if user_id is not None:
            user, pwd = _turn_credentials(user_id)
            if user: entry["username"] = user
            if pwd: entry["credential"] = pwd
        else:
            user = os.environ.get("TURN_USER", "").strip()
            pwd = os.environ.get("TURN_PASS", "").strip()
            if user: entry["username"] = user
            if pwd: entry["credential"] = pwd
        servers.append(entry)
    return servers


@app.get("/calls/config")
def calls_config(auth: Auth = Depends(current_auth)):
    return {
        "iceServers": _ice_servers(auth.user_id),
        "max_seconds_default": 300,
        "supported": ["audio", "video"],
        "consent_required": True,
        "recording": False,
    }


@app.post("/calls/request", status_code=201)
def request_call(payload: CallRequestIn, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    child = child_in_family(db, auth.family_id, payload.child_id)
    if not child.user_id:
        raise HTTPException(400, "Figlio senza account utente")
    if payload.type not in ("audio", "video"):
        raise HTTPException(400, "Tipo chiamata non valido")
    expire_calls(db, auth.family_id)
    existing = db.execute(select(CallSession).where(
        CallSession.family_id==auth.family_id, CallSession.child_id==child.id,
        CallSession.status.in_(["pending","accepted"])
    )).scalar_one_or_none()
    if existing:
        raise HTTPException(409, "Esiste già una richiesta/chiamata attiva per questo figlio")
    now = datetime.utcnow()
    max_seconds = max(60, min(int(payload.max_minutes or 5) * 60, 15*60))
    c = CallSession(
        family_id=auth.family_id, child_id=child.id, requested_by=auth.user_id,
        type=payload.type, reason=(payload.reason or "")[:300],
        status="pending", created_at=now, expires_at=now + timedelta(minutes=2), max_seconds=max_seconds,
    )
    db.add(c); db.flush()
    notify(db, child.user_id, f"Richiesta {payload.type}", (payload.reason or "Il genitore richiede una verifica")[:200],
           auth.family_id, kind="call_request", sender_id=auth.user_id, expires_at=c.expires_at,
           data_extra={"call_id": c.id, "call_type": payload.type, "call_status": "pending"})
    audit(db, auth, "call.request", str(c.id), {"type": payload.type, "child_id": child.id})
    db.commit()
    return call_public(c)


@app.get("/calls")
def list_calls(status: str | None = None, child_id: int | None = None, db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    expire_calls(db, auth.family_id)
    db.commit()
    stmt = select(CallSession).where(CallSession.family_id==auth.family_id)
    if not auth.is_admin:
        stmt = stmt.where(CallSession.child_id.in_(visible_child_ids(db, auth)))
    elif child_id is not None:
        child_in_family(db, auth.family_id, child_id)
        stmt = stmt.where(CallSession.child_id==child_id)
    if status:
        stmt = stmt.where(CallSession.status==status)
    rows = db.execute(stmt.order_by(CallSession.created_at.desc(), CallSession.id.desc()).limit(100)).scalars().all()
    out = []
    for c in rows:
        d = call_public(c)
        child = db.get(Child, c.child_id)
        d["child_name"] = child.name if child else ""
        d["requested_by_name"] = db.get(User, c.requested_by).name if c.requested_by and db.get(User, c.requested_by) else ""
        out.append(d)
    return out


@app.get("/calls/{call_id}")
def get_call(call_id: int, db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    expire_calls(db, auth.family_id)
    c = db.execute(select(CallSession).where(CallSession.id==call_id, CallSession.family_id==auth.family_id)).scalar_one_or_none()
    if c is None:
        raise HTTPException(404, "Chiamata non trovata")
    if not auth.is_admin and c.child_id not in visible_child_ids(db, auth):
        raise HTTPException(403, "Non autorizzato")
    db.commit()
    d = call_public(c)
    child = db.get(Child, c.child_id)
    d["child_name"] = child.name if child else ""
    return d


@app.post("/calls/{call_id}/respond")
def respond_call(call_id: int, payload: CallRespondIn, db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    expire_calls(db, auth.family_id)
    c = db.execute(select(CallSession).where(CallSession.id==call_id, CallSession.family_id==auth.family_id)).scalar_one_or_none()
    if c is None:
        raise HTTPException(404, "Chiamata non trovata")
    action = payload.action
    now = datetime.utcnow()

    if action in ("accept","reject"):
        if auth.is_admin or c.child_id not in visible_child_ids(db, auth):
            raise HTTPException(403, "Solo il figlio destinatario può accettare o rifiutare")
        if c.status != "pending":
            raise HTTPException(409, "Richiesta non più in attesa")
        if c.expires_at <= now:
            c.status = "expired"; c.ended_at = now; db.commit()
            raise HTTPException(409, "Richiesta scaduta")
        if action == "accept":
            c.status = "accepted"; c.accepted_at = now; c.consent_at = now
            c.expires_at = now + timedelta(seconds=c.max_seconds + 60) # window for signaling/session
            notify(db, c.requested_by, "Chiamata accettata", f"Il figlio ha accettato la richiesta {c.type}.", auth.family_id, kind="call_status",
                   data_extra={"call_id": c.id, "call_type": c.type, "call_status": "accepted"})
            audit(db, auth, "call.accept", str(c.id))
        else:
            c.status = "rejected"; c.ended_at = now; c.ended_by = auth.user_id
            notify(db, c.requested_by, "Chiamata rifiutata", f"Richiesta {c.type} rifiutata.", auth.family_id, kind="call_status",
                   data_extra={"call_id": c.id, "call_type": c.type, "call_status": "rejected"})
            audit(db, auth, "call.reject", str(c.id))
        db.commit(); return call_public(c)

    if action == "cancel":
        if not auth.is_admin:
            raise HTTPException(403, "Solo l'admin può annullare")
        if c.status not in ("pending","accepted"):
            raise HTTPException(409, "Chiamata non annullabile")
        c.status = "cancelled"; c.ended_at = now; c.ended_by = auth.user_id
        child = db.get(Child, c.child_id)
        if child and child.user_id:
            notify(db, child.user_id, "Chiamata annullata", "Il genitore ha annullato la richiesta.", auth.family_id, kind="call_status",
                   data_extra={"call_id": c.id, "call_type": c.type, "call_status": "cancelled"})
        audit(db, auth, "call.cancel", str(c.id))
        db.commit(); return call_public(c)

    if action == "end":
        if not auth.is_admin and c.child_id not in visible_child_ids(db, auth):
            raise HTTPException(403, "Non autorizzato")
        if c.status not in ("pending","accepted"):
            return call_public(c)
        c.status = "ended"; c.ended_at = now; c.ended_by = auth.user_id
        # notify other side
        if auth.is_admin:
            child = db.get(Child, c.child_id)
            if child and child.user_id:
                notify(db, child.user_id, "Chiamata terminata", "Il genitore ha chiuso la sessione.", auth.family_id, kind="call_status",
                       data_extra={"call_id": c.id, "call_type": c.type, "call_status": "ended"})
        else:
            if c.requested_by:
                notify(db, c.requested_by, "Chiamata terminata", "Il figlio ha chiuso la sessione.", auth.family_id, kind="call_status",
                       data_extra={"call_id": c.id, "call_type": c.type, "call_status": "ended"})
        db.add(CallSignal(call_id=c.id, family_id=auth.family_id, sender_role=auth.role, kind="hangup", payload=""))
        audit(db, auth, "call.end", str(c.id))
        db.commit(); return call_public(c)

    raise HTTPException(400, "Azione non valida")


@app.post("/calls/{call_id}/signal", status_code=201)
def post_signal(call_id: int, payload: SignalIn, db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    expire_calls(db, auth.family_id)
    c = db.execute(select(CallSession).where(CallSession.id==call_id, CallSession.family_id==auth.family_id)).scalar_one_or_none()
    if c is None:
        raise HTTPException(404, "Chiamata non trovata")
    if not auth.is_admin and c.child_id not in visible_child_ids(db, auth):
        raise HTTPException(403, "Non autorizzato")
    if c.status != "accepted":
        raise HTTPException(409, "La chiamata non è attiva/accettata")
    if payload.kind not in ("offer","answer","ice","hangup","ready"):
        raise HTTPException(400, "Tipo segnale non valido")
    db.add(CallSignal(call_id=c.id, family_id=auth.family_id, sender_role=auth.role, kind=payload.kind, payload=(payload.payload or "")[:20000]))
    db.commit()
    return {"ok": True}


@app.get("/calls/{call_id}/signals")
def get_signals(call_id: int, after_id: int = 0, db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    expire_calls(db, auth.family_id)
    c = db.execute(select(CallSession).where(CallSession.id==call_id, CallSession.family_id==auth.family_id)).scalar_one_or_none()
    if c is None:
        raise HTTPException(404, "Chiamata non trovata")
    if not auth.is_admin and c.child_id not in visible_child_ids(db, auth):
        raise HTTPException(403, "Non autorizzato")
    rows = db.execute(select(CallSignal).where(CallSignal.call_id==call_id, CallSignal.id>after_id).order_by(CallSignal.id.asc()).limit(200)).scalars().all()
    db.commit()
    return [{"id":r.id, "sender_role":r.sender_role, "kind":r.kind, "payload":r.payload, "created_at":r.created_at.isoformat()+"Z"} for r in rows]



@app.get("/savings-goals")
def savings_goals(db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    stmt = select(SavingsGoal).where(SavingsGoal.family_id == auth.family_id)
    if not auth.is_admin:
        stmt = stmt.where(SavingsGoal.child_id.in_(visible_child_ids(db, auth)))
    rows = db.execute(stmt.order_by(SavingsGoal.id)).scalars().all()
    out = []
    for g in rows:
        bal = balance_of(db, wallet_for(db, auth.family_id, g.child_id).id)
        pct = min(100, int(bal * 100 / g.target_cents)) if g.target_cents else 0
        out.append({
            "id": g.id, "child_id": g.child_id, "name": g.name,
            "target_cents": g.target_cents, "target_eur": euro(g.target_cents),
            "current_cents": bal, "current_eur": euro(bal), "percent": pct,
        })
    return out


@app.post("/savings-goals", status_code=201)
def create_goal(payload: GoalIn, db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    child = require_own_child(db, auth, payload.child_id)
    target = cents(payload.target_eur)
    if target <= 0:
        raise HTTPException(400, "Obiettivo non valido")
    g = SavingsGoal(family_id=auth.family_id, child_id=child.id, name=payload.name.strip(), target_cents=target)
    db.add(g)
    db.commit()
    return {"id": g.id, "name": g.name, "target_cents": g.target_cents}


@app.exception_handler(IntegrityError)
def integrity_handler(request: Request, exc: IntegrityError):
    return JSONResponse(status_code=409, content={"detail": "Operazione duplicata o non valida"})
