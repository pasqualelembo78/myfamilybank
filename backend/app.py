import asyncio
import base64
import hashlib
import hmac
import json
import os
import re
import secrets
import threading
import time
import urllib.parse
import urllib.request
import uuid
from datetime import datetime, timedelta
from decimal import Decimal, ROUND_HALF_UP
from pathlib import Path

import jwt
from fastapi import Depends, FastAPI, File, Form, Header, HTTPException, Request, UploadFile, WebSocket, WebSocketDisconnect
from fastapi.concurrency import run_in_threadpool
from fastapi.responses import FileResponse, HTMLResponse, JSONResponse, RedirectResponse
from passlib.context import CryptContext
from pydantic import BaseModel
from sqlalchemy import (
    BigInteger, Boolean, Column, DateTime, ForeignKey, Index, Integer, String, Text,
    UniqueConstraint, create_engine, delete, func, or_, select,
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
PUBLIC_API_BASE = os.environ.get("PUBLIC_API_BASE", "https://www.myfamilybank.it/api")
APP_ENV = os.environ.get("APP_ENV", "production").lower()
# Motore multimediale: "livekit" è il predefinito; "webrtc" è il
# fallback (senza ricompilare le app) per test/rollback.
MEDIA_ENGINE = os.environ.get("MEDIA_ENGINE", "livekit").strip().lower()
if MEDIA_ENGINE not in ("livekit", "webrtc"):
    raise RuntimeError("MEDIA_ENGINE deve essere 'livekit' o 'webrtc'")
LIVEKIT_API_KEY = os.environ.get("LIVEKIT_API_KEY", "").strip()
LIVEKIT_API_SECRET = os.environ.get("LIVEKIT_API_SECRET", "").strip()
LIVEKIT_PUBLIC_URL = os.environ.get("LIVEKIT_PUBLIC_URL", "wss://www.myfamilybank.it/livekit")
LIVEKIT_TOKEN_TTL_SECONDS = max(60, int(os.environ.get("LIVEKIT_TOKEN_TTL_SECONDS", "3600")))
if not JWT_SECRET or JWT_SECRET == "change-me" or (APP_ENV != "dev" and len(JWT_SECRET) < 24):
    raise RuntimeError("JWT_SECRET mancante o insicuro. Imposta JWT_SECRET in backend/.env")
PHOTO_DIR = BASE / "data" / "photos"
PHOTO_DIR.mkdir(parents=True, exist_ok=True)
# Gli allegati chat non sono mai serviti da una cartella pubblica: solo
# endpoint autenticati possono restituirli, dopo verifica della famiglia.
CHAT_DIR = BASE / "data" / "chat"
CHAT_DIR.mkdir(parents=True, exist_ok=True)
CHAT_MAX_ATTACHMENT_BYTES = 10 * 1024 * 1024  # 10 MB
CHAT_MAX_BODY_CHARS = 10000
CHAT_ALLOWED_ATTACHMENTS = {
    "jpg": "image/jpeg", "jpeg": "image/jpeg", "png": "image/png",
    "gif": "image/gif", "webp": "image/webp", "pdf": "application/pdf",
    "txt": "text/plain",
}
# Magic bytes: impedisce di rinominare eseguibili/HTML come immagini o PDF.
CHAT_MAGIC = {
    "jpg": (b"\xff\xd8\xff",), "jpeg": (b"\xff\xd8\xff",),
    "png": (b"\x89PNG\r\n\x1a\n",), "gif": (b"GIF87a", b"GIF89a"),
    "webp": (b"RIFF",), "pdf": (b"%PDF-",),
}

engine = create_engine(DATABASE_URL, pool_pre_ping=True, future=True)
SessionLocal = sessionmaker(bind=engine, autoflush=False, expire_on_commit=False, future=True)
Base = declarative_base()
pwd_context = CryptContext(schemes=["bcrypt"], deprecated="auto")

app = FastAPI(title="MyFamilyBank API", version="2.0")


# ───────────────────────── Modelli ─────────────────────────

AFFILIATION_INVIETTA_PERSONA_CENTS = 20 * 100  # 20 MVC per la persona che invita
AFFILIATION_INVIETTA_UTENTE_CENTS = 10 * 100    # 10 MVC per l'utente invitato
AFFILIATION_BONUS_PERSONA = "Bonus affiliazione"
AFFILIATION_BONUS_UTENTE = "Bonus benvenuto"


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
    affiliate_code = Column(String(64), unique=True, nullable=True)
    referrer_id = Column(Integer, ForeignKey("users.id", ondelete="SET NULL"), nullable=True)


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
    __table_args__ = (
        Index("ix_location_child_created", "family_id", "child_id", "created_at"),
    )
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    child_id = Column(Integer, ForeignKey("children.id", ondelete="CASCADE"), nullable=False, index=True)
    lat = Column(String(32), nullable=False)
    lon = Column(String(32), nullable=False)
    accuracy = Column(String(32), nullable=True)
    created_at = Column(DateTime, default=datetime.utcnow, nullable=False)
    # Campi aggiunti con migrazione non distruttiva (vedi _migrate).
    recorded_at = Column(DateTime, nullable=True)      # ora del fix GPS sul dispositivo
    speed_mps = Column(String(32), nullable=True)
    provider = Column(String(32), nullable=True)       # fused|gps|network|manual
    battery_pct = Column(Integer, nullable=True)
    source = Column(String(24), default="device", nullable=False)


class SafeZone(Base):
    __tablename__ = "safe_zones"
    __table_args__ = (
        Index("ix_safe_zone_child", "family_id", "child_id"),
    )
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    child_id = Column(Integer, ForeignKey("children.id", ondelete="CASCADE"), nullable=False, index=True)
    name = Column(String(120), nullable=False)
    lat = Column(String(32), nullable=False)
    lon = Column(String(32), nullable=False)
    radius_m = Column(Integer, default=150, nullable=False)
    enabled = Column(Boolean, default=True, nullable=False)
    notify_enter = Column(Boolean, default=True, nullable=False)
    notify_exit = Column(Boolean, default=True, nullable=False)
    created_at = Column(DateTime, default=datetime.utcnow, nullable=False)
    updated_at = Column(DateTime, default=datetime.utcnow, onupdate=datetime.utcnow, nullable=False)


class GeofenceState(Base):
    __tablename__ = "geofence_states"
    __table_args__ = (UniqueConstraint("zone_id", "child_id", name="uq_geofence_state"),)
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    child_id = Column(Integer, ForeignKey("children.id", ondelete="CASCADE"), nullable=False, index=True)
    zone_id = Column(Integer, ForeignKey("safe_zones.id", ondelete="CASCADE"), nullable=False)
    inside = Column(Boolean, default=False, nullable=False)
    since = Column(DateTime, default=datetime.utcnow, nullable=False)
    updated_at = Column(DateTime, default=datetime.utcnow, onupdate=datetime.utcnow, nullable=False)
    confirmations = Column(Integer, default=0, nullable=False)


class GeofenceEvent(Base):
    __tablename__ = "geofence_events"
    __table_args__ = (
        UniqueConstraint("zone_id", "child_id", "kind", "created_at", name="uq_geofence_event"),
        Index("ix_geofence_child_created", "family_id", "child_id", "created_at"),
    )
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    child_id = Column(Integer, ForeignKey("children.id", ondelete="CASCADE"), nullable=False, index=True)
    zone_id = Column(Integer, ForeignKey("safe_zones.id", ondelete="CASCADE"), nullable=False)
    kind = Column(String(16), nullable=False)  # enter|exit
    lat = Column(String(32), nullable=True)
    lon = Column(String(32), nullable=True)
    accuracy = Column(String(32), nullable=True)
    notified = Column(Boolean, default=False, nullable=False)
    created_at = Column(DateTime, default=datetime.utcnow, nullable=False)


class LocationSharingState(Base):
    __tablename__ = "location_sharing_states"
    __table_args__ = (UniqueConstraint("child_id", name="uq_sharing_child"),)
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    child_id = Column(Integer, ForeignKey("children.id", ondelete="CASCADE"), nullable=False, index=True)
    enabled = Column(Boolean, default=False, nullable=False)
    permission = Column(String(24), default="unknown", nullable=False)  # granted|denied|restricted|unknown
    gps_enabled = Column(Boolean, default=False, nullable=False)
    service_running = Column(Boolean, default=False, nullable=False)
    last_error = Column(Text, default="", nullable=False)
    updated_at = Column(DateTime, default=datetime.utcnow, onupdate=datetime.utcnow, nullable=False)


class EmergencyContact(Base):
    """Contatto emergenza configurato dal genitore (NULL child_id = tutta la famiglia)."""
    __tablename__ = "emergency_contacts"
    __table_args__ = (Index("ix_emergency_contact_family_child", "family_id", "child_id"),)
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    child_id = Column(Integer, ForeignKey("children.id", ondelete="CASCADE"), nullable=True, index=True)
    name = Column(String(120), nullable=False)
    phone = Column(String(40), nullable=False)
    relation = Column(String(80), default="", nullable=False)
    notes = Column(String(300), default="", nullable=False)
    created_by = Column(Integer, ForeignKey("users.id", ondelete="SET NULL"), nullable=True)
    created_at = Column(DateTime, default=datetime.utcnow, nullable=False)
    updated_at = Column(DateTime, default=datetime.utcnow, onupdate=datetime.utcnow, nullable=False)


class SafetyCheckIn(Base):
    """Check-in 'sono al sicuro' del figlio; la posizione è allegata solo se già condivisa."""
    __tablename__ = "safety_check_ins"
    __table_args__ = (Index("ix_checkin_family_child_created", "family_id", "child_id", "created_at"),)
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    child_id = Column(Integer, ForeignKey("children.id", ondelete="CASCADE"), nullable=False, index=True)
    message = Column(String(300), default="", nullable=False)
    lat = Column(String(24), nullable=True)
    lon = Column(String(24), nullable=True)
    location_at = Column(DateTime, nullable=True)
    status = Column(String(16), default="ok", nullable=False)  # ok|acknowledged
    acknowledged_by = Column(Integer, ForeignKey("users.id", ondelete="SET NULL"), nullable=True)
    acknowledged_at = Column(DateTime, nullable=True)
    created_at = Column(DateTime, default=datetime.utcnow, nullable=False)


class SosAlert(Base):
    """Allarme SOS del figlio, con presa in carico e chiusura da parte del genitore."""
    __tablename__ = "sos_alerts"
    __table_args__ = (Index("ix_sos_family_child_created", "family_id", "child_id", "created_at"),)
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    child_id = Column(Integer, ForeignKey("children.id", ondelete="CASCADE"), nullable=False, index=True)
    message = Column(String(300), default="", nullable=False)
    lat = Column(String(24), nullable=True)
    lon = Column(String(24), nullable=True)
    location_at = Column(DateTime, nullable=True)
    status = Column(String(16), default="active", nullable=False)  # active|acknowledged|resolved
    acknowledged_by = Column(Integer, ForeignKey("users.id", ondelete="SET NULL"), nullable=True)
    acknowledged_at = Column(DateTime, nullable=True)
    resolved_by = Column(Integer, ForeignKey("users.id", ondelete="SET NULL"), nullable=True)
    resolved_at = Column(DateTime, nullable=True)
    resolution_note = Column(String(300), default="", nullable=False)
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


class PaymentTopup(Base):
    """Ricarica reale del wallet genitore, convertita in MVC dopo conferma."""
    __tablename__ = "payment_topups"
    __table_args__ = (
        UniqueConstraint("family_id", "idempotency_key", name="uq_payment_topup_idem"),
        Index("ix_payment_topup_family_created", "family_id", "created_at"),
        Index("ix_payment_topup_provider_ref", "provider", "provider_ref"),
    )
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    user_id = Column(Integer, ForeignKey("users.id", ondelete="SET NULL"), nullable=True, index=True)
    amount_eur_cents = Column(Integer, nullable=False)
    mvc_cents = Column(Integer, nullable=False)
    rate_mvc_per_eur = Column(Integer, default=100, nullable=False)
    provider = Column(String(32), nullable=False)   # manual_cash|bank_transfer|paypal|stripe
    status = Column(String(24), default="pending", nullable=False)  # pending|confirmed|failed|canceled
    provider_ref = Column(String(200), default="", nullable=False)
    checkout_url = Column(Text, default="", nullable=False)
    note = Column(String(300), default="", nullable=False)
    idempotency_key = Column(String(120), nullable=True)
    created_at = Column(DateTime, default=datetime.utcnow, nullable=False)
    updated_at = Column(DateTime, default=datetime.utcnow, onupdate=datetime.utcnow, nullable=False)
    confirmed_at = Column(DateTime, nullable=True)


class VirtualGrant(Base):
    """Grant esplicito di MVC virtuali sul saldo genitore (budget familiare). Non è un pagamento reale."""
    __tablename__ = "virtual_grants"
    __table_args__ = (
        Index("ix_virtual_grant_family_created", "family_id", "created_at"),
    )
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    amount_mvc_cents = Column(Integer, nullable=False)
    reason = Column(String(300), nullable=True)
    status = Column(String(16), default="granted", nullable=False)
    idempotency_key = Column(String(120), unique=True, nullable=True)
    created_at = Column(DateTime, default=datetime.utcnow, nullable=False)
    created_by = Column(Integer, ForeignKey("users.id", ondelete="SET NULL"), nullable=True)


class ExternalPaymentRecord(Base):
    """Registrazione manuale di un pagamento reale esterno (es. PayPal P2P). NON verificata, NON muove MVC."""
    __tablename__ = "external_payment_records"
    __table_args__ = (
        Index("ix_external_payment_family_child", "family_id", "child_id", "created_at"),
    )
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    child_id = Column(Integer, ForeignKey("children.id", ondelete="CASCADE"), nullable=False, index=True)
    amount_eur_cents = Column(Integer, nullable=False)
    mvc_equivalent_cents = Column(Integer, nullable=False)
    method = Column(String(40), default="paypal_manual", nullable=False)
    payer_label = Column(String(200), nullable=True)      # es. email/handle PayPal genitore (dato opzionale)
    recipient_label = Column(String(200), nullable=True)  # es. email/handle PayPal figlio
    reference = Column(String(200), nullable=True)
    note = Column(String(500), nullable=True)
    status = Column(String(32), default="declared_unverified", nullable=False)
    idempotency_key = Column(String(120), unique=True, nullable=True)
    created_at = Column(DateTime, default=datetime.utcnow, nullable=False)
    created_by = Column(Integer, ForeignKey("users.id", ondelete="SET NULL"), nullable=True)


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


class CallConsent(Base):
    """Consensi una-tantum separati per chiamate audio, ascolto ambientale e video.

    Non sostituisce i permessi Android: `permissions_granted` viene aggiornato
    solo dall'app User dopo che il sistema operativo ha concesso microfono/camera.
    """
    __tablename__ = "call_consents"
    __table_args__ = (UniqueConstraint("child_id", name="uq_call_consent_child"),)
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    child_id = Column(Integer, ForeignKey("children.id", ondelete="CASCADE"), nullable=False, index=True)
    enabled = Column(Boolean, default=False, nullable=False)
    audio = Column(Boolean, default=True, nullable=False)
    ambient = Column(Boolean, default=False, nullable=False)
    video = Column(Boolean, default=True, nullable=False)
    permissions_granted = Column(Boolean, default=False, nullable=False)
    granted_at = Column(DateTime, nullable=True)
    revoked_at = Column(DateTime, nullable=True)
    updated_at = Column(DateTime, default=datetime.utcnow, onupdate=datetime.utcnow, nullable=False)


class MediaToken(Base):
    """Token LiveKit temporanei emessi esclusivamente dal backend.

    Ogni token è associato all'utente/famiglia e (se presente) alla
    chiamata di riferimento. La revoca è possibile solo tramite il
    backend (es. quando la chiamata termina).
    """
    __tablename__ = "media_tokens"
    id = Column(Integer, primary_key=True)
    jti = Column(String, unique=True, nullable=False)
    user_id = Column(Integer, ForeignKey("users.id", ondelete="CASCADE"), nullable=False)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False)
    call_id = Column(Integer, ForeignKey("call_sessions.id", ondelete="SET NULL"), nullable=True)
    kind = Column(String(16), nullable=False)  # audio|video|ambient
    revoked = Column(Boolean, default=False, nullable=False)
    created_at = Column(DateTime, default=datetime.utcnow, nullable=False)
    expires_at = Column(DateTime, nullable=False)



# ───────────────────────── MyFamily Chat ─────────────────────────

class ChatConversation(Base):
    """Conversazione privata (genitore-figlio / membro-membro) o gruppo familiare."""
    __tablename__ = "chat_conversations"
    __table_args__ = (
        Index("uq_chat_direct_key", "direct_key", unique=True),
        Index("uq_chat_system_key", "system_key", unique=True),
        Index("ix_chat_conversations_family", "family_id", "active"),
    )
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    kind = Column(String(16), default="direct", nullable=False)  # direct | group
    name = Column(String(120), nullable=True)
    direct_key = Column(String(64), nullable=True)   # "min:max", univoco per coppia
    system_key = Column(String(64), nullable=True)  # es. family_group:<family_id>
    created_by = Column(Integer, ForeignKey("users.id", ondelete="SET NULL"), nullable=True)
    active = Column(Boolean, default=True, nullable=False)
    created_at = Column(DateTime, default=datetime.utcnow, nullable=False)


class ChatParticipant(Base):
    __tablename__ = "chat_participants"
    __table_args__ = (
        UniqueConstraint("conversation_id", "user_id", name="uq_chat_participant"),
        Index("ix_chat_participant_user", "user_id", "conversation_id"),
    )
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    conversation_id = Column(Integer, ForeignKey("chat_conversations.id", ondelete="CASCADE"), nullable=False, index=True)
    user_id = Column(Integer, ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True)
    joined_at = Column(DateTime, default=datetime.utcnow, nullable=False)
    last_read_message_id = Column(Integer, default=0, nullable=False)
    last_read_at = Column(DateTime, nullable=True)


class ChatMessage(Base):
    __tablename__ = "chat_messages"
    __table_args__ = (Index("ix_chat_messages_conv_id", "conversation_id", "id"),)
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    conversation_id = Column(Integer, ForeignKey("chat_conversations.id", ondelete="CASCADE"), nullable=False, index=True)
    sender_id = Column(Integer, ForeignKey("users.id", ondelete="SET NULL"), nullable=True)
    # Snapshot: se l'utente viene eliminato, la cronologia resta leggibile.
    sender_name = Column(String(120), default="", nullable=False)
    body = Column(Text, default="", nullable=False)
    attachment_path = Column(String(300), nullable=True)
    attachment_name = Column(String(200), nullable=True)
    attachment_type = Column(String(100), nullable=True)
    attachment_size = Column(Integer, default=0, nullable=False)
    created_at = Column(DateTime, default=datetime.utcnow, nullable=False)


class ChatReceipt(Base):
    __tablename__ = "chat_receipts"
    __table_args__ = (
        UniqueConstraint("message_id", "user_id", name="uq_chat_receipt"),
        Index("ix_chat_receipt_user", "user_id", "id"),
    )
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    message_id = Column(Integer, ForeignKey("chat_messages.id", ondelete="CASCADE"), nullable=False, index=True)
    user_id = Column(Integer, ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True)
    read_at = Column(DateTime, default=datetime.utcnow, nullable=False)


class ChatPermission(Base):
    """Autorizzazioni chat decise dall'admin: can_chat=false blocca l'utente."""
    __tablename__ = "chat_permissions"
    __table_args__ = (UniqueConstraint("family_id", "user_id", name="uq_chat_permission_user"),)
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    user_id = Column(Integer, ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True)
    can_chat = Column(Boolean, default=True, nullable=False)
    peer_chat = Column(Boolean, default=False, nullable=False)  # figlio ↔ figlio
    updated_by = Column(Integer, ForeignKey("users.id", ondelete="SET NULL"), nullable=True)
    updated_at = Column(DateTime, default=datetime.utcnow, onupdate=datetime.utcnow, nullable=False)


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
        # Il consenso ambientale resta distinto dal vecchio consenso alle chiamate audio.
        "ALTER TABLE call_consents ADD COLUMN IF NOT EXISTS ambient BOOLEAN NOT NULL DEFAULT FALSE",
        # GPS: migrazioni additive, i dati esistenti restano invariati.
        "ALTER TABLE location_pings ADD COLUMN IF NOT EXISTS recorded_at TIMESTAMP NULL",
        "ALTER TABLE location_pings ADD COLUMN IF NOT EXISTS speed_mps VARCHAR(32) NULL",
        "ALTER TABLE location_pings ADD COLUMN IF NOT EXISTS provider VARCHAR(32) NULL",
        "ALTER TABLE location_pings ADD COLUMN IF NOT EXISTS battery_pct INTEGER NULL",
        "ALTER TABLE location_pings ADD COLUMN IF NOT EXISTS source VARCHAR(24) NOT NULL DEFAULT 'device'",
        "CREATE INDEX IF NOT EXISTS ix_location_child_created ON location_pings (family_id, child_id, created_at)",
        "CREATE INDEX IF NOT EXISTS ix_safe_zone_child ON safe_zones (family_id, child_id)",
        "CREATE INDEX IF NOT EXISTS ix_geofence_child_created ON geofence_events (family_id, child_id, created_at)",
        # Chat: indici idempotenti, le tabelle vengono create da create_all.
        # Limiti per app con finestra oraria opzionale (start_minute/end_minute).
        "ALTER TABLE app_usage_limits ADD COLUMN IF NOT EXISTS start_minute INTEGER NULL",
        "ALTER TABLE app_usage_limits ADD COLUMN IF NOT EXISTS end_minute INTEGER NULL",
        # Affiliazione: codice personale e referente permanente per utente.
        "ALTER TABLE users ADD COLUMN IF NOT EXISTS affiliate_code VARCHAR(64)",
        "ALTER TABLE users ADD COLUMN IF NOT EXISTS referrer_id INTEGER",
        "CREATE UNIQUE INDEX IF NOT EXISTS ux_users_affiliate_code ON users (affiliate_code)",
        "CREATE INDEX IF NOT EXISTS ix_chat_msg_family_created ON chat_messages (family_id, created_at)",
        "CREATE INDEX IF NOT EXISTS ix_chat_recipient ON chat_participants (family_id, user_id)",
        # Sicurezza: contatti emergenza, check-in e SOS (tabelle create da create_all).
        "CREATE INDEX IF NOT EXISTS ix_emergency_contact_family_child ON emergency_contacts (family_id, child_id)",
        "CREATE INDEX IF NOT EXISTS ix_checkin_family_child_created ON safety_check_ins (family_id, child_id, created_at)",
        "CREATE INDEX IF NOT EXISTS ix_sos_family_child_created ON sos_alerts (family_id, child_id, created_at)",
        # Pagamenti: ricariche reali del wallet genitore.
        "CREATE INDEX IF NOT EXISTS ix_payment_topup_family_created ON payment_topups (family_id, created_at)",
        "ALTER TABLE gift_cards ADD COLUMN IF NOT EXISTS code VARCHAR(64)",
        "CREATE INDEX IF NOT EXISTS ix_payment_topup_provider_ref ON payment_topups (provider, provider_ref)",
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


def current_auth(authorization: str | None = Header(default=None), db: Session = Depends(get_db)) -> Auth:
    if not authorization or not authorization.lower().startswith("bearer "):
        raise HTTPException(401, "Token mancante")
    try:
        payload = jwt.decode(authorization.split(" ", 1)[1], JWT_SECRET, algorithms=["HS256"])
        user_id = int(payload["sub"])
    except Exception:
        raise HTTPException(401, "Token non valido o scaduto")
    # Il token resta firmato anche dopo la cancellazione: verifichiamo che
    # l'utente esista ancora, così i vecchi token diventano inutilizzabili.
    user = db.get(User, user_id)
    if not user or not user.active:
        raise HTTPException(401, "Account non disponibile")
    return Auth(user.id, user.family_id, user.role, user.name)


def admin_only(auth: Auth = Depends(current_auth)) -> Auth:
    if not auth.is_admin:
        raise HTTPException(403, "Operazione riservata agli amministratori")
    return auth


def cents(value: float | int | str) -> int:
    return int((Decimal(str(value)) * 100).quantize(Decimal("1"), rounding=ROUND_HALF_UP))


def fmt_mvc(c: int) -> str:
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
        except Exception as e:
            print('[FCM] access token error: ' + str(e))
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


def _send_fcm_one(token: str, title: str, body: str, data: dict | None) -> str:
    try:
        access = _fcm_access_token()
        project = os.environ.get("FCM_PROJECT_ID", "").strip()
        if access and project:
            data_payload = {str(k): str(v) for k, v in (data or {}).items()}
            data_payload.setdefault("title", title)
            data_payload.setdefault("body", body)
            payload = json.dumps({
                "message": {
                    "token": token,
                    "data": data_payload,
                    "android": {
                        "priority": "HIGH",
                    },
                }
            }).encode()
            req = urllib.request.Request(
                "https://fcm.googleapis.com/v1/projects/" + urllib.parse.quote(project) + "/messages:send",
                data=payload,
                headers={"Authorization": "Bearer " + access, "Content-Type": "application/json"})
            try:
                urllib.request.urlopen(req, timeout=10).read()
                return "ok"
            except urllib.error.HTTPError as e:
                err = e.read().decode("utf-8", "ignore")
                if e.code in (400, 404) and any(x in err for x in ("UNREGISTERED", "INVALID_ARGUMENT", "NOT_FOUND")):
                    print(f"[FCM] token invalido ({e.code}): {err[:220]}")
                    return "invalid"
                print(f"[FCM] v1 send failed code={e.code} body={err[:300]}")
                return "error"
        server_key = os.environ.get("FCM_SERVER_KEY", "").strip()
        if not server_key:
            print("[FCM] skip: nessuna credenziale FCM configurata")
            return "skip"
        data_payload = {str(k): str(v) for k, v in (data or {}).items()}
        data_payload.setdefault("title", title)
        data_payload.setdefault("body", body)
        payload = json.dumps({
            "to": token,
            "priority": "high",
            "data": data_payload,
        }).encode()
        req = urllib.request.Request(
            "https://fcm.googleapis.com/fcm/send", data=payload,
            headers={"Authorization": "key=" + server_key, "Content-Type": "application/json"})
        try:
            raw = urllib.request.urlopen(req, timeout=10).read().decode("utf-8", "ignore")
            parsed = json.loads(raw) if raw else {}
            if parsed.get("failure") == 1:
                results = parsed.get("results") or []
                err = (results[0] or {}).get("error", "") if results else ""
                if err in ("NotRegistered", "InvalidRegistration", "MismatchSenderId"):
                    print(f"[FCM] token legacy invalido: {err}")
                    return "invalid"
                print(f"[FCM] legacy send failure: {raw[:300]}")
                return "error"
            return "ok"
        except urllib.error.HTTPError as e:
            err = e.read().decode("utf-8", "ignore")
            print(f"[FCM] legacy send failed code={e.code} body={err[:300]}")
            return "error"
    except Exception as e:
        print(f"[FCM] send exception: {e}")
        return "error"


def _push_to_user_async(user_id: int, token: str, title: str, body: str, data: dict | None):
    res = _send_fcm_one(token, title, body, data)
    if res == "invalid":
        try:
            db = SessionLocal()
            try:
                db.execute(delete(DeviceToken).where(DeviceToken.token == token))
                db.commit()
                print(f"[FCM] token invalido rimosso user_id={user_id}")
            finally:
                db.close()
        except Exception as e:
            print(f"[FCM] cleanup token fallito: {e}")
    elif res == "error":
        print(f"[FCM] push errore user_id={user_id} token={token[:12]}...")


def push_to_user(db: Session, user_id: int, title: str, body: str, data: dict | None = None):
    tokens = db.execute(select(DeviceToken.token).where(DeviceToken.user_id == user_id)).scalars().all()
    if not tokens:
        print(f"[FCM] nessun token per user_id={user_id} kind={(data or {}).get('kind', '')}")
        return
    for tok in tokens:
        threading.Thread(target=_push_to_user_async, args=(user_id, tok, title, body, data), daemon=True).start()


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

def _consent_for(db: Session, child_id: int, create: bool = False) -> CallConsent | None:
    row = db.execute(select(CallConsent).where(CallConsent.child_id == child_id)).scalar_one_or_none()
    if row is None and create:
        child = db.get(Child, child_id)
        row = CallConsent(family_id=child.family_id, child_id=child_id)
        db.add(row); db.flush()
    return row


def consent_public(c: CallConsent | None, child_id: int = 0) -> dict:
    if c is None:
        return {"child_id": child_id, "enabled": False, "audio": True, "ambient": False, "video": True,
                "permissions_granted": False, "granted_at": None, "revoked_at": None,
                "updated_at": None, "mode": "one_time"}
    return {
        "child_id": c.child_id, "enabled": c.enabled, "audio": c.audio,
        "ambient": c.ambient, "video": c.video,
        "permissions_granted": c.permissions_granted,
        "granted_at": c.granted_at.isoformat() + "Z" if c.granted_at else None,
        "revoked_at": c.revoked_at.isoformat() + "Z" if c.revoked_at else None,
        "updated_at": c.updated_at.isoformat() + "Z",
        "mode": "one_time",
    }


def call_can_auto_accept(c: CallConsent | None, call_type: str) -> bool:
    if c is None:
        return False
    # Ogni modalità richiede il proprio consenso esplicito una-tantum.
    media_allowed = c.audio if call_type == "audio" else (c.ambient if call_type == "ambient" else c.video)
    return bool(c.enabled and c.permissions_granted and media_allowed)


def expire_calls(db: Session, family_id: int | None = None):
    now = datetime.utcnow()
    q = select(CallSession).where(CallSession.status.in_(["pending", "accepted"]))
    if family_id:
        q = q.where(CallSession.family_id == family_id)
    ended_ids = []
    for c in db.execute(q).scalars().all():
        if c.status == "pending" and c.expires_at <= now:
            c.status = "expired"; c.ended_at = now
            ended_ids.append(c.id)
            db.flush()
        elif c.status == "accepted":
            start = c.accepted_at or c.created_at
            if (now - start).total_seconds() > c.max_seconds + 30:
                c.status = "ended"; c.ended_at = now
                ended_ids.append(c.id)
                db.flush()
    if ended_ids:
        revoke_media_tokens_for_call(db, ended_ids)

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
    invite_code: str | None = None


class LoginIn(BaseModel):
    identifier: str
    secret: str


class MemberIn(BaseModel):
    name: str
    username: str
    pin: str
    avatar: str = "👦"


class MemberUpdateIn(BaseModel):
    name: str | None = None
    username: str | None = None
    pin: str | None = None
    avatar: str | None = None


class TransactionIn(BaseModel):
    child_id: int
    amount_eur: float
    kind: str = "credit"
    reason: str = "Operazione amministrativa"
    idempotency_key: str | None = None


class ActivityIn(BaseModel):
    name: str
    description: str = ""
    reward_eur: float | None = None
    reward_mvc: int | None = None
    frequency: str = "giornaliera"
    due_date: str | None = None
    verification: str = "foto_facoltativa"  # nessuna|foto_facoltativa|foto_obbligatoria|videochiamata|manuale
    child_ids: list[int] = []


class DailyActivitiesIn(BaseModel):
    child_ids: list[int] = []


class ActivityLimitIn(BaseModel):
    daily_limit_mvc: int  # 0 = nessun limite


class ActivityUpdateIn(BaseModel):
    name: str | None = None
    description: str | None = None
    reward_eur: float | None = None
    reward_mvc: int | None = None
    frequency: str | None = None
    due_date: str | None = None
    verification: str | None = None
    child_ids: list[int] | None = None
    active: bool | None = None


class GoalIn(BaseModel):
    child_id: int
    name: str
    target_eur: float | None = None
    target_mvc: int | None = None


class GoalUpdateIn(BaseModel):
    child_id: int | None = None
    name: str | None = None
    target_eur: float | None = None
    target_mvc: int | None = None


class RewardIn(BaseModel):
    name: str
    description: str = ""
    price_eur: float | None = None
    price_mvc: int | None = None
    available: int = 1
    allowed_child_id: int | None = None


class RewardUpdateIn(BaseModel):
    name: str | None = None
    description: str | None = None
    price_eur: float | None = None
    price_mvc: int | None = None
    available: int | None = None
    allowed_child_id: int | None = None
    allowed_child_id_present: bool = False


class MessageIn(BaseModel):
    child_id: int
    message: str
    expires_hours: int = 24


class DeviceTokenIn(BaseModel):
    token: str = ""
    platform: str = "android"
    fcm_token: str = ""
    registration_token: str = ""

    def resolved_token(self) -> str:
        for v in (self.token, self.fcm_token, self.registration_token):
            t = (v or "").strip()
            if t:
                return t
        return ""


class CallRequestIn(BaseModel):
    child_id: int
    type: str  # audio|video|ambient (each requires its own one-time media consent)
    reason: str = ""
    max_minutes: int = 5


class CallRespondIn(BaseModel):
    action: str  # accept|reject|cancel|end


class CallConsentIn(BaseModel):
    child_id: int
    enabled: bool
    audio: bool = True
    ambient: bool = False
    video: bool = True
    permissions_granted: bool = False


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
    recorded_at: str | None = None      # ISO-8601 dal dispositivo
    speed_mps: float | None = None
    provider: str | None = None
    battery_pct: int | None = None
    source: str | None = None           # device|manual|offline_sync


class SharingStateIn(BaseModel):
    child_id: int
    enabled: bool
    permission: str = "unknown"         # granted|denied|restricted|unknown
    gps_enabled: bool = False
    service_running: bool = False
    last_error: str = ""


class SafeZoneIn(BaseModel):
    child_id: int
    name: str
    lat: float
    lon: float
    radius_m: int = 150
    enabled: bool = True
    notify_enter: bool = True
    notify_exit: bool = True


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


class EmergencyContactIn(BaseModel):
    name: str
    phone: str
    relation: str = ""
    notes: str = ""
    child_id: int | None = None  # NULL = visibile a tutta la famiglia


class SafetySignalIn(BaseModel):
    child_id: int
    message: str = ""
    include_location: bool = True


class SosUpdateIn(BaseModel):
    action: str  # acknowledge|resolve
    note: str = ""


class PaymentTopupIn(BaseModel):
    amount_eur: float | int | str
    provider: str = "manual_cash"  # manual_cash|bank_transfer|paypal|stripe
    note: str = ""
    idempotency_key: str | None = None


class PaymentConfirmIn(BaseModel):
    provider_ref: str = ""
    note: str = ""


class PaymentTransferIn(BaseModel):
    child_id: int
    amount_mvc_cents: int
    idempotency_key: str | None = None


class GiftCardRedeemIn(BaseModel):
    code: str


class PartnerPaymentIn(BaseModel):
    partner_id: int
    amount_mvc_cents: int


class VirtualGrantIn(BaseModel):
    amount_mvc_cents: int
    reason: str | None = None
    idempotency_key: str | None = None


class ExternalPaymentRecordIn(BaseModel):
    child_id: int
    amount_eur_cents: int
    payer_label: str | None = None
    recipient_label: str | None = None
    reference: str | None = None
    note: str | None = None
    idempotency_key: str | None = None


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


def _new_affiliate_code(db: Session) -> str:
    while True:
        code = "MFB-" + secrets.token_hex(4).upper()
        if db.execute(select(User).where(User.affiliate_code == code)).scalar_one_or_none() is None:
            return code


def _user_wallet_id(db: Session, user) -> int | None:
    if user is None or user.role != "child":
        return None
    row = db.execute(select(Wallet.id).where(Wallet.child_id == user.id)).scalar_one_or_none()
    return row[0] if row else None


@app.post("/auth/register")
def register(payload: RegisterIn, db: Session = Depends(get_db)):
    email = payload.email.strip().lower()
    if db.execute(select(User).where(User.email == email)).scalar_one_or_none():
        raise HTTPException(409, "Email già registrata")
    invite_code = (payload.invite_code or "").strip() or None
    inviter = None
    if invite_code:
        inviter = db.execute(
            select(User).where(User.affiliate_code == invite_code)).scalar_one_or_none()
        if inviter is None:
            raise HTTPException(400, "Codice affiliato non valido")
        if db.execute(select(User).where(User.referrer_id == inviter.id)).scalar_one_or_none():
            raise HTTPException(409, "Codice affiliato già utilizzato")
        if (payload.email and payload.email.strip().lower() == inviter.email) or \
           (payload.child_username and (payload.child_username or "").strip().lower() == (inviter.username or "").lower()):
            raise HTTPException(400, "Auto-affiliazione non consentita")
    family = Family(name=payload.family_name.strip())
    db.add(family)
    db.flush()
    admin = User(
        family_id=family.id, role="admin", name=payload.admin_name.strip(),
        email=email, password_hash=hash_secret(payload.password),
        pin_hash=hash_secret(payload.pin) if payload.pin else None,
    )
    admin.affiliate_code = _new_affiliate_code(db)
    db.add(admin)
    db.flush()

    child_id = None
    child = None
    invitee_user = None
    if payload.child_name:
        username = (payload.child_username or payload.child_name.strip().lower().replace(" ", ".")).strip().lower()
        if db.execute(select(User).where(func.lower(User.username) == username)).scalar_one_or_none():
            raise HTTPException(409, "Username figlio già usato")
        cu = User(
            family_id=family.id, role="child", name=payload.child_name.strip(),
            username=username,
            pin_hash=hash_secret(payload.child_pin or "1234"),
        )
        cu.affiliate_code = _new_affiliate_code(db)
        db.add(cu)
        db.flush()
        child = Child(family_id=family.id, user_id=cu.id, name=cu.name)
        db.add(child)
        db.flush()
        db.add(Wallet(family_id=family.id, child_id=child.id))
        child_id = child.id
        invitee_user = cu

    # Associazione permanente al referente (se il codice affiliato è stato usato).
    invitee = invitee_user if invitee_user is not None else admin
    if inviter is not None and invitee is not None and invitee.id != inviter.id:
        invitee.referrer_id = inviter.id

    try:
        db.commit()
    except IntegrityError:
        db.rollback()
        raise HTTPException(409, "Dati già presenti")

    # Accredito automatico: 20 MVC al referente, 10 MVC all'invitato.
    # Le due operazioni sono atomiche (una transazione).
    if inviter is not None and invitee is not None:
        try:
            inv_auth = Auth(user_id=inviter.id, family_id=family.id, role=inviter.role, name=inviter.name)
            te_auth = Auth(user_id=invitee.id, family_id=family.id, role=invitee.role, name=invitee.name)
            inv_w = None
            te_w = None
            inv_w = _affiliation_wallet_id(db, inviter)
            te_w = _affiliation_wallet_id(db, invitee)
            if inv_w is not None and te_w is not None:
                inv_wallet = db.get(Wallet, inv_w)
                te_wallet = db.get(Wallet, te_w)
                add_ledger(db, inv_auth, inv_wallet, inviter.id,
                           AFFILIATION_INVIETTA_PERSONA_CENTS, "credit",
                           AFFILIATION_BONUS_PERSONA,
                           idem=f"affiliation:inviter:{inviter.id}")
                add_ledger(db, te_auth, te_wallet, invitee.id,
                           AFFILIATION_INVIETTA_UTENTE_CENTS, "credit",
                           AFFILIATION_BONUS_UTENTE,
                           idem=f"affiliation:invitee:{invitee.id}")
                db.commit()
        except Exception:
            db.rollback()
            raise

    return {
        "token": token_for(admin),
        "family": {"id": family.id, "name": family.name},
        "user": user_payload(admin),
        "child_id": child_id,
        "api_base": PUBLIC_API_BASE,
    }


def find_user_by_credentials(db: Session, identifier: str, secret: str):
    """Trova l'utente attivo il cui identificatore e password/PIN corrispondono.

    Uno stesso identificatore può essere email di un admin e username di un
    figlio: in quel caso sceglie chi ha la password giusta, evitando il
    MultipleResultsFound che produceva HTTP 500.
    """
    ident = identifier.strip().lower()
    candidates = db.execute(
        select(User).where(
            (func.lower(User.email) == ident) | (func.lower(User.username) == ident),
            User.active.is_(True),
        )
    ).scalars().all()
    candidates.sort(key=lambda u: (0 if (u.email or "").lower() == ident else 1, u.id))
    for candidate in candidates:
        secret_hash = candidate.password_hash or candidate.pin_hash
        if secret_hash and verify_secret(secret, secret_hash):
            return candidate
    return None


@app.post("/auth/login")
def login(payload: LoginIn, request: Request, db: Session = Depends(get_db)):
    ident = payload.identifier.strip().lower()
    key = f"{ident}:{request.client.host if request.client else 'unknown'}"
    check_login_limit(key)
    user = find_user_by_credentials(db, ident, payload.secret)
    if user is None:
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


def _delete_account_data(db: Session, user: User):
    """Cancella l'account e tutti i dati collegati.

    Un admin cancella l'intera famiglia (tutte le tabelle hanno FK con
    ON DELETE CASCADE). Un figlio cancella solo il proprio profilo e i
    suoi dati (le tabelle con child_id hanno CASCADE).
    """
    if user.role == "admin":
        fam = db.get(Family, user.family_id)
        if fam is not None:
            db.delete(fam)
    else:
        child = db.execute(
            select(Child).where(Child.family_id == user.family_id, Child.user_id == user.id)
        ).scalar_one_or_none()
        if child is not None:
            db.delete(child)
        db.delete(user)
    db.commit()


@app.delete("/account")
def delete_account(auth: Auth = Depends(current_auth), db: Session = Depends(get_db)):
    """Cancellazione account dall'interno dell'app (richiesta Google Play)."""
    user = db.get(User, auth.user_id)
    if not user:
        raise HTTPException(401, "Account non disponibile")
    _delete_account_data(db, user)
    return {"deleted": True, "message": "Account e dati cancellati"}


WEB_DELETE_PAGE = "https://www.myfamilybank.it/delete-account.html"
WEB_DELETED_PAGE = "https://www.myfamilybank.it/account-deleted.html"


@app.post("/account/delete-web")
def delete_account_web(
    request: Request,
    identifier: str = Form(...),
    secret: str = Form(...),
    db: Session = Depends(get_db),
):
    """Cancellazione account dal sito web: verifica le credenziali e redirects."""
    ident = identifier.strip().lower()
    key = f"delete:{ident}:{request.client.host if request.client else 'unknown'}"
    check_login_limit(key)
    user = find_user_by_credentials(db, ident, secret)
    if user is None:
        login_failed(key)
        return RedirectResponse(WEB_DELETE_PAGE + "?error=credentials", status_code=303)
    try:
        _delete_account_data(db, user)
    except Exception:
        db.rollback()
        return RedirectResponse(WEB_DELETE_PAGE + "?error=server", status_code=303)
    login_ok(key)
    return RedirectResponse(WEB_DELETED_PAGE, status_code=303)


def _family_settings(fam: Family) -> dict:
    try:
        data = json.loads(fam.settings_json or "{}")
        if not isinstance(data, dict):
            data = {}
    except Exception:
        data = {}
    # Default per app di test: 100 MVC disponibili per sblocchi admin.
    data.setdefault("admin_mvc_cents", 100)
    data.setdefault("parental_control_unlocked", False)
    # Limite massimo guadagnabile da attività in un giorno (0 = disabilitato).
    data.setdefault("daily_earning_limit_cents", 0)
    return data


def _save_family_settings(fam: Family, data: dict):
    fam.settings_json = json.dumps(data, ensure_ascii=False)


def _daily_limit(fam: Family) -> int:
    return max(0, int(_family_settings(fam).get("daily_earning_limit_cents", 0)))


def _earned_today(db: Session, family_id: int, child_id: int, day_key: str) -> int:
    """MVC già accreditati da attività approvate in un dato giorno."""
    sub_ids = db.execute(
        select(Submission.id).where(
            Submission.family_id == family_id, Submission.child_id == child_id,
            Submission.day_key == day_key, Submission.status == "approved",
        )
    ).scalars().all()
    if not sub_ids:
        return 0
    return int(db.execute(
        select(func.coalesce(func.sum(LedgerEntry.amount_cents), 0)).where(
            LedgerEntry.family_id == family_id,
            LedgerEntry.ref_type == "submission",
            LedgerEntry.ref_id.in_(sub_ids),
            LedgerEntry.amount_cents > 0,
        )
    ).scalar_one())


@app.get("/families/current")
def current_family(db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    fam = db.get(Family, auth.family_id)
    if fam is None:
        raise HTTPException(404, "Famiglia non trovata")
    return {"id": fam.id, "name": fam.name, "settings": fam.settings_json, "created_at": fam.created_at}


@app.get("/mvc/info")
def mvc_info(db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    fam = db.get(Family, auth.family_id)
    if fam is None:
        raise HTTPException(404, "Famiglia non trovata")
    s = _family_settings(fam)
    return {
        "name": "Mevacoin",
        "symbol": "MVC",
        "rate": {"mvc": 100, "eur": 1.0},
        "rate_label": "1 EUR = 100 MVC",
        "description": "MVC (Mevacoin) è la moneta virtuale di MyFamilyBank. I bambini guadagnano MVC completando attività e possono spenderli per premi o obiettivi.",
        "admin_balance_cents": int(s.get("admin_mvc_cents", 100)) if auth.is_admin else None,
        "admin_balance_mvc": str(int(s.get("admin_mvc_cents", 100))) if auth.is_admin else None,
        "admin_balance_eur": fmt_mvc(int(s.get("admin_mvc_cents", 100))) if auth.is_admin else None,
        "parental_control_unlocked": bool(s.get("parental_control_unlocked", False)),
        "parental_control_unlock_cost_cents": 100,
        "parental_control_unlock_cost_mvc": "100 MVC",
        "daily_limit_mvc": _daily_limit(fam),
        "daily_earning_limit_cents": _daily_limit(fam),
        "daily_earning_limit_eur": fmt_mvc(_daily_limit(fam)),
    }


@app.post("/admin/mvc/unlock-parental-control")
def unlock_parental_control(db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    fam = db.get(Family, auth.family_id)
    if fam is None:
        raise HTTPException(404, "Famiglia non trovata")
    s = _family_settings(fam)
    if bool(s.get("parental_control_unlocked", False)):
        return {"ok": True, "already_unlocked": True, "admin_balance_cents": int(s.get("admin_mvc_cents", 0)),
                "admin_balance_mvc": fmt_mvc(int(s.get("admin_mvc_cents", 0))), "parental_control_unlocked": True}
    cost = 100
    bal = int(s.get("admin_mvc_cents", 100))
    if bal < cost:
        raise HTTPException(400, f"Saldo MVC insufficiente: servono {cost} MVC")
    s["admin_mvc_cents"] = bal - cost
    s["parental_control_unlocked"] = True
    _save_family_settings(fam, s)
    audit(db, auth, "admin.mvc.unlock_parental_control", "Parental Control", {"cost_mvc": cost, "balance_mvc": s["admin_mvc_cents"]})
    db.commit()
    return {"ok": True, "already_unlocked": False, "admin_balance_cents": s["admin_mvc_cents"],
            "admin_balance_mvc": str(s["admin_mvc_cents"]), "parental_control_unlocked": True}


# ───────────────────────── Pagamenti / ricariche reali ─────────────────────────

PAYMENT_PROVIDERS = ("manual_cash", "bank_transfer", "paypal", "stripe")
MANUAL_PROVIDERS = {"manual_cash", "bank_transfer"}


def _payment_rate() -> int:
    try:
        return max(1, int(os.environ.get("PAYMENT_MVC_PER_EUR", "100")))
    except Exception:
        return 100


def _payment_limits() -> tuple[int, int]:
    try:
        mn = max(100, int(os.environ.get("PAYMENT_MIN_EUR_CENTS", "100")))  # 1 EUR
    except Exception:
        mn = 100
    try:
        mx = max(mn, int(os.environ.get("PAYMENT_MAX_EUR_CENTS", "50000")))  # 500 EUR
    except Exception:
        mx = 50000
    return mn, mx


def _provider_enabled(provider: str) -> bool:
    if provider in MANUAL_PROVIDERS:
        return True
    if provider == "paypal":
        return bool(os.environ.get("PAYPAL_CLIENT_ID") and os.environ.get("PAYPAL_CLIENT_SECRET"))
    if provider == "stripe":
        return bool(os.environ.get("STRIPE_SECRET_KEY"))
    return False


def _payment_config() -> dict:
    rate = _payment_rate()
    mn, mx = _payment_limits()
    return {
        "currency": "EUR",
        "rate_mvc_per_eur": rate,
        "rate_label": f"1 EUR = {rate} MVC",
        "min_eur_cents": mn,
        "max_eur_cents": mx,
        "providers": [
            {"id": "manual_cash", "label": "Contanti / tabacchino / punto convenzionato", "enabled": True, "mode": "manual"},
            {"id": "bank_transfer", "label": "Bonifico bancario", "enabled": True, "mode": "manual"},
            {"id": "paypal", "label": "PayPal", "enabled": _provider_enabled("paypal"), "mode": "checkout"},
            {"id": "stripe", "label": "Carta / checkout", "enabled": _provider_enabled("stripe"), "mode": "checkout"},
        ],
    }


def _topup_public(t: PaymentTopup) -> dict:
    return {
        "id": t.id,
        "amount_eur_cents": t.amount_eur_cents,
        "amount_eur": fmt_mvc(t.amount_eur_cents),
        "mvc_cents": t.mvc_cents,
        "mvc": fmt_mvc(t.mvc_cents),
        "rate_mvc_per_eur": t.rate_mvc_per_eur,
        "provider": t.provider,
        "status": t.status,
        "provider_ref": t.provider_ref or "",
        "checkout_url": t.checkout_url or "",
        "note": t.note or "",
        "created_at": t.created_at.isoformat() + "Z",
        "confirmed_at": t.confirmed_at.isoformat() + "Z" if t.confirmed_at else None,
    }


def _paypal_base() -> str:
    base = os.environ.get("PAYPAL_BASE_URL", "").strip()
    if base:
        return base.rstrip("/")
    env = os.environ.get("PAYPAL_ENV", "sandbox").strip().lower()
    return "https://api-m.paypal.com" if env == "live" else "https://api-m.sandbox.paypal.com"


def _paypal_access_token() -> str:
    client_id = os.environ.get("PAYPAL_CLIENT_ID", "").strip()
    secret = os.environ.get("PAYPAL_CLIENT_SECRET", "").strip()
    if not client_id or not secret:
        raise HTTPException(400, "PayPal non configurato")
    basic = base64.b64encode(f"{client_id}:{secret}".encode()).decode()
    body = urllib.parse.urlencode({"grant_type": "client_credentials"}).encode()
    req = urllib.request.Request(_paypal_base() + "/v1/oauth2/token", data=body, headers={
        "Authorization": f"Basic {basic}",
        "Content-Type": "application/x-www-form-urlencoded",
    })
    try:
        res = json.loads(urllib.request.urlopen(req, timeout=15).read())
        return res["access_token"]
    except Exception as e:
        raise HTTPException(502, f"Errore PayPal OAuth: {e}")


def _paypal_create_order(topup: PaymentTopup) -> tuple[str, str]:
    token = _paypal_access_token()
    amount = f"{topup.amount_eur_cents / 100:.2f}"
    default_base = os.environ.get("PUBLIC_API_BASE", "https://www.myfamilybank.it/api")
    return_url = os.environ.get("PAYPAL_RETURN_URL", f"{default_base.rstrip('/')}/payments/paypal/return").strip()
    cancel_url = os.environ.get("PAYPAL_CANCEL_URL", "https://www.myfamilybank.it/").strip()
    payload = json.dumps({
        "intent": "CAPTURE",
        "purchase_units": [{
            "reference_id": f"mfb-topup-{topup.id}",
            "custom_id": str(topup.id),
            "description": f"Ricarica MyFamilyBank {fmt_mvc(topup.mvc_cents)} MVC",
            "amount": {"currency_code": "EUR", "value": amount},
        }],
        "application_context": {"return_url": return_url, "cancel_url": cancel_url, "user_action": "PAY_NOW"},
    }).encode()
    req = urllib.request.Request(_paypal_base() + "/v2/checkout/orders", data=payload, headers={
        "Authorization": f"Bearer {token}",
        "Content-Type": "application/json",
    })
    try:
        res = json.loads(urllib.request.urlopen(req, timeout=15).read())
    except Exception as e:
        raise HTTPException(502, f"Errore creazione ordine PayPal: {e}")
    order_id = str(res.get("id") or "")
    approve = ""
    for link in res.get("links", []):
        if link.get("rel") == "approve":
            approve = str(link.get("href") or "")
    if not order_id or not approve:
        raise HTTPException(502, "Risposta PayPal incompleta")
    return order_id, approve


def _paypal_capture_order(order_id: str) -> dict:
    token = _paypal_access_token()
    req = urllib.request.Request(_paypal_base() + f"/v2/checkout/orders/{urllib.parse.quote(order_id)}/capture",
                                 data=b"{}", headers={"Authorization": f"Bearer {token}", "Content-Type": "application/json"})
    try:
        return json.loads(urllib.request.urlopen(req, timeout=20).read())
    except Exception as e:
        raise HTTPException(502, f"Errore cattura PayPal: {e}")


def _stripe_create_checkout(topup: PaymentTopup) -> tuple[str, str]:
    secret = os.environ.get("STRIPE_SECRET_KEY", "").strip()
    if not secret:
        raise HTTPException(400, "Stripe non configurato")
    success = os.environ.get("STRIPE_SUCCESS_URL", "https://www.myfamilybank.it/").strip()
    cancel = os.environ.get("STRIPE_CANCEL_URL", success).strip()
    body = urllib.parse.urlencode({
        "mode": "payment",
        "success_url": success,
        "cancel_url": cancel,
        "client_reference_id": str(topup.id),
        "line_items[0][quantity]": "1",
        "line_items[0][price_data][currency]": "eur",
        "line_items[0][price_data][unit_amount]": str(topup.amount_eur_cents),
        "line_items[0][price_data][product_data][name]": f"Ricarica MyFamilyBank {fmt_mvc(topup.mvc_cents)} MVC",
        "metadata[topup_id]": str(topup.id),
        "metadata[family_id]": str(topup.family_id),
    }).encode()
    req = urllib.request.Request("https://api.stripe.com/v1/checkout/sessions", data=body, headers={
        "Authorization": f"Bearer {secret}",
        "Content-Type": "application/x-www-form-urlencoded",
    })
    try:
        res = json.loads(urllib.request.urlopen(req, timeout=15).read())
    except Exception as e:
        raise HTTPException(502, f"Errore creazione checkout Stripe: {e}")
    sid = str(res.get("id") or "")
    url = str(res.get("url") or "")
    if not sid or not url:
        raise HTTPException(502, "Risposta Stripe incompleta")
    return sid, url


def _confirm_topup(db: Session, topup: PaymentTopup, actor_id: int | None, provider_ref: str = "") -> PaymentTopup:
    if topup.status == "confirmed":
        return topup
    if topup.status in ("failed", "canceled"):
        raise HTTPException(409, "La ricarica non è più confermabile")
    fam = db.get(Family, topup.family_id)
    if fam is None:
        raise HTTPException(404, "Famiglia non trovata")
    s = _family_settings(fam)
    s["admin_mvc_cents"] = int(s.get("admin_mvc_cents", 0)) + int(topup.mvc_cents)
    _save_family_settings(fam, s)
    topup.status = "confirmed"
    topup.confirmed_at = datetime.utcnow()
    topup.updated_at = datetime.utcnow()
    if provider_ref:
        topup.provider_ref = provider_ref[:200]
    db.add(AuditLog(family_id=topup.family_id, actor_id=actor_id, action="payment.topup.confirm",
                    target=str(topup.id),
                    detail=json.dumps({"provider": topup.provider, "amount_eur_cents": topup.amount_eur_cents,
                                       "mvc_cents": topup.mvc_cents, "provider_ref": topup.provider_ref}, ensure_ascii=False)))
    notify(db, topup.user_id, "Ricarica confermata",
           f"{fmt_mvc(topup.amount_eur_cents)} EUR accreditati: +{fmt_mvc(topup.mvc_cents)} MVC.",
           topup.family_id, kind="payment",
           data_extra={"topup_id": topup.id, "status": "confirmed"})
    return topup


@app.get("/payments/config")
def payments_config(auth: Auth = Depends(current_auth)):
    return _payment_config()


@app.get("/admin/payments/transfers")
def list_transfers(child_id: int | None = None, limit: int = 50, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    stmt = select(LedgerEntry).where(
        LedgerEntry.family_id == auth.family_id,
        LedgerEntry.kind == "transfer",
    )
    if child_id is not None:
        stmt = stmt.where(LedgerEntry.child_id == child_id)
    rows = db.execute(stmt.order_by(LedgerEntry.created_at.desc(), LedgerEntry.id.desc())
                      .limit(min(max(limit, 1), 200))).scalars().all()
    out = []
    for t in rows:
        child = db.get(Child, t.child_id)
        out.append({
            "id": t.id, "child_id": t.child_id,
            "child_name": child.name if child else "",
            "amount_cents": t.amount_cents, "amount_mvc": fmt_mvc(t.amount_cents),
            "reason": t.reason,
            "date": t.created_at.strftime("%d/%m/%Y %H:%M"),
            "transaction_id": t.id,
        })
    return out


@app.post("/admin/payments/transfer", status_code=201)
def transfer_to_child(payload: PaymentTransferIn, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    """Trasferisce MVC dal saldo genitore (fondi reali) al wallet del figlio.

    Il figlio riceve i MVC nel suo wallet e può spenderli (premio, obiettivo,
    sconti) ma non può prelevare denaro reale.
    """
    child = child_in_family(db, auth.family_id, payload.child_id)
    amount = int(payload.amount_mvc_cents)
    if amount <= 0:
        raise HTTPException(400, "Importo deve essere positivo")
    idem = f"transfer:{payload.idempotency_key}" if payload.idempotency_key else None
    if idem:
        existing = db.execute(select(LedgerEntry).where(LedgerEntry.idempotency_key == idem)).scalar_one_or_none()
        if existing is not None:
            return {"ok": True, "already": True,
                    "child_id": child.id, "amount_mvc_cents": existing.amount_cents,
                    "transaction_id": existing.id, "reason": "Trasferimento dal genitore"}

    fam = db.get(Family, auth.family_id)
    if fam is None:
        raise HTTPException(404, "Famiglia non trovata")
    s = _family_settings(fam)
    bal = int(s.get("admin_mvc_cents", 0))
    if bal < amount:
        raise HTTPException(400, f"Saldo genitore insufficiente: servono {amount} MVC, disponibili {bal} MVC")

    s["admin_mvc_cents"] = bal - amount
    _save_family_settings(fam, s)
    w = wallet_for(db, auth.family_id, child.id)
    entry = add_ledger(db, auth, w, child.id, amount, "transfer",
                       f"Trasferimento dal genitore a {child.name}", idem=idem)
    audit(db, auth, "payment.transfer", child.name,
          {"child_id": child.id, "amount_mvc_cents": amount, "from_parent": True})
    if child.user_id:
        notify(db, child.user_id, "Trasferimento ricevuto",
               f"{fmt_mvc(amount)} MVC sono arrivati nel tuo portafoglio.",
               auth.family_id, kind="payment",
               data_extra={"child_id": child.id, "kind": "transfer",
                           "transaction_id": entry.id, "amount_mvc_cents": amount})
    db.commit()
    return {
        "ok": True,
        "already": False,
        "child_id": child.id,
        "amount_mvc_cents": amount,
        "new_parent_balance_cents": int(s["admin_mvc_cents"]),
        "transaction_id": entry.id,
    }


def _virtual_grant_to_dict(g: VirtualGrant) -> dict:
    return {
        "id": g.id,
        "amount_mvc_cents": int(g.amount_mvc_cents),
        "amount_mvc": fmt_mvc(g.amount_mvc_cents),
        "reason": g.reason or "",
        "status": g.status,
        "date": g.created_at.strftime("%d/%m/%Y %H:%M"),
        "virtual": True,
    }


@app.get("/admin/payments/grants")
def list_virtual_grants(limit: int = 50, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    rows = db.execute(select(VirtualGrant).where(VirtualGrant.family_id == auth.family_id)
                      .order_by(VirtualGrant.created_at.desc(), VirtualGrant.id.desc())
                      .limit(min(max(limit, 1), 200))).scalars().all()
    return [_virtual_grant_to_dict(g) for g in rows]


@app.post("/admin/payments/grant", status_code=201)
def create_virtual_grant(payload: VirtualGrantIn, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    """Aggiunge MVC virtuali al saldo genitore (budget familiare). NON è un pagamento reale."""
    amount = int(payload.amount_mvc_cents)
    if amount <= 0:
        raise HTTPException(400, "Importo deve essere positivo")
    max_mvc = int(os.environ.get("VIRTUAL_GRANT_MAX_MVC_CENTS", "1000000"))  # default 10.000 MVC
    if amount > max_mvc:
        raise HTTPException(400, f"Importo massimo per grant: {fmt_mvc(max_mvc)} MVC")
    idem = f"grant:{payload.idempotency_key}" if payload.idempotency_key else None
    if idem:
        existing = db.execute(select(VirtualGrant).where(VirtualGrant.idempotency_key == idem)).scalar_one_or_none()
        if existing is not None:
            return {"ok": True, "already": True, "grant": _virtual_grant_to_dict(existing)}
    fam = db.get(Family, auth.family_id)
    if fam is None:
        raise HTTPException(404, "Famiglia non trovata")
    g = VirtualGrant(family_id=auth.family_id, amount_mvc_cents=amount,
                     reason=(payload.reason or "")[:300] or None,
                     status="granted", idempotency_key=idem, created_by=auth.user_id)
    db.add(g)
    s = _family_settings(fam)
    s["admin_mvc_cents"] = int(s.get("admin_mvc_cents", 0)) + amount
    _save_family_settings(fam, s)
    audit(db, auth, "payment.virtual_grant", f"+{fmt_mvc(amount)} MVC",
          {"amount_mvc_cents": amount, "reason": payload.reason or "", "virtual": True})
    notify(db, auth.user_id, "Budget virtuale aggiornato",
           f"{fmt_mvc(amount)} MVC virtuali aggiunti al saldo genitore.", auth.family_id,
           kind="payment", data_extra={"kind": "virtual_grant", "amount_mvc_cents": amount})
    db.commit()
    db.refresh(g)
    return {"ok": True, "already": False, "grant": _virtual_grant_to_dict(g),
            "new_parent_balance_cents": int(s["admin_mvc_cents"])}


def _external_payment_to_dict(p: ExternalPaymentRecord, child_name: str = "") -> dict:
    return {
        "id": p.id,
        "child_id": p.child_id,
        "child_name": child_name,
        "amount_eur_cents": int(p.amount_eur_cents),
        "amount_eur": f"{p.amount_eur_cents / 100:.2f}",
        "mvc_equivalent_cents": int(p.mvc_equivalent_cents),
        "mvc_equivalent": fmt_mvc(p.mvc_equivalent_cents),
        "method": p.method,
        "payer_label": p.payer_label or "",
        "recipient_label": p.recipient_label or "",
        "reference": p.reference or "",
        "note": p.note or "",
        "status": p.status,
        "verified": False,
        "unverified": True,
        "date": p.created_at.strftime("%d/%m/%Y %H:%M"),
    }


@app.get("/admin/payments/external-records")
def list_external_payments(child_id: int | None = None, limit: int = 50,
                           db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    stmt = select(ExternalPaymentRecord).where(ExternalPaymentRecord.family_id == auth.family_id)
    if child_id is not None:
        stmt = stmt.where(ExternalPaymentRecord.child_id == child_id)
    rows = db.execute(stmt.order_by(ExternalPaymentRecord.created_at.desc(), ExternalPaymentRecord.id.desc())
                      .limit(min(max(limit, 1), 200))).scalars().all()
    out = []
    for p in rows:
        child = db.get(Child, p.child_id)
        out.append(_external_payment_to_dict(p, child.name if child else ""))
    return out


@app.get("/payments/external-records")
def list_external_payments_kid(limit: int = 50, db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    ids = visible_child_ids(db, auth)
    if not ids:
        return []
    stmt = (select(ExternalPaymentRecord)
            .where(ExternalPaymentRecord.family_id == auth.family_id,
                   ExternalPaymentRecord.child_id.in_(ids))
            .order_by(ExternalPaymentRecord.created_at.desc(), ExternalPaymentRecord.id.desc())
            .limit(min(max(limit, 1), 200)))
    rows = db.execute(stmt).scalars().all()
    out = []
    for p in rows:
        child = db.get(Child, p.child_id)
        out.append(_external_payment_to_dict(p, child.name if child else ""))
    return out


@app.post("/admin/payments/external-records", status_code=201)
def create_external_payment_record(payload: ExternalPaymentRecordIn, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    """Registra un pagamento reale esterno (es. PayPal P2P) dichiarato dal genitore.
    NON è verificato automaticamente e NON muove i saldi MVC."""
    child = child_in_family(db, auth.family_id, payload.child_id)
    amount_eur = int(payload.amount_eur_cents)
    if amount_eur <= 0:
        raise HTTPException(400, "Importo deve essere positivo")
    idem = f"external:{payload.idempotency_key}" if payload.idempotency_key else None
    if idem:
        existing = db.execute(select(ExternalPaymentRecord).where(ExternalPaymentRecord.idempotency_key == idem)).scalar_one_or_none()
        if existing is not None:
            return {"ok": True, "already": True, "record": _external_payment_to_dict(existing, child.name)}
    rate = _payment_rate()
    mvc_equiv = amount_eur * rate // 100
    rec = ExternalPaymentRecord(
        family_id=auth.family_id, child_id=child.id,
        amount_eur_cents=amount_eur, mvc_equivalent_cents=mvc_equiv,
        method="paypal_manual",
        payer_label=(payload.payer_label or "")[:200] or None,
        recipient_label=(payload.recipient_label or "")[:200] or None,
        reference=(payload.reference or "")[:200] or None,
        note=(payload.note or "")[:500] or None,
        status="declared_unverified", idempotency_key=idem, created_by=auth.user_id,
    )
    db.add(rec)
    audit(db, auth, "payment.external_record", child.name,
          {"child_id": child.id, "amount_eur_cents": amount_eur, "mvc_equivalent_cents": mvc_equiv,
           "method": "paypal_manual", "verified": False})
    if child.user_id:
        notify(db, child.user_id, "Pagamento reale registrato (non verificato)",
               f"Il genitore ha registrato un pagamento di {amount_eur/100:.2f} EUR ({fmt_mvc(mvc_equiv)} MVC equivalenti). Non verificato automaticamente.",
               auth.family_id, kind="payment",
               data_extra={"kind": "external_payment_record", "amount_eur_cents": amount_eur})
    db.commit()
    db.refresh(rec)
    return {"ok": True, "already": False, "record": _external_payment_to_dict(rec, child.name)}


@app.get("/admin/payments/wallet")
def payments_wallet(db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    fam = db.get(Family, auth.family_id)
    if fam is None:
        raise HTTPException(404, "Famiglia non trovata")
    s = _family_settings(fam)
    bal = int(s.get("admin_mvc_cents", 0))
    return {"balance_mvc_cents": bal, "balance_mvc": fmt_mvc(bal), "balance_eur_equivalent": fmt_mvc(bal),
            "rate_mvc_per_eur": _payment_rate()}


@app.post("/admin/payments/topups", status_code=201)
def create_topup(payload: PaymentTopupIn, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    provider = (payload.provider or "").strip().lower()
    if provider not in PAYMENT_PROVIDERS:
        raise HTTPException(400, "Provider non valido")
    if not _provider_enabled(provider):
        raise HTTPException(400, "Provider non configurato")
    amount = cents(payload.amount_eur)
    mn, mx = _payment_limits()
    if amount < mn or amount > mx:
        raise HTTPException(400, f"Importo non valido: minimo {fmt_mvc(mn)} EUR, massimo {fmt_mvc(mx)} EUR")
    rate = _payment_rate()
    mvc_cents = amount * rate // 100
    idem = (payload.idempotency_key or "").strip()[:120] or None
    if idem:
        existing = db.execute(select(PaymentTopup).where(PaymentTopup.family_id == auth.family_id,
                                                          PaymentTopup.idempotency_key == idem)).scalar_one_or_none()
        if existing:
            return _topup_public(existing)

    topup = PaymentTopup(
        family_id=auth.family_id, user_id=auth.user_id, amount_eur_cents=amount,
        mvc_cents=mvc_cents, rate_mvc_per_eur=rate, provider=provider,
        status="pending", note=(payload.note or "").strip()[:300], idempotency_key=idem,
    )
    db.add(topup)
    db.flush()
    try:
        if provider == "paypal":
            ref, url = _paypal_create_order(topup)
            topup.provider_ref = ref
            topup.checkout_url = url
            topup.status = "awaiting_payment"
        elif provider == "stripe":
            ref, url = _stripe_create_checkout(topup)
            topup.provider_ref = ref
            topup.checkout_url = url
            topup.status = "awaiting_payment"
    except HTTPException:
        db.rollback()
        raise
    except Exception as e:
        db.rollback()
        raise HTTPException(502, f"Errore provider pagamento: {e}")

    audit(db, auth, "payment.topup.create", str(topup.id),
          {"provider": provider, "amount_eur_cents": amount, "mvc_cents": mvc_cents, "status": topup.status})
    db.commit()
    db.refresh(topup)
    return _topup_public(topup)


@app.get("/admin/payments/topups")
def list_topups(limit: int = 50, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    rows = db.execute(select(PaymentTopup).where(PaymentTopup.family_id == auth.family_id)
                      .order_by(PaymentTopup.created_at.desc()).limit(min(max(limit, 1), 200))).scalars().all()
    return [_topup_public(t) for t in rows]


@app.get("/admin/payments/topups/{topup_id}")
def get_topup(topup_id: int, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    t = db.execute(select(PaymentTopup).where(PaymentTopup.id == topup_id,
                                              PaymentTopup.family_id == auth.family_id)).scalar_one_or_none()
    if t is None:
        raise HTTPException(404, "Ricarica non trovata")
    return _topup_public(t)


@app.post("/admin/payments/topups/{topup_id}/confirm")
def confirm_topup(topup_id: int, payload: PaymentConfirmIn = PaymentConfirmIn(),
                  db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    t = db.execute(select(PaymentTopup).where(PaymentTopup.id == topup_id,
                                              PaymentTopup.family_id == auth.family_id)).scalar_one_or_none()
    if t is None:
        raise HTTPException(404, "Ricarica non trovata")
    # I provider automatici si confermano via webhook/capture server-side.
    if t.provider not in MANUAL_PROVIDERS:
        # Permetti conferma manuale solo se esplicitamente abilitata (fallback operativo).
        if os.environ.get("PAYMENT_ALLOW_MANUAL_CONFIRM", "").strip() != "1":
            raise HTTPException(400, "Questa ricarica viene confermata automaticamente dal provider")
    ref = (payload.provider_ref or t.provider_ref or "").strip()[:200]
    if t.provider in MANUAL_PROVIDERS and not ref:
        # per contanti/bonifico accettiamo anche senza ref, ma tracciamo nota
        ref = t.provider_ref
    if payload.note:
        t.note = ((t.note + " | ") if t.note else "") + payload.note.strip()[:200]
    _confirm_topup(db, t, auth.user_id, ref)
    db.commit()
    db.refresh(t)
    return _topup_public(t)


@app.post("/admin/payments/topups/{topup_id}/cancel")
def cancel_topup(topup_id: int, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    t = db.execute(select(PaymentTopup).where(PaymentTopup.id == topup_id,
                                              PaymentTopup.family_id == auth.family_id)).scalar_one_or_none()
    if t is None:
        raise HTTPException(404, "Ricarica non trovata")
    if t.status == "confirmed":
        raise HTTPException(409, "Ricarica già confermata")
    t.status = "canceled"
    t.updated_at = datetime.utcnow()
    audit(db, auth, "payment.topup.cancel", str(t.id), {"provider": t.provider})
    db.commit()
    return _topup_public(t)


@app.post("/payments/webhooks/paypal")
async def paypal_webhook(request: Request, db: Session = Depends(get_db)):
    # Verifica firma se PAYPAL_WEBHOOK_ID è configurato; altrimenti accetta solo
    # payload con ID ordine noto (modalità semplificata).
    body = await request.body()
    try:
        event = json.loads(body.decode("utf-8"))
    except Exception:
        raise HTTPException(400, "Payload non valido")
    event_type = str(event.get("event_type") or "")
    resource = event.get("resource") or {}
    order_id = str(resource.get("id") or resource.get("supplementary_data", {}).get("related_ids", {}).get("order_id") or "")
    # Per CHECKOUT.ORDER.APPROVED/CAPTURE.COMPLETED recupera custom_id/topup_id
    topup_id = None
    custom = resource.get("custom_id") or resource.get("purchase_units", [{}])[0].get("custom_id")
    if custom and str(custom).isdigit():
        topup_id = int(custom)
    if not topup_id and order_id:
        row = db.execute(select(PaymentTopup).where(PaymentTopup.provider == "paypal",
                                                    PaymentTopup.provider_ref == order_id)).scalar_one_or_none()
        if row:
            topup_id = row.id
    if not topup_id:
        return {"ok": True, "ignored": True}

    t = db.get(PaymentTopup, topup_id)
    if t is None or t.provider != "paypal":
        return {"ok": True, "ignored": True}

    # Se l'ordine è approvato, proviamo la cattura (idempotente lato PayPal).
    if event_type in ("CHECKOUT.ORDER.APPROVED", "CHECKOUT.ORDER.COMPLETED") and t.status != "confirmed":
        try:
            cap = _paypal_capture_order(t.provider_ref or order_id)
            status = str(cap.get("status") or "")
            cap_id = ""
            try:
                cap_id = cap["purchase_units"][0]["payments"]["captures"][0]["id"]
            except Exception:
                cap_id = order_id
            if status == "COMPLETED":
                _confirm_topup(db, t, t.user_id, cap_id)
                db.commit()
        except Exception:
            db.rollback()
            return {"ok": False}
    elif event_type == "PAYMENT.CAPTURE.COMPLETED" and t.status != "confirmed":
        _confirm_topup(db, t, t.user_id, str(resource.get("id") or order_id))
        db.commit()
    return {"ok": True}


@app.get("/payments/paypal/return")
def paypal_return(return_url: str | None = None):
    """Pagina di ritorno di PayPal dopo l'approvazione: completa la cattura dell'ordine."""
    html = """<!doctype html><html><body><script>
(async () => {
  const params = new URLSearchParams(location.search);
  const token = params.get("token");
  if (token) {
    try {
      await fetch("%s/payments/webhooks/paypal", {
        method: "POST",
        headers: {"Content-Type": "application/json"},
        body: JSON.stringify({event_type: "CHECKOUT.ORDER.COMPLETED", resource: {id: token}})
      });
    } catch (e) {}
  }
  document.body.textContent = "Pagamento completato. Puoi tornare a MyFamilyBank.";
})();
</script></body></html>""" % (os.environ.get("PUBLIC_API_BASE", "https://www.myfamilybank.it/api").rstrip("/"))
    return HTMLResponse(html)


@app.post("/payments/webhooks/stripe")
async def stripe_webhook(request: Request, db: Session = Depends(get_db)):
    body = await request.body()
    sig = request.headers.get("Stripe-Signature", "")
    secret = os.environ.get("STRIPE_WEBHOOK_SECRET", "").strip()
    event = None
    if secret:
        # Verifica minima firma Stripe v1.
        try:
            parts = dict(item.split("=", 1) for item in sig.split(",") if "=" in item)
            ts = parts.get("t", "")
            v1 = parts.get("v1", "")
            signed = f"{ts}.".encode() + body
            expected = hmac.new(secret.encode(), signed, hashlib.sha256).hexdigest()
            if not hmac.compare_digest(expected, v1):
                raise HTTPException(400, "Firma Stripe non valida")
            event = json.loads(body.decode("utf-8"))
        except HTTPException:
            raise
        except Exception:
            raise HTTPException(400, "Webhook Stripe non valido")
    else:
        try:
            event = json.loads(body.decode("utf-8"))
        except Exception:
            raise HTTPException(400, "Payload non valido")
    if str(event.get("type")) != "checkout.session.completed":
        return {"ok": True, "ignored": True}
    session = (event.get("data") or {}).get("object") or {}
    topup_id = session.get("client_reference_id") or (session.get("metadata") or {}).get("topup_id")
    if not topup_id or not str(topup_id).isdigit():
        return {"ok": True, "ignored": True}
    t = db.get(PaymentTopup, int(topup_id))
    if t is None or t.provider != "stripe":
        return {"ok": True, "ignored": True}
    if str(session.get("payment_status")) == "paid":
        _confirm_topup(db, t, t.user_id, str(session.get("id") or ""))
        db.commit()
    return {"ok": True}


# ───────────────────────── Buoni regalo e pagamenti in negozi convenzionati ─────────────────────────

def _family_child_for_simple_action(db: Session, auth: Auth) -> Child:
    """Figlio corrente (stesso criterio dei redemptions)."""
    ids = visible_child_ids(db, auth)
    if not ids:
        raise HTTPException(403, "Nessun profilo figlio associato")
    return db.get(Child, ids[0])


@app.post("/gift-cards/redeem", status_code=201)
def redeem_gift_card(payload: GiftCardRedeemIn, db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    if auth.is_admin:
        raise HTTPException(400, "Usa l'app User per riscattare buoni regalo")
    child = _family_child_for_simple_action(db, auth)
    code = (payload.code or "").strip()
    if not code:
        raise HTTPException(400, "Codice obbligatorio")
    gc = db.execute(select(GiftCard).where(GiftCard.code == code)).scalar_one_or_none()
    if gc is None:
        raise HTTPException(404, "Buono regalo non trovato")
    if not gc.active:
        raise HTTPException(409, "Buono regalo già utilizzato")
    if int(gc.value_cents) <= 0:
        raise HTTPException(400, "Buono regalo senza valore")
    rate = _payment_rate()
    mvc_cents = int(gc.value_cents) * rate // 100
    w = wallet_for(db, auth.family_id, child.id)
    entry = add_ledger(db, auth, w, child.id, mvc_cents, "giftcard_redemption",
                       f"Buono regalo: {gc.name}", idem=f"giftcard:{gc.id}")
    gc.active = False
    audit(db, auth, "giftcard.redeem", gc.name,
          {"child_id": child.id, "code": code, "mvc_cents": mvc_cents})
    if child.user_id:
        notify(db, child.user_id, "Buono regalo riscattato",
               f"{fmt_mvc(mvc_cents)} MVC sono arrivati nel tuo portafoglio.",
               auth.family_id, kind="payment",
               data_extra={"kind": "giftcard_redemption", "transaction_id": entry.id,
                           "amount_mvc_cents": mvc_cents})
    db.commit()
    return {"ok": True, "gift_card": gc.name, "amount_mvc": fmt_mvc(mvc_cents),
            "transaction_id": entry.id}


@app.get("/partners")
def list_partners_public(db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    rows = db.execute(select(PartnerBusiness).where(PartnerBusiness.family_id == auth.family_id,
                                                    PartnerBusiness.active == True)).scalars().all()
    return [{"id": p.id, "name": p.name, "category": p.category, "link": p.link} for p in rows]


@app.get("/gift-cards")
def list_gift_cards(db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    rows = db.execute(select(GiftCard).where(GiftCard.family_id == auth.family_id)).scalars().all()
    return [{"id": g.id, "name": g.name, "provider": g.provider,
             "value_cents": int(g.value_cents or 0), "active": g.active,
             "code": g.code or ""} for g in rows]


@app.post("/partner-payments", status_code=201)
def create_partner_payment(payload: PartnerPaymentIn, db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    if auth.is_admin:
        raise HTTPException(400, "Usa l'app User per richiedere pagamenti in negozi")
    child = _family_child_for_simple_action(db, auth)
    partner = db.execute(select(PartnerBusiness).where(PartnerBusiness.id == payload.partner_id,
                                                        PartnerBusiness.family_id == auth.family_id,
                                                        PartnerBusiness.active == True)).scalar_one_or_none()
    if partner is None:
        raise HTTPException(404, "Negozio non trovato")
    amount = int(payload.amount_mvc_cents)
    if amount <= 0:
        raise HTTPException(400, "Importo deve essere positivo")
    pending = db.execute(
        select(PartnerPayment).where(PartnerPayment.partner_id == partner.id, PartnerPayment.child_id == child.id,
                                      PartnerPayment.status == "pending")
    ).scalar_one_or_none()
    if pending:
        raise HTTPException(409, "Richiesta già in attesa per questo negozio")
    p = PartnerPayment(family_id=auth.family_id, partner_id=partner.id, child_id=child.id,
                      amount_cents=amount, status="pending")
    db.add(p); db.flush()
    audit(db, auth, "partner_payment.request", partner.name,
          {"child_id": child.id, "partner_id": partner.id, "amount_mvc_cents": amount})
    db.commit()
    return {"id": p.id, "partner_id": partner.id, "child_id": child.id,
            "amount_mvc_cents": amount, "status": p.status}


@app.get("/partner-payments")
def list_partner_payments(db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    stmt = select(PartnerPayment).where(PartnerPayment.family_id == auth.family_id)
    if not auth.is_admin:
        stmt = stmt.where(PartnerPayment.child_id.in_(visible_child_ids(db, auth)))
    rows = db.execute(stmt.order_by(PartnerPayment.requested_at.desc(), PartnerPayment.id.desc())
                      .limit(min(max(50, 1), 200))).scalars().all()
    out = []
    for p in rows:
        partner = db.get(PartnerBusiness, p.partner_id)
        child = db.get(Child, p.child_id)
        out.append({
            "id": p.id, "partner_id": p.partner_id, "child_id": p.child_id,
            "child_name": child.name if child else "",
            "amount_mvc_cents": p.amount_cents, "amount_mvc": fmt_mvc(p.amount_cents),
            "partner_name": partner.name if partner else "",
            "status": p.status,
            "date": p.requested_at.strftime("%d/%m/%Y %H:%M"),
        })
    return out


def review_partner_payment(partner_payment_id: int, approve: bool, db: Session, auth: Auth) -> dict:
    p = db.execute(select(PartnerPayment).where(PartnerPayment.id == partner_payment_id,
                                                 PartnerPayment.family_id == auth.family_id)).scalar_one_or_none()
    if p is None:
        raise HTTPException(404, "Pagamento in negozio non trovato")
    if p.status != "pending":
        raise HTTPException(409, "Pagamento già gestito")
    partner = db.get(PartnerBusiness, p.partner_id)
    child = db.get(Child, p.child_id)
    if partner is None or not partner.active:
        raise HTTPException(409, "Negozio non più disponibile")
    if approve:
        w = wallet_for(db, auth.family_id, child.id, lock=True)
        if balance_of(db, w.id) < p.amount_cents:
            raise HTTPException(400, f"Saldo insufficiente: servono {p.amount_cents} MVC, disponibili {balance_of(db, w.id)} MVC")
        add_ledger(db, auth, w, child.id, -p.amount_cents, "partner_payment",
                   f"Pagamento in {partner.name}", ref_type="partner_payment", ref_id=p.id,
                   idem=f"partner_payment:{p.id}")
    p.status = "approved" if approve else "rejected"
    p.reviewed_at = datetime.utcnow()
    p.reviewed_by = auth.user_id
    audit(db, auth, "partner_payment.approve" if approve else "partner_payment.reject", str(p.id),
          {"child_id": p.child_id, "partner_id": p.partner_id, "amount_mvc_cents": p.amount_cents})
    if child and child.user_id:
        if approve:
            msg = f"{fmt_mvc(p.amount_cents)} MVC spesi a {partner.name if partner else '?'}"
        else:
            msg = f"La richiesta a {partner.name if partner else '?'} non è stata approvata"
        notify(db, child.user_id, "Pagamento approvato" if approve else "Pagamento rifiutato", msg,
               auth.family_id)
    db.commit()
    return {"id": p.id, "status": p.status}


@app.post("/admin/partner-payments/{partner_payment_id}/approve")
def approve_partner_payment(partner_payment_id: int, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    return review_partner_payment(partner_payment_id, True, db, auth)


@app.post("/admin/partner-payments/{partner_payment_id}/reject")
def reject_partner_payment(partner_payment_id: int, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    return review_partner_payment(partner_payment_id, False, db, auth)


@app.get("/activity-limit")
def get_activity_limit(db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    """Limite giornaliero di MVC da attività, con progresso del figlio (se noto)."""
    fam = db.get(Family, auth.family_id)
    if fam is None:
        raise HTTPException(404, "Famiglia non trovata")
    limit = _daily_limit(fam)
    day = datetime.now().strftime("%Y-%m-%d")
    child_ids = visible_child_ids(db, auth)
    earned = sum(_earned_today(db, auth.family_id, cid, day) for cid in child_ids) if child_ids else 0
    remaining = max(0, limit - earned) if limit > 0 else -1
    return {
        "daily_limit_cents": limit,
        "daily_limit_mvc": limit,
        "daily_limit_eur": fmt_mvc(limit),
        "enabled": limit > 0,
        "earned_today_cents": earned,
        "earned_today_eur": fmt_mvc(earned),
        "remaining_cents": remaining,
        "day": day,
    }


@app.patch("/admin/activity-limit")
def set_activity_limit(payload: ActivityLimitIn, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    fam = db.get(Family, auth.family_id)
    if fam is None:
        raise HTTPException(404, "Famiglia non trovata")
    value = payload.daily_limit_mvc
    if value < 0 or value > 100000:
        raise HTTPException(400, "Limite non valido (0 = nessun limite, max 100000 MVC)")
    s = _family_settings(fam)
    s["daily_earning_limit_cents"] = value * 100
    _save_family_settings(fam, s)
    audit(db, auth, "admin.activity_limit.update", "Limite giornaliero", {"daily_limit_mvc": value})
    db.commit()
    return {"ok": True, "daily_limit_cents": value, "daily_limit_mvc": value,
            "daily_limit_eur": fmt_mvc(value), "enabled": value > 0}


def serialize_child(db: Session, c: Child) -> dict:
    w = wallet_for(db, c.family_id, c.id)
    user = db.get(User, c.user_id) if c.user_id else None
    return {
        "id": c.id, "name": c.name, "avatar": c.avatar,
        "username": user.username if user else None,
        "wallet_id": w.id,
        "balance_cents": balance_of(db, w.id),
        "balance_eur": fmt_mvc(balance_of(db, w.id)),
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
    # Un figlio appena aggiunto vede subito tutte le attività attive della famiglia.
    # L'admin può poi rimuovere quelle non adatte con "Modifica" nella sezione Attività.
    activities = db.execute(
        select(Activity).where(Activity.family_id == auth.family_id, Activity.active == True)
    ).scalars().all()
    for a in activities:
        db.add(ActivityAssignment(family_id=auth.family_id, activity_id=a.id, child_id=child.id))
    audit(db, auth, "family.member.create", child.name, {"activities_assigned": len(activities)})
    db.commit()
    return serialize_child(db, child)


@app.patch("/family/members/{child_id}")
def update_member(child_id: int, payload: MemberUpdateIn, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    child = child_in_family(db, auth.family_id, child_id)
    user = db.get(User, child.user_id) if child.user_id else None

    if payload.username is not None:
        username = payload.username.strip().lower()
        if not username:
            raise HTTPException(400, "Username non valido")
        taken = db.execute(
            select(User).where(User.username == username, User.id != user.id if user else True)
        ).scalar_one_or_none()
        if taken is not None:
            raise HTTPException(409, "Username già usato")

    if payload.name is not None:
        name = payload.name.strip()
        if not name:
            raise HTTPException(400, "Nome non valido")
        child.name = name
        if user is not None:
            user.name = name
    if payload.username is not None and user is not None:
        user.username = username
    if payload.pin is not None:
        pin = payload.pin.strip()
        if len(pin) < 4:
            raise HTTPException(400, "PIN deve avere almeno 4 cifre")
        if user is None:
            raise HTTPException(404, "Utente del figlio non trovato")
        user.pin_hash = hash_secret(pin)
    if payload.avatar is not None:
        child.avatar = payload.avatar.strip()[:40] or child.avatar

    audit(db, auth, "family.member.update", child.name)
    db.commit()
    return serialize_child(db, child)


@app.delete("/family/members/{child_id}")
def delete_member(child_id: int, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    child = child_in_family(db, auth.family_id, child_id)
    user = db.get(User, child.user_id) if child.user_id else None
    name = child.name

    # I record collegati al profilo figlio vengono rimossi a cascata dal DB.
    db.delete(child)
    db.flush()
    # L'utente non ha FK verso children: va rimosso esplicitamente per evitare
    # account orfani ancora in grado di fare login.
    if user is not None and user.family_id == auth.family_id and user.role == "child":
        db.delete(user)

    audit(db, auth, "family.member.delete", name, {"child_id": child_id})
    db.commit()
    return {"ok": True}


@app.get("/wallets")
def wallets(db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    ids = visible_child_ids(db, auth)
    if not ids:
        return []
    rows = db.execute(select(Wallet).where(Wallet.family_id == auth.family_id, Wallet.child_id.in_(ids))).scalars().all()
    return [{
        "id": w.id, "child_id": w.child_id,
        "balance_cents": balance_of(db, w.id),
        "balance_eur": fmt_mvc(balance_of(db, w.id)),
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
        "balance_eur": fmt_mvc(bal), "withholding_cents": w.withholding_cents,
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
        "amount_eur": fmt_mvc(abs(t.amount_cents)), "sign": "-" if t.amount_cents < 0 else "+",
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
            "reward_cents": a.reward_cents, "reward_mvc": a.reward_cents // 100,
            "reward_eur": fmt_mvc(a.reward_cents),
            "frequency": a.frequency, "due_date": a.due_date,
            "verification": a.verification, "child_ids": assigned,
        })
    return result


@app.post("/admin/activities", status_code=201)
def create_activity(payload: ActivityIn, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    if not (payload.name or "").strip():
        raise HTTPException(400, "Nome non valido")
    if payload.frequency not in ACTIVITY_FREQUENCIES:
        raise HTTPException(400, "Frequenza non valida (giornaliera, settimanale, una tantum)")
    reward = (payload.reward_mvc * 100) if payload.reward_mvc is not None else cents(payload.reward_eur or 0)
    if not reward or reward <= 0:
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


@app.patch("/admin/activities/{activity_id}")
def update_activity(activity_id: int, payload: ActivityUpdateIn, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    a = db.execute(
        select(Activity).where(Activity.id == activity_id, Activity.family_id == auth.family_id)
    ).scalar_one_or_none()
    if a is None:
        raise HTTPException(404, "Attività non trovata")

    if payload.name is not None:
        name = payload.name.strip()
        if not name:
            raise HTTPException(400, "Nome non valido")
        a.name = name
    if payload.description is not None:
        a.description = payload.description
    if payload.frequency is not None:
        if payload.frequency not in ACTIVITY_FREQUENCIES:
            raise HTTPException(400, "Frequenza non valida (giornaliera, settimanale, una tantum)")
        a.frequency = payload.frequency
    if payload.active is not None:
        a.active = bool(payload.active)
    if payload.due_date is not None:
        a.due_date = payload.due_date or None
    if payload.verification is not None:
        if payload.verification not in ("nessuna", "foto_facoltativa", "foto_obbligatoria", "videochiamata", "manuale"):
            raise HTTPException(400, "Verifica non valida")
        a.verification = payload.verification

    if payload.reward_mvc is not None or payload.reward_eur is not None:
        reward = (payload.reward_mvc * 100) if payload.reward_mvc is not None else cents(payload.reward_eur or 0)
        if not reward or reward <= 0:
            raise HTTPException(400, "Compenso non valido")
        a.reward_cents = reward

    if payload.child_ids is not None:
        # Sostituisci le assegnazioni con il nuovo elenco (validato).
        db.execute(delete(ActivityAssignment).where(ActivityAssignment.activity_id == a.id))
        seen = set()
        for cid in payload.child_ids:
            if cid in seen:
                continue
            seen.add(cid)
            child_in_family(db, auth.family_id, cid)
            db.add(ActivityAssignment(family_id=auth.family_id, activity_id=a.id, child_id=cid))

    audit(db, auth, "admin.activity.update", a.name)
    db.commit()
    return {"ok": True, "id": a.id, "name": a.name, "reward_cents": a.reward_cents}


@app.delete("/admin/activities/{activity_id}")
def delete_activity(activity_id: int, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    a = db.execute(
        select(Activity).where(Activity.id == activity_id, Activity.family_id == auth.family_id)
    ).scalar_one_or_none()
    if a is None:
        raise HTTPException(404, "Attività non trovata")
    name = a.name
    # Soft-delete: mantiene lo storico delle submission e le assegnazioni
    # (una PATCH con active=true riattiva l'attività mantenendo gli assegnamenti).
    a.active = False
    audit(db, auth, "admin.activity.delete", name)
    db.commit()
    return {"ok": True}


ACTIVITY_FREQUENCIES = ("giornaliera", "settimanale", "una tantum")

DAILY_ACTIVITY_TEMPLATES = [
    ("Rifare il letto", "Rifare il letto ogni mattina", 10),
    ("Riordinare la camera", "Riordinare la camera e sistemare gli oggetti", 20),
    ("Igiene personale mattina e sera", "Igiene personale mattina e sera", 10),
    ("Svolgere tutti i compiti", "Svolgere tutti i compiti scolastici", 40),
    ("Preparare lo zaino", "Preparare lo zaino per la scuola", 10),
    ("Apparecchiare o sparecchiare", "Apparecchiare o sparecchiare la tavola", 10),
    ("Riordinare dopo aver utilizzato qualcosa", "Riordinare dopo aver utilizzato qualcosa", 10),
]


@app.post("/admin/activities/daily-pack", status_code=201)
def create_daily_pack(payload: DailyActivitiesIn, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    """Crea il pacchetto di attività giornaliere standard e assegna i figli mancanti."""
    created = []
    existing = []
    newly_assigned = []
    names = [x[0] for x in DAILY_ACTIVITY_TEMPLATES]
    rows = db.execute(
        select(Activity).where(Activity.family_id == auth.family_id, Activity.name.in_(names))
    ).scalars().all()
    by_name = {a.name: a for a in rows}

    for name, desc, reward in DAILY_ACTIVITY_TEMPLATES:
        if name in by_name:
            existing.append(name)
            a = by_name[name]
            current = set(db.execute(
                select(ActivityAssignment.child_id).where(ActivityAssignment.activity_id == a.id)
            ).scalars().all())
            # Un figlio aggiunto dopo la creazione del pacchetto riceve le stesse attività.
            for cid in payload.child_ids:
                if cid in current:
                    continue
                child_in_family(db, auth.family_id, cid)
                db.add(ActivityAssignment(family_id=auth.family_id, activity_id=a.id, child_id=cid))
                newly_assigned.append({"activity": name, "child_id": cid})
            continue
        a = Activity(
            family_id=auth.family_id, name=name, description=desc,
            reward_cents=reward, frequency="giornaliera",
            verification="manuale", created_by=auth.user_id,
        )
        db.add(a)
        db.flush()
        for cid in payload.child_ids:
            child_in_family(db, auth.family_id, cid)
            db.add(ActivityAssignment(family_id=auth.family_id, activity_id=a.id, child_id=cid))
        created.append({"id": a.id, "name": name, "reward_mvc": reward})
        audit(db, auth, "admin.activity.create_daily", name, {"reward_mvc": reward})

    db.commit()
    msg = f"Create {len(created)} attività, {len(existing)} già presenti"
    if newly_assigned:
        msg += f", {len(newly_assigned)} assegnazioni aggiunte"
    return {"ok": True, "created": created, "existing": existing,
            "newly_assigned": newly_assigned, "message": msg}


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
    today = datetime.now()
    day = today.strftime("%Y-%m-%d")
    if a.frequency == "settimanale":
        # Settimanale: una sola invio per settimana (chiave = lunedì della settimana).
        dedupe_key = (today - timedelta(days=today.weekday())).strftime("%Y-%m-%d")
    elif a.frequency == "una tantum":
        # Una tantum: nessun duplicato (una sola invio per attività/figlio).
        dedupe_key = None
    else:
        dedupe_key = day
    exists = None
    if dedupe_key is not None:
        exists = db.execute(
            select(Submission).where(
                Submission.family_id == auth.family_id, Submission.activity_id == a.id,
                Submission.child_id == child_id, Submission.day_key == dedupe_key,
                Submission.status.in_(["pending", "approved", "proof_requested"]),
            )
        ).scalar_one_or_none()
    if exists:
        raise HTTPException(409, "Richiesta già inviata")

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
        day_key=dedupe_key if dedupe_key is not None else day,
        note=note[:1000], photo_path=saved if ptype=="photo" else None,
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
    capped = False
    limit = 0
    if approve and a:
        w = wallet_for(db, auth.family_id, child.id, lock=True)
        gross = a.reward_cents
        fam = db.get(Family, auth.family_id)
        limit = _daily_limit(fam) if fam else 0
        if limit > 0:
            earned = _earned_today(db, auth.family_id, child.id, s.day_key)
            gross = min(gross, max(0, limit - earned))
            capped = gross < a.reward_cents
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
    audit(db, auth, "admin.submission.approve" if approve else "admin.submission.reject", str(s.id),
          {"credited_mvc": net, "capped": capped, "daily_limit_mvc": limit})
    if child.user_id:
        if approve:
            msg = (f"{a.name if a else 'Attività'}: {net} MVC ({fmt_mvc(net)} EUR)"
                   + (f" — limite giornaliero di {limit} MVC raggiunto" if capped else ""))
        else:
            msg = "La richiesta è stata rifiutata"
        notify(db, child.user_id, "Richiesta approvata" if approve else "Richiesta rifiutata", msg, auth.family_id)
    db.commit()
    return {"id": s.id, "status": s.status, "credited_cents": net, "transaction_id": tx_id,
            "capped": capped, "daily_limit_cents": limit}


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
        "price_cents": r.price_cents, "price_mvc": r.price_cents // 100,
        "price_eur": fmt_mvc(r.price_cents),
        "available": r.available, "allowed_child_id": r.allowed_child_id,
    } for r in rows]


@app.post("/rewards", status_code=201)
def create_reward(payload: RewardIn, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    if not (payload.name or "").strip():
        raise HTTPException(400, "Nome non valido")
    if payload.available is None or int(payload.available) < 0:
        raise HTTPException(400, "Disponibilità non valida")
    price = (payload.price_mvc * 100) if payload.price_mvc is not None else cents(payload.price_eur or 0)
    if price is None or price <= 0:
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


@app.patch("/admin/rewards/{reward_id}")
def update_reward(reward_id: int, payload: RewardUpdateIn, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    r = db.execute(
        select(Reward).where(Reward.id == reward_id, Reward.family_id == auth.family_id)
    ).scalar_one_or_none()
    if r is None:
        raise HTTPException(404, "Premio non trovato")

    if payload.name is not None:
        name = payload.name.strip()
        if not name:
            raise HTTPException(400, "Nome non valido")
        r.name = name
    if payload.description is not None:
        r.description = payload.description
    if payload.available is not None:
        if payload.available < 0:
            raise HTTPException(400, "Disponibilità non valida")
        r.available = payload.available
    if payload.price_mvc is not None or payload.price_eur is not None:
        price = (payload.price_mvc * 100) if payload.price_mvc is not None else cents(payload.price_eur or 0)
        if not price or price <= 0:
            raise HTTPException(400, "Prezzo non valido")
        r.price_cents = price
    if payload.allowed_child_id_present:
        if payload.allowed_child_id is None:
            r.allowed_child_id = None
        else:
            child_in_family(db, auth.family_id, payload.allowed_child_id)
            r.allowed_child_id = payload.allowed_child_id

    audit(db, auth, "admin.reward.update", r.name)
    db.commit()
    return {"ok": True, "id": r.id, "name": r.name, "price_cents": r.price_cents}


@app.delete("/admin/rewards/{reward_id}")
def delete_reward(reward_id: int, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    r = db.execute(
        select(Reward).where(Reward.id == reward_id, Reward.family_id == auth.family_id)
    ).scalar_one_or_none()
    if r is None:
        raise HTTPException(404, "Premio non trovato")
    name = r.name
    # Soft-delete: mantiene lo storico delle redemption collegate.
    r.active = False
    audit(db, auth, "admin.reward.delete", name)
    db.commit()
    return {"ok": True}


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
    if int(r.available) <= 0:
        raise HTTPException(409, "Scorte esaurite")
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
        if int(reward.available) <= 0:
            raise HTTPException(409, "Scorte esaurite")
        w = wallet_for(db, auth.family_id, child.id, lock=True)
        if balance_of(db, w.id) < reward.price_cents:
            raise HTTPException(400, "Saldo insufficiente")
        tx = add_ledger(
            db, auth, w, child.id, -reward.price_cents, "redemption",
            f"Premio: {reward.name}", ref_type="redemption", ref_id=red.id,
            idem=f"redemption:{red.id}",
        )
        tx_id = tx.id
        reward.available = int(reward.available) - 1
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

# ───────────────────────── MyFamily Chat: input ─────────────────────────

class ChatDirectIn(BaseModel):
    user_id: int


class ChatGroupIn(BaseModel):
    name: str
    user_ids: list[int] = []


class ChatParticipantsIn(BaseModel):
    user_ids: list[int] = []


class ChatMessageIn(BaseModel):
    body: str = ""


class ChatReadIn(BaseModel):
    message_id: int | None = None


class ChatPermissionIn(BaseModel):
    can_chat: bool | None = None
    peer_chat: bool | None = None


_chat_lock = threading.RLock()
_chat_connections: dict[int, set] = {}
_chat_loop: asyncio.AbstractEventLoop | None = None


def chat_permission_for(db: Session, family_id: int, user_id: int, create: bool = False) -> ChatPermission | None:
    row = db.execute(
        select(ChatPermission).where(ChatPermission.family_id == family_id, ChatPermission.user_id == user_id)
    ).scalar_one_or_none()
    if row is None and create:
        row = ChatPermission(family_id=family_id, user_id=user_id)
        db.add(row)
        db.flush()
    return row


def chat_user_allowed(user: User | None, perm: ChatPermission | None) -> bool:
    # Un admin può sempre comunicare; per gli altri vale il consenso dell'admin
    # e lo stato attivo dell'account.
    return bool(user and user.active and (user.role == "admin" or not perm or perm.can_chat))


def chat_direct_key(first: int, second: int) -> str:
    return f"{min(first, second)}:{max(first, second)}"


def chat_get_or_create_direct(db: Session, auth: Auth, other_id: int) -> ChatConversation:
    other = db.execute(
        select(User).where(User.id == other_id, User.family_id == auth.family_id)
    ).scalar_one_or_none()
    if not other:
        raise HTTPException(404, "Utente non trovato nella famiglia")
    if other.id == auth.user_id:
        raise HTTPException(400, "Non puoi aprire una chat con te stesso")
    if not chat_user_allowed(other, chat_permission_for(db, auth.family_id, other.id)):
        raise HTTPException(400, "L'utente non è disponibile per la chat")
    if not auth.is_admin and other.role != "admin":
        perm = chat_permission_for(db, auth.family_id, auth.user_id)
        if not perm or not perm.peer_chat:
            raise HTTPException(403, "Chat tra figli non autorizzata dall'amministratore")
    key = chat_direct_key(auth.user_id, other.id)
    conv = db.execute(
        select(ChatConversation).where(
            ChatConversation.family_id == auth.family_id, ChatConversation.direct_key == key
        )
    ).scalar_one_or_none()
    if conv:
        return conv
    with _chat_lock:
        conv = db.execute(
            select(ChatConversation).where(
                ChatConversation.family_id == auth.family_id, ChatConversation.direct_key == key
            )
        ).scalar_one_or_none()
        if conv:
            return conv
        conv = ChatConversation(
            family_id=auth.family_id, kind="direct", direct_key=key,
            name=None, created_by=auth.user_id,
        )
        db.add(conv)
        db.flush()
        for uid in (auth.user_id, other.id):
            db.add(ChatParticipant(family_id=auth.family_id, conversation_id=conv.id, user_id=uid))
        audit(db, auth, "chat.conversation.create", str(conv.id), {"kind": "direct"})
        db.commit()
    return conv


def chat_ensure_defaults(db: Session, auth: Auth):
    """Crea le conversazioni di base: genitore-figlio e gruppo famiglia."""
    admin = db.get(User, auth.user_id) if auth.is_admin else db.execute(
        select(User).where(User.family_id == auth.family_id, User.role == "admin", User.active.is_(True))
    ).scalar_one_or_none()
    if not admin or not admin.active:
        return
    if auth.is_admin:
        kids = db.execute(
            select(User).where(User.family_id == auth.family_id, User.role == "child", User.active.is_(True))
        ).scalars().all()
        for kid in kids:
            try:
                chat_get_or_create_direct(db, auth, kid.id)
            except HTTPException:
                # Un figlio con chat disabilitata non deve bloccare le altre chat.
                db.rollback()
    elif admin.id != auth.user_id:
        try:
            chat_get_or_create_direct(db, auth, admin.id)
        except HTTPException:
            db.rollback()
    key = f"family_group:{auth.family_id}"
    conv = db.execute(
        select(ChatConversation).where(ChatConversation.family_id == auth.family_id, ChatConversation.system_key == key)
    ).scalar_one_or_none()
    if conv:
        return
    with _chat_lock:
        conv = db.execute(select(ChatConversation).where(ChatConversation.system_key == key)).scalar_one_or_none()
        if conv:
            return
        users = db.execute(select(User).where(User.family_id == auth.family_id, User.active.is_(True))).scalars().all()
        eligible = [u for u in users if chat_user_allowed(u, chat_permission_for(db, auth.family_id, u.id))]
        if len(eligible) < 2:
            return
        conv = ChatConversation(
            family_id=auth.family_id, kind="group", name="Gruppo famiglia",
            system_key=key, created_by=admin.id,
        )
        db.add(conv)
        db.flush()
        for u in eligible:
            db.add(ChatParticipant(family_id=auth.family_id, conversation_id=conv.id, user_id=u.id))
        audit(db, auth, "chat.conversation.create", str(conv.id), {"kind": "group", "system": True})
        db.commit()


def chat_participation(db: Session, auth: Auth, conversation_id: int):
    conv = db.get(ChatConversation, conversation_id)
    if not conv or conv.family_id != auth.family_id or not conv.active:
        raise HTTPException(404, "Conversazione non disponibile")
    part = db.execute(
        select(ChatParticipant).where(
            ChatParticipant.conversation_id == conv.id, ChatParticipant.user_id == auth.user_id,
            ChatParticipant.family_id == auth.family_id,
        )
    ).scalar_one_or_none()
    if not part:
        raise HTTPException(403, "Non partecipi a questa conversazione")
    return conv, part


def chat_avatar_for(db: Session, family_id: int, user: User | None) -> str:
    if not user:
        return "👤"
    child = db.execute(
        select(Child).where(Child.family_id == family_id, Child.user_id == user.id)
    ).scalar_one_or_none()
    return child.avatar if child else ("🧑‍🏫" if user.role == "admin" else "🧒")


def chat_message_public(db: Session, message: ChatMessage, viewer_id: int) -> dict:
    readers = db.execute(
        select(ChatReceipt.user_id).where(ChatReceipt.message_id == message.id)
    ).scalars().all()
    attachment = None
    if message.attachment_path:
        attachment = {
            "name": message.attachment_name or "allegato",
            "type": message.attachment_type or "application/octet-stream",
            "size": message.attachment_size or 0,
            "url": f"/chat/messages/{message.id}/attachment",
        }
    return {
        "id": message.id,
        "conversation_id": message.conversation_id,
        "sender_id": message.sender_id,
        "sender_name": message.sender_name or "Utente rimosso",
        "body": message.body or "",
        "created_at": message.created_at.isoformat() + "Z",
        "time": message.created_at.strftime("%H:%M"),
        "attachment": attachment,
        "read_by": list(readers),
        "mine": message.sender_id == viewer_id,
    }


def chat_conversation_public(db: Session, conv: ChatConversation, part: ChatParticipant, auth: Auth) -> dict:
    participants = db.execute(
        select(ChatParticipant).where(ChatParticipant.conversation_id == conv.id)
    ).scalars().all()
    people = []
    for p in participants:
        u = db.get(User, p.user_id)
        child_id = None
        if u and u.role == "child":
            ch = db.execute(select(Child).where(Child.family_id == conv.family_id, Child.user_id == u.id)).scalar_one_or_none()
            child_id = ch.id if ch else None
        people.append({
            "id": p.user_id,
            "name": u.name if u else "Utente rimosso",
            "role": u.role if u else "",
            "active": bool(u and u.active),
            "avatar": chat_avatar_for(db, conv.family_id, u),
            "child_id": child_id,
        })
    last = db.execute(
        select(ChatMessage).where(ChatMessage.conversation_id == conv.id)
        .order_by(ChatMessage.id.desc()).limit(1)
    ).scalar_one_or_none()
    unread = db.execute(
        select(func.count(ChatMessage.id)).where(
            ChatMessage.conversation_id == conv.id,
            ChatMessage.id > (part.last_read_message_id or 0),
            or_(ChatMessage.sender_id != auth.user_id, ChatMessage.sender_id.is_(None)),
        )
    ).scalar_one()
    preview = last.body if last and last.body else ("📎 Immagine" if last and last.attachment_path else "")
    if last and not last.body and last.attachment_path and not (last.attachment_type or "").startswith("image/"):
        preview = "📎 Allegato"
    return {
        "id": conv.id,
        "kind": conv.kind,
        "name": conv.name or ", ".join(p["name"] for p in people if p["id"] != auth.user_id),
        "active": conv.active,
        "created_at": conv.created_at.strftime("%d/%m/%Y %H:%M"),
        "participants": people,
        "last_message_id": last.id if last else 0,
        "last_message": preview[:140],
        "last_message_at": last.created_at.strftime("%H:%M") if last else "",
        "last_message_date": last.created_at.strftime("%d/%m/%Y") if last else "",
        "last_sender": last.sender_name if last else "",
        "unread": unread,
        "last_read_message_id": part.last_read_message_id or 0,
    }


async def _chat_broadcast(user_ids: set[int], payload: dict):
    for uid in set(user_ids):
        for ws in list(_chat_connections.get(uid, set())):
            try:
                await ws.send_json(payload)
            except Exception:
                _chat_connections.get(uid, set()).discard(ws)


def chat_broadcast_sync(user_ids: set[int], payload: dict):
    """Notifica i client WebSocket; il polling /chat/events è il fallback."""
    loop = _chat_loop
    if loop is not None and loop.is_running():
        asyncio.run_coroutine_threadsafe(_chat_broadcast(user_ids, payload), loop)


def chat_validate_attachment(filename: str, data: bytes) -> tuple[str, str, str]:
    name = os.path.basename(filename or "allegato").strip()
    ext = name.rsplit(".", 1)[-1].lower() if "." in name else ""
    if ext not in CHAT_ALLOWED_ATTACHMENTS:
        raise HTTPException(400, "Formato allegato non consentito (jpg, png, gif, webp, pdf, txt)")
    if len(data) > CHAT_MAX_ATTACHMENT_BYTES:
        raise HTTPException(413, "Allegato troppo grande (massimo 10 MB)")
    if not data:
        raise HTTPException(400, "Allegato vuoto")
    if ext in CHAT_MAGIC and not any(data.startswith(sig) for sig in CHAT_MAGIC[ext]):
        raise HTTPException(400, "Contenuto dell'allegato non valido")
    if ext == "txt":
        try:
            data.decode("utf-8")
        except UnicodeDecodeError:
            raise HTTPException(400, "Il file di testo deve essere in UTF-8")
    return ext, CHAT_ALLOWED_ATTACHMENTS[ext], name[:200]


def create_chat_message(db: Session, auth: Auth, conversation_id: int, body: str = "",
                        attachment: dict | None = None) -> dict:
    conv, part = chat_participation(db, auth, conversation_id)
    if not conv.active:
        raise HTTPException(400, "Conversazione chiusa")
    me = db.get(User, auth.user_id)
    if not chat_user_allowed(me, chat_permission_for(db, auth.family_id, auth.user_id)):
        raise HTTPException(403, "La tua chat è stata disabilitata")
    body = (body or "").strip()
    if len(body) > CHAT_MAX_BODY_CHARS:
        raise HTTPException(400, f"Messaggio troppo lungo (massimo {CHAT_MAX_BODY_CHARS} caratteri)")
    if not body and not attachment:
        raise HTTPException(400, "Scrivi un messaggio o allega un file")
    msg = ChatMessage(
        family_id=auth.family_id, conversation_id=conv.id, sender_id=auth.user_id,
        sender_name=auth.name, body=body,
        attachment_path=attachment["path"] if attachment else None,
        attachment_name=attachment["name"] if attachment else None,
        attachment_type=attachment["type"] if attachment else None,
        attachment_size=attachment["size"] if attachment else 0,
    )
    db.add(msg)
    db.flush()
    part.last_read_message_id = msg.id
    part.last_read_at = datetime.utcnow()
    participants = db.execute(
        select(ChatParticipant).where(ChatParticipant.conversation_id == conv.id)
    ).scalars().all()
    recipients: set[int] = set()
    for p in participants:
        if p.user_id == auth.user_id:
            continue
        recipient = db.get(User, p.user_id)
        if not chat_user_allowed(recipient, chat_permission_for(db, auth.family_id, p.user_id)):
            continue
        recipients.add(p.user_id)
        preview = body[:90] if body else ("📷 Immagine" if (attachment or {}).get("type", "").startswith("image/") else "📎 Allegato")
        push_to_user(db, p.user_id, f"{auth.name} 💬", preview, {
            "kind": "chat_message", "conversation_id": str(conv.id),
            "message_id": str(msg.id), "sender_id": str(auth.user_id),
        })
    audit(db, auth, "chat.message.send", str(conv.id), {"message_id": msg.id, "attachment": bool(attachment)})
    db.commit()
    payload = chat_message_public(db, msg, auth.user_id)
    chat_broadcast_sync(recipients | {auth.user_id}, {"type": "message", "conversation_id": conv.id, "message": payload})
    return payload


def mark_chat_read(db: Session, auth: Auth, conversation_id: int, upto_id: int | None = None) -> dict:
    conv, part = chat_participation(db, auth, conversation_id)
    stmt = (
        select(ChatMessage.id)
        .where(
            ChatMessage.conversation_id == conv.id,
            or_(ChatMessage.sender_id != auth.user_id, ChatMessage.sender_id.is_(None)),
        )
        .order_by(ChatMessage.id.asc())
    )
    if upto_id and upto_id > 0:
        stmt = stmt.where(ChatMessage.id <= upto_id)
    ids = db.execute(stmt.limit(500)).scalars().all()
    existing = set()
    if ids:
        existing = set(db.execute(
            select(ChatReceipt.message_id).where(
                ChatReceipt.user_id == auth.user_id, ChatReceipt.message_id.in_(ids)
            )
        ).scalars().all())
    for mid in ids:
        if mid not in existing:
            db.add(ChatReceipt(
                family_id=auth.family_id, message_id=mid, user_id=auth.user_id,
            ))
    newest = max(ids) if ids else 0
    part.last_read_message_id = max(part.last_read_message_id or 0, newest)
    part.last_read_at = datetime.utcnow()
    db.commit()
    participants = db.execute(
        select(ChatParticipant.user_id).where(ChatParticipant.conversation_id == conv.id)
    ).scalars().all()
    chat_broadcast_sync(set(participants), {
        "type": "read", "conversation_id": conv.id,
        "user_id": auth.user_id, "message_id": part.last_read_message_id,
    })
    return {"ok": True, "read": len(ids) - len(existing), "last_read_message_id": part.last_read_message_id}


@app.post("/chat/conversations/ensure")
def chat_ensure(auth: Auth = Depends(current_auth), db: Session = Depends(get_db)):
    chat_ensure_defaults(db, auth)
    return {"ok": True}


@app.get("/chat/contacts")
def chat_contacts(db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    """Persone con cui l'utente può aprire una chat, secondo i consensi admin."""
    users = db.execute(
        select(User).where(
            User.family_id == auth.family_id, User.active.is_(True), User.id != auth.user_id
        ).order_by(User.id)
    ).scalars().all()
    me_perm = chat_permission_for(db, auth.family_id, auth.user_id)
    out = []
    for u in users:
        if not chat_user_allowed(u, chat_permission_for(db, auth.family_id, u.id)):
            continue
        if not auth.is_admin and u.role != "admin" and (not me_perm or not me_perm.peer_chat):
            continue
        out.append({
            "id": u.id, "name": u.name, "role": u.role,
            "avatar": chat_avatar_for(db, auth.family_id, u),
        })
    return out


@app.get("/chat/conversations")
def chat_conversations(db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    chat_ensure_defaults(db, auth)
    rows = db.execute(
        select(ChatConversation)
        .join(ChatParticipant, ChatParticipant.conversation_id == ChatConversation.id)
        .where(
            ChatParticipant.user_id == auth.user_id,
            ChatParticipant.family_id == auth.family_id,
            ChatConversation.family_id == auth.family_id,
        )
    ).scalars().all()
    out = []
    for conv in rows:
        part = db.execute(
            select(ChatParticipant).where(
                ChatParticipant.conversation_id == conv.id, ChatParticipant.user_id == auth.user_id
            )
        ).scalar_one_or_none()
        if part:
            out.append(chat_conversation_public(db, conv, part, auth))
    out.sort(key=lambda c: (c["last_message_id"], c["id"]), reverse=True)
    return out


@app.post("/chat/conversations/direct", status_code=201)
def chat_open_direct(payload: ChatDirectIn, db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    conv = chat_get_or_create_direct(db, auth, payload.user_id)
    part = db.execute(
        select(ChatParticipant).where(
            ChatParticipant.conversation_id == conv.id, ChatParticipant.user_id == auth.user_id
        )
    ).scalar_one()
    return chat_conversation_public(db, conv, part, auth)


@app.post("/chat/conversations", status_code=201)
def chat_create_group(payload: ChatGroupIn, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    name = (payload.name or "").strip()[:120]
    if not name:
        raise HTTPException(400, "Nome del gruppo obbligatorio")
    ids = {auth.user_id}
    for uid in payload.user_ids:
        if uid != auth.user_id:
            ids.add(uid)
    if len(ids) < 3:
        raise HTTPException(400, "Un gruppo deve avere almeno tre partecipanti")
    for uid in ids:
        user = db.get(User, uid)
        if not user or user.family_id != auth.family_id:
            raise HTTPException(404, "Partecipante non trovato nella famiglia")
        if not chat_user_allowed(user, chat_permission_for(db, auth.family_id, uid)):
            raise HTTPException(400, f"L'utente {user.name} non è disponibile per la chat")
    conv = ChatConversation(
        family_id=auth.family_id, kind="group", name=name, created_by=auth.user_id,
    )
    db.add(conv)
    db.flush()
    for uid in ids:
        db.add(ChatParticipant(family_id=auth.family_id, conversation_id=conv.id, user_id=uid))
    audit(db, auth, "chat.conversation.create", str(conv.id), {"kind": "group", "members": len(ids)})
    db.commit()
    part = db.execute(
        select(ChatParticipant).where(
            ChatParticipant.conversation_id == conv.id, ChatParticipant.user_id == auth.user_id
        )
    ).scalar_one()
    return chat_conversation_public(db, conv, part, auth)


@app.get("/chat/conversations/{conversation_id}")
def chat_conversation(conversation_id: int, db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    conv, part = chat_participation(db, auth, conversation_id)
    return chat_conversation_public(db, conv, part, auth)


@app.patch("/chat/conversations/{conversation_id}")
def chat_update_conversation(conversation_id: int, payload: ChatGroupIn,
                             db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    conv = db.get(ChatConversation, conversation_id)
    if not conv or conv.family_id != auth.family_id:
        raise HTTPException(404, "Conversazione non trovata")
    if conv.kind != "group":
        raise HTTPException(400, "Solo i gruppi possono essere modificati")
    if payload.name and payload.name.strip():
        conv.name = payload.name.strip()[:120]
    audit(db, auth, "chat.conversation.update", str(conv.id))
    db.commit()
    participants = db.execute(
        select(ChatParticipant.user_id).where(ChatParticipant.conversation_id == conv.id)
    ).scalars().all()
    chat_broadcast_sync(set(participants), {
        "type": "conversation_updated", "conversation_id": conv.id, "name": conv.name,
    })
    return {"ok": True, "name": conv.name}


@app.post("/chat/conversations/{conversation_id}/archive")
def chat_archive_conversation(conversation_id: int, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    conv = db.get(ChatConversation, conversation_id)
    if not conv or conv.family_id != auth.family_id:
        raise HTTPException(404, "Conversazione non trovata")
    conv.active = False
    audit(db, auth, "chat.conversation.archive", str(conv.id))
    db.commit()
    return {"ok": True}


@app.post("/chat/conversations/{conversation_id}/participants", status_code=201)
def chat_add_participants(conversation_id: int, payload: ChatParticipantsIn,
                          db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    conv = db.get(ChatConversation, conversation_id)
    if not conv or conv.family_id != auth.family_id:
        raise HTTPException(404, "Conversazione non trovata")
    if conv.kind != "group":
        raise HTTPException(400, "Le chat private non possono cambiare partecipanti")
    added = []
    for uid in set(payload.user_ids):
        user = db.get(User, uid)
        if not user or user.family_id != auth.family_id:
            raise HTTPException(404, "Partecipante non trovato nella famiglia")
        if not chat_user_allowed(user, chat_permission_for(db, auth.family_id, uid)):
            raise HTTPException(400, f"L'utente {user.name} non è autorizzato alla chat")
        exists = db.execute(
            select(ChatParticipant).where(
                ChatParticipant.conversation_id == conv.id, ChatParticipant.user_id == uid
            )
        ).scalar_one_or_none()
        if not exists:
            db.add(ChatParticipant(family_id=auth.family_id, conversation_id=conv.id, user_id=uid))
            added.append(uid)
    audit(db, auth, "chat.participants.add", str(conv.id), {"added": added})
    db.commit()
    if added:
        chat_broadcast_sync(set(added), {"type": "conversation_added", "conversation_id": conv.id})
    return {"ok": True, "added": added}


@app.delete("/chat/conversations/{conversation_id}/participants/{user_id}")
def chat_remove_participant(conversation_id: int, user_id: int,
                            db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    conv = db.get(ChatConversation, conversation_id)
    if not conv or conv.family_id != auth.family_id:
        raise HTTPException(404, "Conversazione non trovata")
    if conv.kind != "group":
        raise HTTPException(400, "Le chat private non possono cambiare partecipanti")
    if user_id == auth.user_id:
        raise HTTPException(400, "L'amministratore non può essere rimosso")
    part = db.execute(
        select(ChatParticipant).where(
            ChatParticipant.conversation_id == conv.id, ChatParticipant.user_id == user_id
        )
    ).scalar_one_or_none()
    if not part:
        raise HTTPException(404, "Partecipante non trovato")
    db.delete(part)
    audit(db, auth, "chat.participants.remove", str(conv.id), {"user_id": user_id})
    db.commit()
    chat_broadcast_sync({user_id}, {"type": "conversation_removed", "conversation_id": conv.id})
    return {"ok": True}


@app.get("/chat/conversations/{conversation_id}/messages")
def chat_messages(conversation_id: int, before_id: int = 0, after_id: int = 0, limit: int = 50,
                  db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    chat_participation(db, auth, conversation_id)
    limit = max(1, min(limit, 100))
    stmt = select(ChatMessage).where(ChatMessage.conversation_id == conversation_id)
    if before_id > 0:
        stmt = stmt.where(ChatMessage.id < before_id).order_by(ChatMessage.id.desc())
    elif after_id > 0:
        stmt = stmt.where(ChatMessage.id > after_id).order_by(ChatMessage.id.asc())
    else:
        stmt = stmt.order_by(ChatMessage.id.desc())
    rows = db.execute(stmt.limit(limit)).scalars().all()
    if not after_id > 0:
        rows = list(reversed(rows))
    return [chat_message_public(db, m, auth.user_id) for m in rows]


@app.post("/chat/conversations/{conversation_id}/messages", status_code=201)
def chat_send_message(conversation_id: int, payload: ChatMessageIn,
                      db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    return create_chat_message(db, auth, conversation_id, payload.body)


@app.post("/chat/conversations/{conversation_id}/messages/upload", status_code=201)
async def chat_send_attachment(conversation_id: int, body: str = Form(""),
                                attachment: UploadFile = File(...),
                                db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    # Autorizzazione prima di leggere/salvare qualsiasi contenuto.
    chat_participation(db, auth, conversation_id)
    data = await attachment.read(CHAT_MAX_ATTACHMENT_BYTES + 1)
    ext, mime, safe_name = chat_validate_attachment(attachment.filename or "", data)
    rel = f"chat_{uuid.uuid4().hex}.{ext}"
    (CHAT_DIR / rel).write_bytes(data)
    try:
        return create_chat_message(db, auth, conversation_id, body, {
            "path": rel, "name": safe_name, "type": mime, "size": len(data),
        })
    except Exception:
        # Evita file orfani se il messaggio viene rifiutato.
        try:
            (CHAT_DIR / rel).unlink()
        except OSError:
            pass
        raise


@app.post("/chat/conversations/{conversation_id}/read")
def chat_read(conversation_id: int, payload: ChatReadIn | None = None,
              db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    return mark_chat_read(db, auth, conversation_id, payload.message_id if payload else None)


@app.get("/chat/messages/{message_id}/attachment")
def chat_attachment(message_id: int, db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    msg = db.get(ChatMessage, message_id)
    if not msg or msg.family_id != auth.family_id or not msg.attachment_path:
        raise HTTPException(404, "Allegato non trovato")
    chat_participation(db, auth, msg.conversation_id)
    path = (CHAT_DIR / os.path.basename(msg.attachment_path)).resolve()
    if path.parent != CHAT_DIR.resolve() or not path.exists():
        raise HTTPException(404, "Allegato non disponibile")
    mime = msg.attachment_type or "application/octet-stream"
    return FileResponse(
        str(path), media_type=mime, filename=msg.attachment_name or path.name,
        content_disposition_type="inline" if mime.startswith("image/") else "attachment",
    )


@app.get("/chat/unread")
def chat_unread(db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    chat_ensure_defaults(db, auth)
    rows = db.execute(
        select(ChatConversation.id, ChatParticipant.last_read_message_id)
        .join(ChatParticipant, ChatParticipant.conversation_id == ChatConversation.id)
        .where(
            ChatConversation.family_id == auth.family_id,
            ChatParticipant.user_id == auth.user_id,
            ChatParticipant.family_id == auth.family_id,
        )
    ).all()
    counts = {}
    total = 0
    for conv_id, cursor in rows:
        n = db.execute(
            select(func.count(ChatMessage.id)).where(
                ChatMessage.conversation_id == conv_id,
                ChatMessage.id > (cursor or 0),
                or_(ChatMessage.sender_id != auth.user_id, ChatMessage.sender_id.is_(None)),
            )
        ).scalar_one()
        if n:
            counts[str(conv_id)] = n
            total += n
    return {"total": total, "conversations": counts}


@app.get("/chat/events")
def chat_events(after_message: int = 0, after_receipt: int = 0,
                db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    """Fallback polling: eventi nuovi dalla famiglia dell'utente.

    Con -1 il client inizializza i cursori senza ricevere la cronologia passata.
    """
    max_message = db.execute(
        select(func.max(ChatMessage.id)).where(ChatMessage.family_id == auth.family_id)
    ).scalar_one() or 0
    max_receipt = db.execute(
        select(func.max(ChatReceipt.id)).where(ChatReceipt.family_id == auth.family_id)
    ).scalar_one() or 0
    if after_message < 0 or after_receipt < 0:
        return {"messages": [], "receipts": [], "last_message_id": max_message, "last_receipt_id": max_receipt}
    mine = db.execute(
        select(ChatParticipant.conversation_id).where(
            ChatParticipant.user_id == auth.user_id, ChatParticipant.family_id == auth.family_id
        )
    ).scalars().all()
    messages = []
    receipts = []
    if mine:
        msgs = db.execute(
            select(ChatMessage).where(
                ChatMessage.family_id == auth.family_id,
                ChatMessage.conversation_id.in_(mine),
                ChatMessage.id > after_message,
            ).order_by(ChatMessage.id.asc()).limit(100)
        ).scalars().all()
        messages = [chat_message_public(db, m, auth.user_id) for m in msgs]
        recs = db.execute(
            select(ChatReceipt).join(ChatMessage, ChatMessage.id == ChatReceipt.message_id).where(
                ChatReceipt.family_id == auth.family_id,
                ChatReceipt.id > after_receipt,
                ChatMessage.conversation_id.in_(mine),
            ).order_by(ChatReceipt.id.asc()).limit(100)
        ).scalars().all()
        receipts = [{"id": r.id, "message_id": r.message_id, "user_id": r.user_id} for r in recs]
    last_message = max([m["id"] for m in messages] + [after_message])
    last_receipt = max([r["id"] for r in receipts] + [after_receipt])
    return {"messages": messages, "receipts": receipts,
            "last_message_id": last_message, "last_receipt_id": last_receipt}


@app.get("/admin/chat/permissions")
def admin_chat_permissions(db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    users = db.execute(select(User).where(User.family_id == auth.family_id).order_by(User.id)).scalars().all()
    return [{
        "id": u.id, "name": u.name, "role": u.role, "active": u.active,
        "avatar": chat_avatar_for(db, auth.family_id, u),
        "can_chat": u.role == "admin" or (
            (p := chat_permission_for(db, auth.family_id, u.id)) is None or bool(p.can_chat)
        ),
        "peer_chat": bool((p := chat_permission_for(db, auth.family_id, u.id)) and p.peer_chat),
    } for u in users]


@app.api_route("/admin/chat/permissions/{user_id}", methods=["PUT", "PATCH"])
def admin_set_chat_permission(user_id: int, payload: ChatPermissionIn,
                              db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    user = db.get(User, user_id)
    if not user or user.family_id != auth.family_id:
        raise HTTPException(404, "Utente non trovato nella famiglia")
    if user.id == auth.user_id and payload.can_chat is False:
        raise HTTPException(400, "Non puoi disabilitare la chat dell'amministratore")
    row = chat_permission_for(db, auth.family_id, user_id, create=True)
    if payload.can_chat is not None:
        row.can_chat = bool(payload.can_chat)
    if payload.peer_chat is not None:
        row.peer_chat = bool(payload.peer_chat)
    row.updated_by = auth.user_id
    audit(db, auth, "chat.permission.update", str(user_id), {
        "can_chat": row.can_chat, "peer_chat": row.peer_chat,
    })
    db.commit()
    return {"ok": True, "user_id": user_id, "can_chat": row.can_chat, "peer_chat": row.peer_chat}


@app.get("/admin/chat/conversations")
def admin_chat_conversations(db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    rows = db.execute(
        select(ChatConversation).where(ChatConversation.family_id == auth.family_id)
        .order_by(ChatConversation.id.desc())
    ).scalars().all()
    out = []
    for conv in rows:
        parts = db.execute(
            select(ChatParticipant).where(ChatParticipant.conversation_id == conv.id)
        ).scalars().all()
        user_ids = [p.user_id for p in parts]
        last = db.execute(
            select(ChatMessage.id).where(ChatMessage.conversation_id == conv.id)
            .order_by(ChatMessage.id.desc()).limit(1)
        ).scalar_one_or_none()
        out.append({
            "id": conv.id, "kind": conv.kind, "name": conv.name or "", "active": conv.active,
            "participants": user_ids, "message_count": db.execute(
                select(func.count(ChatMessage.id)).where(ChatMessage.conversation_id == conv.id)
            ).scalar_one(),
            "last_message_id": last or 0,
        })
    return out


@app.delete("/admin/chat/conversations/{conversation_id}")
def admin_delete_chat(conversation_id: int, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    conv = db.get(ChatConversation, conversation_id)
    if not conv or conv.family_id != auth.family_id:
        raise HTTPException(404, "Conversazione non trovata")
    paths = db.execute(
        select(ChatMessage.attachment_path).where(
            ChatMessage.conversation_id == conv.id, ChatMessage.attachment_path.isnot(None)
        )
    ).scalars().all()
    audience = set(db.execute(
        select(ChatParticipant.user_id).where(ChatParticipant.conversation_id == conv.id)
    ).scalars().all())
    db.delete(conv)
    audit(db, auth, "chat.conversation.delete", str(conv.id))
    db.commit()
    for rel in paths:
        try:
            (CHAT_DIR / os.path.basename(rel)).unlink()
        except OSError:
            pass
    chat_broadcast_sync(audience, {"type": "conversation_removed", "conversation_id": conv.id})
    return {"ok": True}


def chat_ws_action(user_id: int, data: dict):
    """Esegue azioni WebSocket usando una sessione dedicata e la stessa autorizzazione HTTP."""
    db = SessionLocal()
    try:
        user = db.get(User, user_id)
        if not user or not user.active:
            return
        auth = Auth(user.id, user.family_id, user.role, user.name)
        if not chat_user_allowed(user, chat_permission_for(db, auth.family_id, auth.user_id)):
            return
        kind = data.get("type")
        cid = int(data.get("conversation_id") or 0)
        if kind == "send":
            create_chat_message(db, auth, cid, str(data.get("body") or ""))
        elif kind == "read":
            mid = data.get("message_id")
            mark_chat_read(db, auth, cid, int(mid) if mid else None)
    except Exception:
        db.rollback()
    finally:
        db.close()


@app.websocket("/ws/chat")
async def chat_websocket(websocket: WebSocket):
    # Nessun token o dato sensibile viene scritto nei log. Preferiamo l'header
    # Bearer (non finisce nei log del reverse proxy); la query resta compatibilità.
    auth_header = websocket.headers.get("authorization", "")
    token = auth_header.split(" ", 1)[1].strip() if auth_header.lower().startswith("bearer ") else ""
    if not token:
        token = websocket.query_params.get("token", "")
    if not token:
        await websocket.close(code=1008)
        return
    db = SessionLocal()
    user_id = 0
    try:
        try:
            payload = jwt.decode(token, JWT_SECRET, algorithms=["HS256"])
            user_id = int(payload["sub"])
        except Exception:
            await websocket.close(code=1008)
            return
        user = db.get(User, user_id)
        if not user or not user.active or not chat_user_allowed(
            user, chat_permission_for(db, user.family_id, user.id)
        ):
            await websocket.close(code=1008)
            return
        await websocket.accept()
        global _chat_loop
        _chat_loop = asyncio.get_running_loop()
        _chat_connections.setdefault(user_id, set()).add(websocket)
        await websocket.send_json({"type": "hello", "user_id": user_id})
        while True:
            raw = await websocket.receive_text()
            try:
                data = json.loads(raw)
            except Exception:
                continue
            if not isinstance(data, dict):
                continue
            if data.get("type") == "ping":
                await websocket.send_json({"type": "pong"})
            elif data.get("type") in ("send", "read"):
                await run_in_threadpool(chat_ws_action, user_id, data)
    except WebSocketDisconnect:
        pass
    except Exception:
        pass
    finally:
        if user_id:
            sockets = _chat_connections.get(user_id)
            if sockets:
                sockets.discard(websocket)
                if not sockets:
                    _chat_connections.pop(user_id, None)
        db.close()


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


# ───────────────────────── GPS / geofencing ─────────────────────────

STALE_STATUS_HOURS = 6
UNREACHABLE_HOURS = 12
STATUS_ALERT_COOLDOWN_HOURS = 12


def _parse_iso(value: str | None) -> datetime | None:
    if not value:
        return None
    try:
        return datetime.fromisoformat(value.replace("Z", "+00:00")).replace(tzinfo=None)
    except (ValueError, AttributeError):
        return None


def _haversine_m(lat1: float, lon1: float, lat2: float, lon2: float) -> float:
    import math
    r = 6371000.0
    p1, p2 = math.radians(lat1), math.radians(lat2)
    dp = math.radians(lat2 - lat1)
    dl = math.radians(lon2 - lon1)
    a = math.sin(dp / 2) ** 2 + math.cos(p1) * math.cos(p2) * math.sin(dl / 2) ** 2
    return 2 * r * math.asin(min(1.0, math.sqrt(a)))


def _validate_coords(lat: str | float, lon: str | float) -> tuple[float, float]:
    try:
        la, lo = float(lat), float(lon)
    except (ValueError, TypeError):
        raise HTTPException(400, "Coordinate non valide")
    if not (-90 <= la <= 90 and -180 <= lo <= 180):
        raise HTTPException(400, "Coordinate fuori intervallo")
    return la, lo


def _retention_days(db: Session, family_id: int) -> int:
    fam = db.get(Family, family_id)
    try:
        settings = json.loads(fam.settings_json or "{}") if fam else {}
    except (ValueError, TypeError):
        settings = {}
    try:
        days = int(settings.get("location_retention_days", 90))
    except (ValueError, TypeError):
        days = 90
    return max(1, min(days, 365))


def cleanup_location_data(db: Session, family_id: int) -> int:
    """Elimina solo i rilevamenti scaduti secondo la conservazione configurata."""
    cutoff = datetime.utcnow() - timedelta(days=_retention_days(db, family_id))
    removed = 0
    for model in (LocationPing, GeofenceEvent):
        rows = db.execute(select(model.id).where(model.family_id == family_id, model.created_at < cutoff)).scalars().all()
        if rows:
            db.execute(model.__table__.delete().where(model.id.in_(rows)))
            removed += len(rows)
    return removed


def _alert_once(db: Session, auth_or_family_id, key: str, title: str, body: str) -> bool:
    """Notifica gli admin una sola volta per finestra temporale, riutilizzando il sistema esistente."""
    family_id = auth_or_family_id.family_id if hasattr(auth_or_family_id, "family_id") else int(auth_or_family_id)
    now = datetime.utcnow()
    since = now - timedelta(hours=STATUS_ALERT_COOLDOWN_HOURS)
    exists = db.execute(
        select(AuditLog.id).where(
            AuditLog.family_id == family_id, AuditLog.action == key, AuditLog.created_at >= since
        )
    ).scalar_one_or_none()
    if exists:
        return False
    admins = db.execute(select(User.id).where(User.family_id == family_id, User.role == "admin", User.active.is_(True))).scalars().all()
    for uid in admins:
        notify(db, uid, title, body, family_id, kind="location_alert")
    db.add(AuditLog(family_id=family_id, actor_id=None, action=key, target="", detail="{}"))
    return True


def _state_for(db: Session, child_id: int, create: bool = False) -> LocationSharingState | None:
    row = db.execute(select(LocationSharingState).where(LocationSharingState.child_id == child_id)).scalar_one_or_none()
    if row is None and create:
        child = db.get(Child, child_id)
        row = LocationSharingState(family_id=child.family_id, child_id=child_id)
        db.add(row); db.flush()
    return row


def _evaluate_geofences(db: Session, auth: Auth, child, lat: float, lon: float,
                        accuracy_m: float, at: datetime) -> None:
    zones = db.execute(select(SafeZone).where(SafeZone.family_id == auth.family_id,
                                              SafeZone.child_id == child.id, SafeZone.enabled.is_(True))).scalars().all()
    child_name = child.name
    for zone in zones:
        zlat, zlon = _validate_coords(zone.lat, zone.lon)
        dist = _haversine_m(lat, lon, zlat, zlon)
        tolerance = min(max(accuracy_m, 0.0), 60.0)
        enter_limit = zone.radius_m + tolerance + 10
        exit_limit = zone.radius_m + tolerance + 60
        now_inside = dist <= enter_limit
        state = db.execute(select(GeofenceState).where(GeofenceState.zone_id == zone.id,
                                                       GeofenceState.child_id == child.id)).scalar_one_or_none()
        if state is None:
            # Stato iniziale: fuori zona. Un ingresso viene generato solo dopo
            # due rilevamenti consecutivi dentro (filtro anti falsi positivi).
            state = GeofenceState(family_id=auth.family_id, child_id=child.id, zone_id=zone.id,
                                  inside=False, since=at,
                                  confirmations=1 if now_inside else 0)
            db.add(state); db.flush()
            if not now_inside:
                continue

        # Conferme consecutive: evita falsi positivi con GPS impreciso.
        wants_change = now_inside != state.inside
        state.confirmations = (state.confirmations + 1) if wants_change else 0
        if state.confirmations < 2:
            continue
        state.inside = now_inside
        state.since = at
        state.confirmations = 0
        state.updated_at = at
        kind = "enter" if now_inside else "exit"
        if not (now_inside and zone.notify_enter) and not ((not now_inside) and zone.notify_exit):
            continue
        # Nessun evento duplicato: almeno 15 minuti tra due eventi uguali per zona.
        recent = db.execute(
            select(GeofenceEvent.id).where(GeofenceEvent.zone_id == zone.id,
                                           GeofenceEvent.child_id == child.id,
                                           GeofenceEvent.kind == kind,
                                           GeofenceEvent.created_at >= at - timedelta(minutes=15))
        ).scalar_one_or_none()
        if recent:
            continue
        ev = GeofenceEvent(family_id=auth.family_id, child_id=child.id, zone_id=zone.id, kind=kind,
                           lat=f"{lat:.6f}", lon=f"{lon:.6f}",
                           accuracy=str(accuracy_m) if accuracy_m else None, created_at=at)
        db.add(ev); db.flush()
        verb = "è arrivata a" if kind == "enter" else "è uscita da"
        title = f"{child_name} {verb} {zone.name}"
        body = f"{at.strftime('%d/%m/%Y %H:%M')} · rilevamento GPS"
        data = {"child_id": str(child.id), "zone_id": str(zone.id), "zone_name": zone.name,
                "geofence_kind": kind, "event_at": at.strftime("%d/%m/%Y %H:%M")}
        admins = db.execute(select(User.id).where(User.family_id == auth.family_id,
                                                  User.role == "admin", User.active.is_(True))).scalars().all()
        for uid in admins:
            notify(db, uid, title, body, auth.family_id, kind="geofence", data_extra=data)
        ev.notified = True
        audit(db, auth, f"gps.geofence.{kind}", zone.name, {"child_id": child.id, "zone_id": zone.id})


def _serialize_ping(r: LocationPing) -> dict:
    return {
        "lat": r.lat, "lon": r.lon,
        "accuracy": r.accuracy,
        "accuracy_m": float(r.accuracy) if _safe_float(r.accuracy) is not None else None,
        "speed_mps": _safe_float(r.speed_mps),
        "provider": r.provider,
        "battery_pct": r.battery_pct,
        "source": r.source or "device",
        "date": r.created_at.strftime("%d/%m/%Y %H:%M:%S"),
        "created_at": r.created_at.isoformat() + "Z",
        "recorded_at": r.recorded_at.isoformat() + "Z" if r.recorded_at else None,
    }


def _safe_float(value) -> float | None:
    try:
        return float(value) if value is not None and str(value) != "" else None
    except (ValueError, TypeError):
        return None


@app.post("/locations")
def post_location(payload: LocationIn, db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    child = require_own_child(db, auth, payload.child_id)
    lat, lon = _validate_coords(payload.lat, payload.lon)
    accuracy_m = _safe_float(payload.accuracy) or 0.0
    at = _parse_iso(payload.recorded_at) or datetime.utcnow()
    # Evita coordinate ripetute: stessa posizione entro 25 m e 3 minuti non viene salvata.
    last = db.execute(select(LocationPing).where(LocationPing.family_id == auth.family_id,
                                                 LocationPing.child_id == child.id)
                      .order_by(LocationPing.created_at.desc()).limit(1)).scalar_one_or_none()
    if last:
        la, lo = _validate_coords(last.lat, last.lon)
        # I rilevamenti provenienti dalla coda offline hanno recorded_at nel passato:
        # non devono essere confusi con duplicati del rilevamento più recente.
        replay = (payload.source or "device") == "offline_sync"
        if (not replay and _haversine_m(lat, lon, la, lo) < 25 and
                abs((at - last.created_at).total_seconds()) < 180):
            return {"ok": True, "saved": False, "reason": "duplicate"}

    row = LocationPing(
        family_id=auth.family_id, child_id=child.id,
        lat=f"{lat:.7f}", lon=f"{lon:.7f}",
        accuracy=str(payload.accuracy)[:32] if payload.accuracy else None,
        recorded_at=at, speed_mps=str(payload.speed_mps)[:32] if payload.speed_mps is not None else None,
        provider=(payload.provider or "device")[:32], battery_pct=payload.battery_pct,
        source=(payload.source or "device")[:24],
    )
    db.add(row); db.flush()
    _evaluate_geofences(db, auth, child, lat, lon, accuracy_m, at)
    state = _state_for(db, child.id, create=True)
    state.permission = "granted"
    state.gps_enabled = True
    state.service_running = True
    state.last_error = ""
    state.updated_at = datetime.utcnow()
    cleanup_location_data(db, auth.family_id)
    db.commit()
    return {"ok": True, "saved": True, "id": row.id}


@app.post("/location/sharing")
def update_sharing(payload: SharingStateIn, db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    child = require_own_child(db, auth, payload.child_id)
    state = _state_for(db, child.id, create=True)
    was_enabled = state.enabled
    state.enabled = bool(payload.enabled)
    state.permission = (payload.permission or "unknown")[:24]
    state.gps_enabled = bool(payload.gps_enabled)
    state.service_running = bool(payload.service_running)
    state.last_error = (payload.last_error or "")[:500]
    state.updated_at = datetime.utcnow()
    if was_enabled and not state.enabled:
        _alert_once(db, auth, "gps.alert.sharing_paused", "Condivisione posizione sospesa",
                    f"{child.name} ha sospeso la condivisione della posizione — {datetime.utcnow().strftime('%d/%m/%Y %H:%M')}")
    db.commit()
    return {"ok": True}


def _sharing_dict(state: LocationSharingState | None) -> dict:
    if state is None:
        return {"enabled": False, "permission": "unknown", "gps_enabled": False,
                "service_running": False, "last_error": "", "updated_at": None}
    return {"enabled": state.enabled, "permission": state.permission, "gps_enabled": state.gps_enabled,
            "service_running": state.service_running, "last_error": state.last_error,
            "updated_at": state.updated_at.isoformat() + "Z"}


@app.get("/location/state")
def my_location_state(db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    ids = visible_child_ids(db, auth)
    if not ids:
        raise HTTPException(403, "Nessun profilo figlio associato")
    state = _state_for(db, ids[0])
    return _sharing_dict(state)


@app.get("/location/latest/{child_id}")
def latest_location(child_id: int, db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    child = child_in_family(db, auth.family_id, child_id)
    if not auth.is_admin and child.user_id != auth.user_id:
        raise HTTPException(403, "Non autorizzato")
    ping = db.execute(select(LocationPing).where(LocationPing.family_id == auth.family_id,
                                                 LocationPing.child_id == child_id)
                      .order_by(LocationPing.created_at.desc()).limit(1)).scalar_one_or_none()
    device = db.execute(select(Device).where(Device.family_id == auth.family_id,
                                             Device.child_id == child_id)
                        .order_by(Device.last_seen.desc()).limit(1)).scalar_one_or_none()
    state = _state_for(db, child_id)
    now = datetime.utcnow()
    last_seen = ping.created_at if ping else None
    age = (now - last_seen).total_seconds() if last_seen else None
    gps_status = "no_data"
    if state and state.permission in ("denied", "restricted"):
        gps_status = "permission_denied"
    elif state and not state.gps_enabled:
        gps_status = "gps_disabled"
    elif ping:
        gps_status = "stale" if age and age > 900 else "ok"
    device_status = "unknown"
    if device:
        device_status = "online" if (now - device.last_seen).total_seconds() < 900 else "offline"
    result = {
        "child_id": child_id, "child_name": child.name,
        "location": _serialize_ping(ping) if ping else None,
        "permission": (state.permission if state else "unknown"),
        "sharing": _sharing_dict(state),
        "gps_status": gps_status,
        "device_status": device_status,
        "device_last_seen": device.last_seen.isoformat() + "Z" if device else None,
        "last_sync": device.last_seen.isoformat() + "Z" if device else None,
        "age_seconds": int(age) if age is not None else None,
        "fresh": bool(ping and age is not None and age <= 900),
    }
    if auth.is_admin:
        if age is not None and age > STALE_STATUS_HOURS * 3600:
            _alert_once(db, auth, "gps.alert.stale", "Posizione non aggiornata",
                        f"Posizione di {child.name} non aggiornata da {int(age/3600)} ore — {now.strftime('%d/%m/%Y %H:%M')}")
        if device_status == "offline":
            _alert_once(db, auth, "gps.alert.offline", "Dispositivo non raggiungibile",
                        f"{child.name}: dispositivo offline — {now.strftime('%d/%m/%Y %H:%M')}")
        db.commit()
    return result


@app.get("/location/history/{child_id}")
def location_history(child_id: int, date: str | None = None, from_: str | None = None,
                     to: str | None = None, limit: int = 500,
                     db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    child = child_in_family(db, auth.family_id, child_id)
    if not auth.is_admin and child.user_id != auth.user_id:
        raise HTTPException(403, "Non autorizzato")
    start, end = None, None
    if date:
        try:
            start = datetime.strptime(date[:10], "%Y-%m-%d")
        except ValueError:
            raise HTTPException(400, "Data non valida (AAAA-MM-GG)")
        end = start + timedelta(days=1)
    else:
        start = _parse_iso(from_)
        end = _parse_iso(to)
    stmt = select(LocationPing).where(LocationPing.family_id == auth.family_id,
                                      LocationPing.child_id == child_id)
    if start:
        stmt = stmt.where(LocationPing.created_at >= start)
    if end:
        stmt = stmt.where(LocationPing.created_at < end)
    rows = db.execute(stmt.order_by(LocationPing.created_at.asc()).limit(min(max(limit, 1), 2000))).scalars().all()
    points = [_serialize_ping(r) for r in rows]
    segments = []
    total_m = 0.0
    for a, b in zip(points, points[1:]):
        la, lo = _validate_coords(a["lat"], a["lon"])
        lb, lb_on = _validate_coords(b["lat"], b["lon"])
        dist = _haversine_m(la, lo, lb, lb_on)
        if dist < 8:
            continue
        ta = a.get("recorded_at") or a["created_at"]
        tb = b.get("recorded_at") or b["created_at"]
        try:
            dur = (datetime.fromisoformat(tb.replace("Z", "+00:00")) -
                   datetime.fromisoformat(ta.replace("Z", "+00:00"))).total_seconds()
        except ValueError:
            dur = 0
        total_m += dist
        segments.append({"from": a, "to": b, "distance_m": round(dist), "duration_s": max(0, int(dur))})
    # Soste: raggruppamento di punti vicini nello stesso giorno, solo se i dati sono sufficienti.
    stops = []
    current = None
    for p in points:
        la, lo = _validate_coords(p["lat"], p["lon"])
        if current and _haversine_m(la, lo, current["_lat"], current["_lon"]) <= 60:
            current["end"] = p["created_at"]; current["_count"] += 1
        else:
            if current and current["_count"] >= 3:
                stops.append({k: v for k, v in current.items() if not k.startswith("_")})
            current = {"start": p["created_at"], "end": p["created_at"],
                       "lat": p["lat"], "lon": p["lon"], "_lat": la, "_lon": lo, "_count": 1}
    if current and current["_count"] >= 3:
        stops.append({k: v for k, v in current.items() if not k.startswith("_")})
    return {
        "child_id": child_id, "child_name": child.name,
        "date": date, "points": points, "segments": segments,
        "distance_m": round(total_m),
        "start_time": points[0]["created_at"] if points else None,
        "end_time": points[-1]["created_at"] if points else None,
        "stops": stops,
        "note": "Indirizzi e luoghi non vengono inventati: sono mostrati solo i dati GPS disponibili.",
    }


@app.get("/admin/locations/{child_id}")
def get_locations(child_id: int, limit: int = 20, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    child_in_family(db, auth.family_id, child_id)
    rows = db.execute(select(LocationPing).where(LocationPing.family_id == auth.family_id, LocationPing.child_id == child_id)
                      .order_by(LocationPing.created_at.desc()).limit(min(limit, 200))).scalars().all()
    return [_serialize_ping(r) for r in rows]


@app.get("/admin/zones/{child_id}")
def list_zones(child_id: int, db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    child = child_in_family(db, auth.family_id, child_id)
    if not auth.is_admin and child.user_id != auth.user_id:
        raise HTTPException(403, "Non autorizzato")
    rows = db.execute(select(SafeZone).where(SafeZone.family_id == auth.family_id,
                                             SafeZone.child_id == child_id).order_by(SafeZone.name)).scalars().all()
    return [{"id": z.id, "child_id": z.child_id, "name": z.name, "lat": z.lat, "lon": z.lon,
             "radius_m": z.radius_m, "enabled": z.enabled, "notify_enter": z.notify_enter,
             "notify_exit": z.notify_exit} for z in rows]


@app.post("/admin/zones", status_code=201)
def create_zone(payload: SafeZoneIn, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    child = child_in_family(db, auth.family_id, payload.child_id)
    lat, lon = _validate_coords(payload.lat, payload.lon)
    name = (payload.name or "").strip()[:120]
    if not name:
        raise HTTPException(400, "Nome zona mancante")
    z = SafeZone(family_id=auth.family_id, child_id=child.id, name=name,
                 lat=f"{lat:.7f}", lon=f"{lon:.7f}",
                 radius_m=max(25, min(int(payload.radius_m), 10000)),
                 enabled=bool(payload.enabled), notify_enter=bool(payload.notify_enter),
                 notify_exit=bool(payload.notify_exit))
    db.add(z)
    audit(db, auth, "gps.zone.create", name, {"child_id": child.id})
    db.commit()
    return {"ok": True, "id": z.id}


@app.patch("/admin/zones/{zone_id}")
def update_zone(zone_id: int, payload: SafeZoneIn, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    z = db.execute(select(SafeZone).where(SafeZone.id == zone_id,
                                          SafeZone.family_id == auth.family_id)).scalar_one_or_none()
    if z is None:
        raise HTTPException(404, "Zona non trovata")
    child_in_family(db, auth.family_id, payload.child_id)
    lat, lon = _validate_coords(payload.lat, payload.lon)
    z.name = (payload.name or "").strip()[:120] or z.name
    z.lat, z.lon = f"{lat:.7f}", f"{lon:.7f}"
    z.radius_m = max(25, min(int(payload.radius_m), 10000))
    z.enabled = bool(payload.enabled)
    z.notify_enter = bool(payload.notify_enter)
    z.notify_exit = bool(payload.notify_exit)
    z.updated_at = datetime.utcnow()
    audit(db, auth, "gps.zone.update", z.name, {"zone_id": z.id})
    db.commit()
    return {"ok": True}


@app.delete("/admin/zones/{zone_id}")
def delete_zone(zone_id: int, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    z = db.execute(select(SafeZone).where(SafeZone.id == zone_id,
                                          SafeZone.family_id == auth.family_id)).scalar_one_or_none()
    if z is None:
        raise HTTPException(404, "Zona non trovata")
    db.delete(z)
    audit(db, auth, "gps.zone.delete", z.name, {"zone_id": z.id})
    db.commit()
    return {"ok": True}


@app.get("/location/events/{child_id}")
def location_events(child_id: int, limit: int = 100, db: Session = Depends(get_db),
                    auth: Auth = Depends(current_auth)):
    child = child_in_family(db, auth.family_id, child_id)
    if not auth.is_admin and child.user_id != auth.user_id:
        raise HTTPException(403, "Non autorizzato")
    rows = db.execute(select(GeofenceEvent).where(GeofenceEvent.family_id == auth.family_id,
                                                 GeofenceEvent.child_id == child_id)
                      .order_by(GeofenceEvent.created_at.desc()).limit(min(limit, 200))).scalars().all()
    out = []
    for e in rows:
        zone = db.get(SafeZone, e.zone_id)
        out.append({"id": e.id, "zone": zone.name if zone else "-", "kind": e.kind,
                    "date": e.created_at.strftime("%d/%m/%Y %H:%M"),
                    "created_at": e.created_at.isoformat() + "Z", "notified": e.notified})
    return out


@app.get("/location/retention")
def get_retention(db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    fam = db.get(Family, auth.family_id)
    settings = {}
    try:
        settings = json.loads(fam.settings_json or "{}") if fam else {}
    except (ValueError, TypeError):
        pass
    return {"days": _retention_days(db, auth.family_id),
            "description": f"I rilevamenti GPS vengono conservati per {_retention_days(db, auth.family_id)} giorni e poi eliminati automaticamente."}


@app.patch("/location/retention")
def set_retention(days: int, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    fam = db.get(Family, auth.family_id)
    if fam is None:
        raise HTTPException(404, "Famiglia non trovata")
    try:
        settings = json.loads(fam.settings_json or "{}")
    except (ValueError, TypeError):
        settings = {}
    settings["location_retention_days"] = max(1, min(int(days), 365))
    fam.settings_json = json.dumps(settings)
    removed = cleanup_location_data(db, auth.family_id)
    audit(db, auth, "gps.retention.update", "", {"days": days, "removed": removed})
    db.commit()
    return {"ok": True, "days": settings["location_retention_days"], "removed": removed}


# ───────────────────────── Sicurezza: contatti, check-in, SOS ─────────────────────────

def _safety_iso(dt: datetime | None) -> str | None:
    return dt.isoformat() + "Z" if dt else None


def _cleanup_safety_data(db: Session, family_id: int) -> None:
    """Allinea la conservazione di check-in e SOS alla retention locazione configurata."""
    cutoff = datetime.utcnow() - timedelta(days=_retention_days(db, family_id))
    for model in (SafetyCheckIn, SosAlert):
        rows = db.execute(select(model.id).where(model.family_id == family_id, model.created_at < cutoff)).scalars().all()
        if rows:
            db.execute(model.__table__.delete().where(model.id.in_(rows)))


def _validate_contact_phone(phone: str) -> str:
    value = re.sub(r"\s+", " ", (phone or "").strip())[:40]
    if len(re.sub(r"\D", "", value)) < 3 or re.search(r"[^\d+\-()/. ]", value):
        raise HTTPException(400, "Numero di telefono non valido")
    return value


def _safety_scope(db: Session, auth: Auth, child_id: int | None) -> list[int]:
    ids = visible_child_ids(db, auth)
    if not ids:
        raise HTTPException(403, "Nessun profilo figlio associato")
    if child_id is None:
        return ids
    if child_id not in ids:
        raise HTTPException(403, "Non autorizzato per questo figlio")
    return [child_id]


def _safety_location(db: Session, family_id: int, child: Child, include: bool) -> tuple[str | None, str | None, datetime | None]:
    """Allega l'ultima posizione solo se la condivisione GPS è attiva e il dato è recente."""
    if not include:
        return None, None, None
    state = _state_for(db, child.id)
    if not state or not state.enabled:
        return None, None, None
    ping = db.execute(
        select(LocationPing).where(LocationPing.family_id == family_id, LocationPing.child_id == child.id)
        .order_by(LocationPing.created_at.desc()).limit(1)
    ).scalar_one_or_none()
    if not ping:
        return None, None, None
    at = ping.recorded_at or ping.created_at
    if (datetime.utcnow() - ping.created_at).total_seconds() > 1800:
        return None, None, None
    return ping.lat, ping.lon, at


def _contact_public(c: EmergencyContact, names: dict[int, str]) -> dict:
    return {
        "id": c.id, "child_id": c.child_id,
        "child_name": names.get(c.child_id, "") if c.child_id else "",
        "scope": "child" if c.child_id else "family",
        "name": c.name, "phone": c.phone, "relation": c.relation, "notes": c.notes,
        "created_at": _safety_iso(c.created_at), "updated_at": _safety_iso(c.updated_at),
    }


def _checkin_public(c: SafetyCheckIn, names: dict[int, str]) -> dict:
    return {
        "id": c.id, "child_id": c.child_id, "child_name": names.get(c.child_id, "Figlio"),
        "message": c.message, "status": c.status,
        "location": {"lat": c.lat, "lon": c.lon, "at": _safety_iso(c.location_at)}
                    if c.lat and c.lon else None,
        "acknowledged_at": _safety_iso(c.acknowledged_at),
        "created_at": _safety_iso(c.created_at),
    }


def _sos_public(s: SosAlert, names: dict[int, str]) -> dict:
    return {
        "id": s.id, "child_id": s.child_id, "child_name": names.get(s.child_id, "Figlio"),
        "message": s.message, "status": s.status,
        "location": {"lat": s.lat, "lon": s.lon, "at": _safety_iso(s.location_at)}
                    if s.lat and s.lon else None,
        "acknowledged_at": _safety_iso(s.acknowledged_at),
        "resolved_at": _safety_iso(s.resolved_at), "resolution_note": s.resolution_note,
        "created_at": _safety_iso(s.created_at),
    }


def _child_names(db: Session, family_id: int) -> dict[int, str]:
    return {r[0]: r[1] for r in db.execute(select(Child.id, Child.name).where(Child.family_id == family_id)).all()}


def _notify_safety_admins(db: Session, family_id: int, title: str, body: str,
                          kind: str, data_extra: dict):
    admins = db.execute(
        select(User.id).where(User.family_id == family_id, User.role == "admin", User.active.is_(True))
    ).scalars().all()
    for uid in admins:
        notify(db, uid, title, body, family_id, kind=kind, data_extra=data_extra)


@app.get("/safety/contacts")
def list_emergency_contacts(child_id: int | None = None, db: Session = Depends(get_db),
                            auth: Auth = Depends(current_auth)):
    ids = _safety_scope(db, auth, child_id)
    stmt = select(EmergencyContact).where(
        EmergencyContact.family_id == auth.family_id,
        or_(EmergencyContact.child_id.is_(None), EmergencyContact.child_id.in_(ids)),
    )
    if child_id is not None:
        stmt = stmt.where(or_(EmergencyContact.child_id.is_(None), EmergencyContact.child_id == child_id))
    rows = db.execute(stmt.order_by(EmergencyContact.child_id, EmergencyContact.name)).scalars().all()
    names = _child_names(db, auth.family_id)
    return [_contact_public(c, names) for c in rows]


@app.post("/safety/contacts", status_code=201)
def create_emergency_contact(payload: EmergencyContactIn, db: Session = Depends(get_db),
                             auth: Auth = Depends(admin_only)):
    name = (payload.name or "").strip()[:120]
    if not name:
        raise HTTPException(400, "Nome obbligatorio")
    phone = _validate_contact_phone(payload.phone)
    if payload.child_id is not None:
        child_in_family(db, auth.family_id, payload.child_id)
    c = EmergencyContact(
        family_id=auth.family_id, child_id=payload.child_id, name=name, phone=phone,
        relation=(payload.relation or "").strip()[:80], notes=(payload.notes or "").strip()[:300],
        created_by=auth.user_id,
    )
    db.add(c); db.flush()
    audit(db, auth, "safety.contact.create", str(c.id), {"child_id": c.child_id, "name": name})
    db.commit()
    return _contact_public(c, _child_names(db, auth.family_id))


@app.patch("/safety/contacts/{contact_id}")
def update_emergency_contact(contact_id: int, payload: EmergencyContactIn, db: Session = Depends(get_db),
                             auth: Auth = Depends(admin_only)):
    c = db.execute(select(EmergencyContact).where(EmergencyContact.id == contact_id,
                                                  EmergencyContact.family_id == auth.family_id)).scalar_one_or_none()
    if c is None:
        raise HTTPException(404, "Contatto non trovato")
    name = (payload.name or "").strip()[:120]
    if not name:
        raise HTTPException(400, "Nome obbligatorio")
    if payload.child_id is not None:
        child_in_family(db, auth.family_id, payload.child_id)
    c.name = name
    c.phone = _validate_contact_phone(payload.phone)
    c.relation = (payload.relation or "").strip()[:80]
    c.notes = (payload.notes or "").strip()[:300]
    c.child_id = payload.child_id
    audit(db, auth, "safety.contact.update", str(c.id), {"child_id": c.child_id, "name": name})
    db.commit()
    return _contact_public(c, _child_names(db, auth.family_id))


@app.delete("/safety/contacts/{contact_id}")
def delete_emergency_contact(contact_id: int, db: Session = Depends(get_db),
                             auth: Auth = Depends(admin_only)):
    c = db.execute(select(EmergencyContact).where(EmergencyContact.id == contact_id,
                                                  EmergencyContact.family_id == auth.family_id)).scalar_one_or_none()
    if c is None:
        raise HTTPException(404, "Contatto non trovato")
    db.delete(c)
    audit(db, auth, "safety.contact.delete", str(contact_id), {"name": c.name})
    db.commit()
    return {"ok": True}


@app.post("/safety/check-in", status_code=201)
def send_check_in(payload: SafetySignalIn, db: Session = Depends(get_db),
                  auth: Auth = Depends(current_auth)):
    if auth.is_admin:
        raise HTTPException(403, "Solo il dispositivo User può inviare un check-in")
    child = child_in_family(db, auth.family_id, payload.child_id)
    if child.user_id != auth.user_id:
        raise HTTPException(403, "Puoi inviare check-in solo per il tuo profilo")
    lat, lon, at = _safety_location(db, auth.family_id, child, payload.include_location)
    msg = (payload.message or "").strip()[:300]
    row = SafetyCheckIn(family_id=auth.family_id, child_id=child.id, message=msg,
                        lat=lat, lon=lon, location_at=at)
    db.add(row); db.flush()
    body = ("Sono al sicuro" + (f" — {msg}" if msg else ""))
    _notify_safety_admins(db, auth.family_id, f"Check-in di {child.name}", body, "checkin",
                          {"checkin_id": row.id, "child_id": child.id, "child_name": child.name})
    audit(db, auth, "safety.checkin", str(row.id),
          {"child_id": child.id, "location": bool(lat and lon)})
    _cleanup_safety_data(db, auth.family_id)
    db.commit()
    out = _checkin_public(row, _child_names(db, auth.family_id))
    out["location_included"] = bool(lat and lon)
    return out


@app.get("/safety/check-ins")
def list_check_ins(child_id: int | None = None, limit: int = 50, db: Session = Depends(get_db),
                   auth: Auth = Depends(current_auth)):
    ids = _safety_scope(db, auth, child_id)
    _cleanup_safety_data(db, auth.family_id)
    db.commit()
    rows = db.execute(
        select(SafetyCheckIn).where(SafetyCheckIn.family_id == auth.family_id, SafetyCheckIn.child_id.in_(ids))
        .order_by(SafetyCheckIn.created_at.desc()).limit(min(max(limit, 1), 200))
    ).scalars().all()
    names = _child_names(db, auth.family_id)
    return [_checkin_public(c, names) for c in rows]


@app.patch("/safety/check-ins/{checkin_id}/ack")
def ack_check_in(checkin_id: int, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    row = db.execute(select(SafetyCheckIn).where(SafetyCheckIn.id == checkin_id,
                                                 SafetyCheckIn.family_id == auth.family_id)).scalar_one_or_none()
    if row is None:
        raise HTTPException(404, "Check-in non trovato")
    if row.status != "acknowledged":
        row.status = "acknowledged"
        row.acknowledged_by = auth.user_id
        row.acknowledged_at = datetime.utcnow()
        audit(db, auth, "safety.checkin.ack", str(row.id), {"child_id": row.child_id})
        db.commit()
    return _checkin_public(row, _child_names(db, auth.family_id))


@app.post("/safety/sos", status_code=201)
def trigger_sos(payload: SafetySignalIn, db: Session = Depends(get_db),
                auth: Auth = Depends(current_auth)):
    if auth.is_admin:
        raise HTTPException(403, "Solo il dispositivo User può inviare un SOS")
    child = child_in_family(db, auth.family_id, payload.child_id)
    if child.user_id != auth.user_id:
        raise HTTPException(403, "Puoi inviare SOS solo per il tuo profilo")
    active = db.execute(select(SosAlert.id).where(
        SosAlert.family_id == auth.family_id, SosAlert.child_id == child.id, SosAlert.status == "active"
    )).scalar_one_or_none()
    if active:
        raise HTTPException(409, "Esiste già un allarme SOS attivo per questo figlio")
    last = db.execute(select(SosAlert.created_at).where(
        SosAlert.family_id == auth.family_id, SosAlert.child_id == child.id
    ).order_by(SosAlert.created_at.desc()).limit(1)).scalar_one_or_none()
    if last and (datetime.utcnow() - last).total_seconds() < 60:
        raise HTTPException(429, "Attendi un minuto prima di inviare un nuovo SOS")
    lat, lon, at = _safety_location(db, auth.family_id, child, payload.include_location)
    msg = (payload.message or "").strip()[:300]
    row = SosAlert(family_id=auth.family_id, child_id=child.id, message=msg,
                   lat=lat, lon=lon, location_at=at)
    db.add(row); db.flush()
    body = ("Richiesta di aiuto" + (f" — {msg}" if msg else ""))
    if lat and lon:
        body += f" · ultima posizione: {lat}, {lon}"
    _notify_safety_admins(db, auth.family_id, f"🚨 SOS di {child.name}", body, "sos_alert",
                          {"sos_id": row.id, "sos_status": "active", "child_id": child.id, "child_name": child.name})
    if child.user_id:
        notify(db, child.user_id, "SOS inviato", "I genitori sono stati avvisati. Resta al sicuro.",
               auth.family_id, kind="sos_status",
               data_extra={"sos_id": row.id, "sos_status": "active", "child_id": child.id})
    audit(db, auth, "safety.sos.trigger", str(row.id),
          {"child_id": child.id, "location": bool(lat and lon)})
    _cleanup_safety_data(db, auth.family_id)
    db.commit()
    out = _sos_public(row, _child_names(db, auth.family_id))
    out["location_included"] = bool(lat and lon)
    return out


@app.get("/safety/sos")
def list_sos(child_id: int | None = None, status: str | None = None, limit: int = 50,
             db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    ids = _safety_scope(db, auth, child_id)
    _cleanup_safety_data(db, auth.family_id)
    db.commit()
    stmt = select(SosAlert).where(SosAlert.family_id == auth.family_id, SosAlert.child_id.in_(ids))
    if status in ("active", "acknowledged", "resolved"):
        stmt = stmt.where(SosAlert.status == status)
    rows = db.execute(stmt.order_by(SosAlert.created_at.desc()).limit(min(max(limit, 1), 200))).scalars().all()
    names = _child_names(db, auth.family_id)
    return [_sos_public(s, names) for s in rows]


@app.patch("/safety/sos/{sos_id}")
def update_sos(sos_id: int, payload: SosUpdateIn, db: Session = Depends(get_db),
               auth: Auth = Depends(admin_only)):
    row = db.execute(select(SosAlert).where(SosAlert.id == sos_id,
                                            SosAlert.family_id == auth.family_id)).scalar_one_or_none()
    if row is None:
        raise HTTPException(404, "Allarme SOS non trovato")
    now = datetime.utcnow()
    if payload.action == "acknowledge":
        if row.status == "active":
            row.status = "acknowledged"
            row.acknowledged_by = auth.user_id
            row.acknowledged_at = now
            audit(db, auth, "safety.sos.ack", str(row.id), {"child_id": row.child_id})
        new_status = "acknowledged"
        title = "SOS preso in carico"
        body = "Un genitore ha preso in carico il tuo allarme."
    elif payload.action == "resolve":
        if row.status != "resolved":
            row.status = "resolved"
            if not row.acknowledged_at:
                row.acknowledged_by = auth.user_id
                row.acknowledged_at = now
            row.resolved_by = auth.user_id
            row.resolved_at = now
            row.resolution_note = (payload.note or "").strip()[:300]
            audit(db, auth, "safety.sos.resolve", str(row.id), {"child_id": row.child_id})
        new_status = "resolved"
        title = "SOS risolto"
        body = "Il tuo allarme SOS è stato chiuso dal genitore."
    else:
        raise HTTPException(400, "Azione non valida")
    child = db.get(Child, row.child_id)
    if child and child.user_id:
        notify(db, child.user_id, title, body, auth.family_id, kind="sos_status",
               data_extra={"sos_id": row.id, "sos_status": new_status, "child_id": row.child_id})
    db.commit()
    return _sos_public(row, _child_names(db, auth.family_id))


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
    db.commit()
    # Valuta al momento del report: registra superamenti dei limiti e avvisa genitori/figlio.
    try:
        _evaluate_child_day(db, child.id, payload.day[:10])
    except Exception:
        pass
    db.commit()
    return {"ok": True}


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
    tok = payload.resolved_token()
    if not tok:
        print(f"[FCM] /devices/register token mancante user_id={auth.user_id} keys=token/fcm_token/registration_token")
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


# ───────────────────────── LiveKit tokens (backend-only) ─────────────────────────

def _require_livekit_keys() -> None:
    if not LIVEKIT_API_KEY or not LIVEKIT_API_SECRET:
        raise RuntimeError("LIVEKIT_API_KEY / LIVEKIT_API_SECRET non configurati nel backend/.env")


def livekit_room_name(family_id: int, call_id: int) -> str:
    """Nome room determinístico e isolato per famiglia/chiamata."""
    return f"mfb-{family_id}-{call_id}"


def livekit_delete_room(room: str) -> bool:
    """Cancella una room LiveKit (revoca effettiva di tutte le sessioni attive)."""
    if not LIVEKIT_API_KEY or not LIVEKIT_API_SECRET:
        return False
    lk_admin_base = os.environ.get("LIVEKIT_ADMIN_URL", "http://127.0.0.1:7880")
    url = urllib.parse.urljoin(lk_admin_base.rstrip("/") + "/",
                               "twirp/livekit.RoomService/DeleteRoom")
    now = int(time.time())
    admin_jwt = jwt.encode({
        "iss": LIVEKIT_API_KEY,
        "sub": "myfamilybank-backend",
        "iat": now,
        "nbf": now,
        "exp": now + 60,
        "video": {"roomCreate": True, "roomAdmin": True},
    }, LIVEKIT_API_SECRET, algorithm="HS256")
    req = urllib.request.Request(
        url, data=json.dumps({"room": room}).encode(),
        headers={"Authorization": f"Bearer {admin_jwt}", "Content-Type": "application/json"},
        method="POST",
    )
    try:
        with urllib.request.urlopen(req, timeout=5) as resp:
            return 200 <= resp.status < 300
    except Exception as exc:
        # La revoca lato DB è già avvenuta; il room viene comunque chiuso
        # all'uscita degli ultimi partecipanti o allo scadere dei token.
        print(f"[livekit] DeleteRoom failed for {room}: {exc}")
        return False


def create_livekit_token(user, kind: str, call_id: int | None = None,
                         family_id: int | None = None,
                         ttl_seconds: int | None = None) -> tuple[str, str, str, datetime]:
    """Crea un token LiveKit (JWT HS256) temporaneo, firmato con le chiavi
    del server LiveKit (esclusivamente da backend).

    Grant minimi per ruolo/tipo: l'admin in ascolto ambientale può solo
    sottoscrivere (canPublish=False), gli altri partecipanti pubblicano
    solo le sorgenti necessarie (microfono / camera).
    """
    _require_livekit_keys()
    now = int(time.time())
    ttl = ttl_seconds if ttl_seconds is not None else LIVEKIT_TOKEN_TTL_SECONDS
    jti = uuid.uuid4().hex
    fid = family_id if family_id is not None else user.family_id
    room = livekit_room_name(fid, call_id) if call_id is not None else f"mfb-{fid}-{uuid.uuid4().hex[:8]}"
    identity = f"{user.role}:{user.id}"
    is_ambient_listener = (kind == "ambient" and user.role == "admin")
    can_publish = not is_ambient_listener
    sources = ["microphone"] if kind in ("audio", "ambient") else ["microphone", "camera"]
    if not can_publish:
        sources = []
    claims = {
        "iss": LIVEKIT_API_KEY,
        "sub": identity,
        "identity": identity,
        "name": user.name,
        "iat": now,
        "nbf": now,
        "exp": now + ttl,
        "jti": jti,
        "metadata": json.dumps({
            "family_id": fid,
            "user_id": user.id,
            "call_id": call_id,
            "kind": kind,
            "engine": "livekit",
        }),
        "video": {
            "room": room,
            "roomJoin": True,
            "canPublish": can_publish,
            "canSubscribe": True,
            "canPublishData": False,
            "canPublishSources": sources,
        },
    }
    token = jwt.encode(claims, LIVEKIT_API_SECRET, algorithm="HS256")
    expires_at = datetime.utcnow() + timedelta(seconds=ttl)
    return token, jti, room, expires_at


def revoke_media_tokens_for_call(db: Session, call_ids) -> int:
    """Revoca (soft-delete) tutti i token LiveKit associati a una chiamata
    e cancella la room LiveKit corrispondente."""
    if isinstance(call_ids, int):
        call_ids = [call_ids]
    total = 0
    rooms = set()
    for cid in call_ids:
        stmt = select(MediaToken).where(
            MediaToken.call_id == cid,
            MediaToken.revoked.is_(False),
        )
        rows = db.execute(stmt).scalars().all()
        for r in rows:
            r.revoked = True
            rooms.add(livekit_room_name(r.family_id, cid))
        total += len(rows)
    if total:
        db.commit()
    for room in rooms:
        livekit_delete_room(room)
    return total


class MediaTokenRequest(BaseModel):
    call_id: int | None = None
    kind: str | None = None


class MediaTokenRevokeRequest(BaseModel):
    call_id: int | None = None
    jti: str | None = None


@app.get("/media/engine")
def media_engine_info(auth: Auth = Depends(current_auth)):
    return {
        "media_engine": MEDIA_ENGINE,
        "livekit_url": LIVEKIT_PUBLIC_URL if MEDIA_ENGINE == "livekit" else None,
        "webrtc": True,  # WebRTC resta implementato come fallback
    }


@app.post("/media/token")
def create_media_token(payload: MediaTokenRequest, auth: Auth = Depends(current_auth),
                       db: Session = Depends(get_db)):
    if LIVEKIT_API_KEY == "" or LIVEKIT_API_SECRET == "":
        raise HTTPException(503, "Motore LiveKit non abilitato: LIVEKIT_API_KEY/SECRET mancanti")
    kind = payload.kind or "audio"
    if kind not in ("audio", "video", "ambient"):
        raise HTTPException(400, "Tipo non valido (audio|video|ambient)")
    if payload.call_id is not None:
        c = db.execute(select(CallSession).where(
            CallSession.id == payload.call_id,
            CallSession.family_id == auth.family_id,
        )).scalar_one_or_none()
        if c is None:
            raise HTTPException(404, "Chiamata non trovata")
        # Solo l'admin della famiglia o il figlio destinatario della chiamata
        # possono ottenere un token per quella chiamata.
        if not auth.is_admin and c.child_id not in visible_child_ids(db, auth):
            raise HTTPException(403, "Non autorizzato per questa chiamata")
    user = db.get(User, auth.user_id)
    if user is None:
        raise HTTPException(401, "Utente non disponibile")
    token, jti, room, expires_at = create_livekit_token(
        user, kind, call_id=payload.call_id, family_id=auth.family_id)
    mt = MediaToken(
        jti=jti, user_id=user.id, family_id=auth.family_id,
        call_id=payload.call_id, kind=kind, revoked=False,
        created_at=datetime.utcnow(), expires_at=expires_at,
    )
    db.add(mt)
    audit(db, auth, "media.token.create", str(payload.call_id or ""),
          {"kind": kind, "room": room, "jti": jti})
    db.commit()
    return {
        "token": token,
        "jti": jti,
        "room": room,
        "expires_at": expires_at.isoformat() + "Z",
        "media_engine": "livekit",
    }


@app.post("/media/tokens/revoke")
def revoke_media_tokens(payload: MediaTokenRevokeRequest, auth: Auth = Depends(current_auth),
                        db: Session = Depends(get_db)):
    stmt = select(MediaToken).where(
        MediaToken.family_id == auth.family_id,
        MediaToken.revoked.is_(False),
    )
    if payload.call_id is not None:
        stmt = stmt.where(MediaToken.call_id == payload.call_id)
    elif payload.jti is not None:
        stmt = stmt.where(MediaToken.jti == payload.jti)
    rows = db.execute(stmt).scalars().all()
    rooms = set()
    for r in rows:
        r.revoked = True
        if r.call_id is not None:
            rooms.add(livekit_room_name(r.family_id, r.call_id))
    audit(db, auth, "media.token.revoke", str(payload.call_id or payload.jti or ""),
          {"revoked": len(rows)})
    db.commit()
    for room in rooms:
        livekit_delete_room(room)
    return {"revoked": len(rows)}


@app.get("/calls/config")
def calls_config(db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    ids = visible_child_ids(db, auth)
    consent = _consent_for(db, ids[0]) if ids else None
    return {
        "iceServers": _ice_servers(auth.user_id),
        "max_seconds_default": 300,
        "supported": ["audio", "video", "ambient"],
        "consent_required": True,
        "consent_mode": "one_time",
        "one_time_consent_active": any(call_can_auto_accept(consent, t) for t in ("audio", "ambient", "video")),
        "recording": False,
        # Motore multimediale predefinito: livekit (LiveKit self-hosted)
        # oppure webrtc (fallback senza ricompilare le app).
        "media_engine": MEDIA_ENGINE,
        "livekit_url": LIVEKIT_PUBLIC_URL if MEDIA_ENGINE == "livekit" else None,
    }


@app.get("/calls/consent")
def get_call_consent(child_id: int | None = None, db: Session = Depends(get_db),
                     auth: Auth = Depends(current_auth)):
    ids = visible_child_ids(db, auth)
    if not ids:
        raise HTTPException(403, "Nessun profilo figlio associato")
    target = child_id if child_id is not None else ids[0]
    if target not in ids:
        raise HTTPException(403, "Non autorizzato")
    return consent_public(_consent_for(db, target), target)


@app.patch("/calls/consent")
def set_call_consent(payload: CallConsentIn, db: Session = Depends(get_db),
                     auth: Auth = Depends(current_auth)):
    # Il consenso può essere dato/revocato solo dal dispositivo User del figlio.
    if auth.is_admin:
        raise HTTPException(403, "Solo il dispositivo User può configurare il consenso")
    child = child_in_family(db, auth.family_id, payload.child_id)
    if child.user_id != auth.user_id:
        raise HTTPException(403, "Puoi configurare solo il tuo dispositivo")
    c = _consent_for(db, child.id, create=True)
    was_enabled = c.enabled
    c.enabled = bool(payload.enabled)
    c.audio = bool(payload.audio)
    c.ambient = bool(payload.ambient)
    c.video = bool(payload.video)
    c.permissions_granted = bool(payload.permissions_granted)
    now = datetime.utcnow()
    if c.enabled and not was_enabled:
        c.granted_at = now
        c.revoked_at = None
    elif not c.enabled:
        c.revoked_at = now
        c.granted_at = None
    c.updated_at = now
    # La revoca dal dispositivo del figlio interrompe anche tutte le sessioni
    # media già accettate: il client riceve hangup e chiude subito il microfono.
    if not c.enabled:
        active = db.execute(select(CallSession).where(
            CallSession.family_id == auth.family_id,
            CallSession.child_id == child.id,
            CallSession.status == "accepted",
        )).scalars().all()
        for session in active:
            session.status = "ended"
            session.ended_at = now
            session.ended_by = auth.user_id
            revoke_media_tokens_for_call(db, session.id)
            db.add(CallSignal(
                call_id=session.id, family_id=auth.family_id,
                sender_role=auth.role, kind="hangup", payload=""
            ))
            if session.requested_by:
                notify(db, session.requested_by, "Sessione terminata",
                       "Il figlio ha revocato il consenso e la sessione è stata interrotta.",
                       auth.family_id, kind="call_status",
                       data_extra={"call_id": session.id, "call_type": session.type, "call_status": "ended"})
    audit(db, auth, "call.consent.enable" if c.enabled else "call.consent.revoke", str(child.id),
          {"permissions_granted": c.permissions_granted, "audio": c.audio, "ambient": c.ambient, "video": c.video})
    db.commit()
    return consent_public(c)


@app.post("/calls/request", status_code=201)
def request_call(payload: CallRequestIn, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    child = child_in_family(db, auth.family_id, payload.child_id)
    if not child.user_id:
        raise HTTPException(400, "Figlio senza account utente")
    if payload.type not in ("audio", "video", "ambient"):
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

    # Se il dispositivo User ha dato il consenso una sola volta e i permessi
    # Android risultano concessi, la verifica parte senza chiedere di nuovo
    # all'utente. In caso contrario resta il flusso con ACCETTA/RIFIUTA.
    consent = _consent_for(db, child.id)
    auto = call_can_auto_accept(consent, payload.type)
    status = "accepted" if auto else "pending"
    c = CallSession(
        family_id=auth.family_id, child_id=child.id, requested_by=auth.user_id,
        type=payload.type, reason=(payload.reason or "")[:300],
        status=status, created_at=now,
        expires_at=now + timedelta(seconds=max_seconds + 60) if auto else now + timedelta(minutes=2),
        accepted_at=now if auto else None, consent_at=now if auto else None,
        max_seconds=max_seconds,
    )
    db.add(c); db.flush()
    if auto:
        title = "Ascolto ambientale avviato" if payload.type == "ambient" else f"Verifica {payload.type} avviata"
        body = (payload.reason or "Verifica familiare")[:180] + " · consenso già dato, indicatore visibile"
        kind = "call_status"
        data = {"call_id": c.id, "call_type": payload.type, "call_status": "accepted"}
    else:
        title = "Richiesta ascolto ambientale" if payload.type == "ambient" else f"Richiesta {payload.type}"
        body = (payload.reason or ("Il genitore richiede un ascolto ambientale. Devi accettare per attivare il microfono." if payload.type == "ambient" else "Il genitore richiede una verifica"))[:200]
        kind = "call_request"
        data = {"call_id": c.id, "call_type": payload.type, "call_status": "pending"}
    notify(db, child.user_id, title, body, auth.family_id, kind=kind,
           sender_id=auth.user_id, expires_at=c.expires_at, data_extra=data)
    if auto:
        notify(db, auth.user_id, "Verifica avviata", f"{child.name} ha il consenso attivo per {payload.type}.",
               auth.family_id, kind="call_status",
               data_extra={"call_id": c.id, "call_type": payload.type, "call_status": "accepted"})
    audit(db, auth, "call.auto_accept" if auto else "call.request", str(c.id),
          {"type": payload.type, "child_id": child.id})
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
            revoke_media_tokens_for_call(db, c.id)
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
        revoke_media_tokens_for_call(db, c.id)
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
        revoke_media_tokens_for_call(db, c.id)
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
            "target_cents": g.target_cents, "target_mvc": g.target_cents // 100,
            "target_eur": fmt_mvc(g.target_cents),
            "current_cents": bal, "current_eur": fmt_mvc(bal), "percent": pct,
        })
    return out


@app.post("/savings-goals", status_code=201)
def create_goal(payload: GoalIn, db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    child = require_own_child(db, auth, payload.child_id)
    if not (payload.name or "").strip():
        raise HTTPException(400, "Nome non valido")
    target = (payload.target_mvc * 100) if payload.target_mvc is not None else cents(payload.target_eur or 0)
    if target is None or target <= 0:
        raise HTTPException(400, "Obiettivo non valido")
    g = SavingsGoal(family_id=auth.family_id, child_id=child.id, name=payload.name.strip(), target_cents=target)
    db.add(g)
    db.commit()
    return {"id": g.id, "name": g.name, "target_cents": g.target_cents}


@app.patch("/savings-goals/{goal_id}")
def update_goal(goal_id: int, payload: GoalUpdateIn, db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    g = db.execute(
        select(SavingsGoal).where(SavingsGoal.id == goal_id, SavingsGoal.family_id == auth.family_id)
    ).scalar_one_or_none()
    if g is None:
        raise HTTPException(404, "Obiettivo non trovato")
    if not auth.is_admin:
        require_own_child(db, auth, g.child_id)

    if payload.child_id is not None:
        child = require_own_child(db, auth, payload.child_id)
        g.child_id = child.id
    if payload.name is not None:
        name = payload.name.strip()
        if not name:
            raise HTTPException(400, "Nome non valido")
        g.name = name
    if payload.target_mvc is not None or payload.target_eur is not None:
        target = (payload.target_mvc * 100) if payload.target_mvc is not None else cents(payload.target_eur or 0)
        if not target or target <= 0:
            raise HTTPException(400, "Obiettivo non valido")
        g.target_cents = target

    audit(db, auth, "savings_goal.update", g.name)
    db.commit()
    return {"ok": True, "id": g.id, "name": g.name, "target_cents": g.target_cents}


@app.delete("/savings-goals/{goal_id}")
def delete_goal(goal_id: int, db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    g = db.execute(
        select(SavingsGoal).where(SavingsGoal.id == goal_id, SavingsGoal.family_id == auth.family_id)
    ).scalar_one_or_none()
    if g is None:
        raise HTTPException(404, "Obiettivo non trovato")
    if not auth.is_admin:
        require_own_child(db, auth, g.child_id)
    name = g.name
    db.delete(g)
    audit(db, auth, "savings_goal.delete", name)
    db.commit()
    return {"ok": True}


@app.exception_handler(IntegrityError)
def integrity_handler(request: Request, exc: IntegrityError):
    return JSONResponse(status_code=409, content={"detail": "Operazione duplicata o non valida"})
# ═════════════════════════════════ Digital Wellbeing (Gestione del Tempo Digitale) ═════════════════════════════════

from datetime import timezone


class AppUsageLimit(Base):
    __tablename__ = "app_usage_limits"
    __table_args__ = (UniqueConstraint("family_id", "child_id", "package_name", name="uq_app_usage_limit"),)
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    child_id = Column(Integer, ForeignKey("children.id", ondelete="CASCADE"), nullable=False, index=True)
    package_name = Column(String(200), nullable=False)
    limit_minutes = Column(Integer, default=0, nullable=False)
    start_minute = Column(Integer, nullable=True)  # finestra oraria opzionale (0-1440)
    end_minute = Column(Integer, nullable=True)
    created_at = Column(DateTime, default=datetime.utcnow, nullable=False)
    updated_at = Column(DateTime, default=datetime.utcnow, onupdate=datetime.utcnow, nullable=False)


class TimeBlock(Base):
    __tablename__ = "time_blocks"
    __table_args__ = (UniqueConstraint("family_id", "child_id", "start_minute", "end_minute", name="uq_time_block"),)
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    child_id = Column(Integer, ForeignKey("children.id", ondelete="CASCADE"), nullable=False, index=True)
    start_minute = Column(Integer, nullable=False)
    end_minute = Column(Integer, nullable=False)
    mode = Column(String(16), default="free", nullable=False)  # study|night|free
    label = Column(String(120), default="", nullable=False)
    active = Column(Boolean, default=True, nullable=False)
    notified_start = Column(Boolean, default=False, nullable=False)
    created_at = Column(DateTime, default=datetime.utcnow, nullable=False)
    updated_at = Column(DateTime, default=datetime.utcnow, onupdate=datetime.utcnow, nullable=False)


class BlockException(Base):
    __tablename__ = "block_exceptions"
    __table_args__ = (UniqueConstraint("block_id", "package_name", name="uq_block_exception"),)
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    child_id = Column(Integer, ForeignKey("children.id", ondelete="CASCADE"), nullable=False, index=True)
    block_id = Column(Integer, ForeignKey("time_blocks.id", ondelete="CASCADE"), nullable=False, index=True)
    package_name = Column(String(200), nullable=False)
    created_at = Column(DateTime, default=datetime.utcnow, nullable=False)


class RemoteBlock(Base):
    __tablename__ = "remote_blocks"
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    child_id = Column(Integer, ForeignKey("children.id", ondelete="CASCADE"), nullable=False, index=True)
    package_name = Column(String(200), nullable=True)  # None = blocco generale del dispositivo
    action = Column(String(16), default="block", nullable=False)  # block|unblock
    device_token = Column(String(200), nullable=True)
    start = Column(DateTime, nullable=True)
    end = Column(DateTime, nullable=True)
    note = Column(String(300), default="", nullable=False)
    active = Column(Boolean, default=True, nullable=False)
    created_by = Column(Integer, ForeignKey("users.id", ondelete="SET NULL"), nullable=True)
    created_at = Column(DateTime, default=datetime.utcnow, nullable=False)


class DeviceBlock(Base):
    __tablename__ = "device_blocks"
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    child_id = Column(Integer, ForeignKey("children.id", ondelete="CASCADE"), nullable=False, index=True)
    start = Column(DateTime, nullable=True)
    end = Column(DateTime, nullable=True)
    note = Column(String(300), default="", nullable=False)
    active = Column(Boolean, default=True, nullable=False)
    created_at = Column(DateTime, default=datetime.utcnow, nullable=False)
    updated_at = Column(DateTime, default=datetime.utcnow, onupdate=datetime.utcnow, nullable=False)


class DeviceBlockException(Base):
    __tablename__ = "device_block_exceptions"
    __table_args__ = (UniqueConstraint("device_block_id", "package_name", name="uq_device_block_exception"),)
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    child_id = Column(Integer, ForeignKey("children.id", ondelete="CASCADE"), nullable=False, index=True)
    device_block_id = Column(Integer, ForeignKey("device_blocks.id", ondelete="CASCADE"), nullable=False, index=True)
    package_name = Column(String(200), nullable=False)
    kind = Column(String(16), default="essential", nullable=False)  # essential|emergency


class UsageBreach(Base):
    __tablename__ = "usage_breaches"
    __table_args__ = (
        UniqueConstraint("child_id", "day", "kind", "package_name", name="uq_usage_breach"),
    )
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    child_id = Column(Integer, ForeignKey("children.id", ondelete="CASCADE"), nullable=False, index=True)
    day = Column(String(10), nullable=False)
    kind = Column(String(16), nullable=False)  # total|app
    package_name = Column(String(200), nullable=True)
    minutes = Column(Integer, default=0, nullable=False)
    limit_minutes = Column(Integer, nullable=False)
    created_at = Column(DateTime, default=datetime.utcnow, nullable=False)


class UsageWarning(Base):
    __tablename__ = "usage_warnings"
    __table_args__ = (
        UniqueConstraint("child_id", "day", "scope", "package_name", name="uq_usage_warning"),
    )
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    child_id = Column(Integer, ForeignKey("children.id", ondelete="CASCADE"), nullable=False, index=True)
    day = Column(String(10), nullable=False)
    scope = Column(String(16), nullable=False)  # total|app
    package_name = Column(String(200), nullable=True)
    used = Column(Integer, nullable=False)
    limit = Column(Integer, nullable=False)
    created_at = Column(DateTime, default=datetime.utcnow, nullable=False)


class InstalledApp(Base):
    __tablename__ = "installed_apps"
    __table_args__ = (UniqueConstraint("family_id", "child_id", "package_name", name="uq_installed_app"),)
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    child_id = Column(Integer, ForeignKey("children.id", ondelete="CASCADE"), nullable=False, index=True)
    package_name = Column(String(200), nullable=False)
    created_at = Column(DateTime, default=datetime.utcnow, nullable=False)


# ───────────────────────── DTO ─────────────────────────

class AppUsageLimitIn(BaseModel):
    child_id: int
    package_name: str
    limit_minutes: int = 0
    start_minute: int | None = None
    end_minute: int | None = None


class TimeBlockIn(BaseModel):
    child_id: int
    start_minute: int
    end_minute: int
    mode: str = "free"
    label: str = ""
    active: bool = True


class BlockExceptionIn(BaseModel):
    child_id: int
    package_name: str


class RemoteBlockIn(BaseModel):
    child_id: int
    action: str = "block"
    package_name: str | None = None
    device_token: str | None = None
    start: str | None = None
    end: str | None = None
    note: str = ""


class DeviceBlockIn(BaseModel):
    child_id: int
    start: str | None = None
    end: str | None = None
    note: str = ""


class DeviceBlockExceptionIn(BaseModel):
    child_id: int
    package_name: str
    kind: str = "essential"


class InstalledIn(BaseModel):
    child_id: int
    packages: list[str] = []


WB_MODES = ("study", "night", "free")


# ───────────────────────── Helper ─────────────────────────

def _hhmm_to_minute(value):
    if not value:
        return None
    try:
        parts = str(value).split(":")
        if len(parts) != 2:
            return None
        h, m = int(parts[0]), int(parts[1])
        if not (0 <= h <= 23 and 0 <= m <= 59):
            return None
        return h * 60 + m
    except (ValueError, TypeError):
        return None


def _minute_to_hhmm(minute: int) -> str:
    return "%02d:%02d" % ((minute // 60) % 24, minute % 60)


def _parse_dt(value):
    if not value:
        return None
    try:
        v = str(value).strip()
        if v.endswith("Z"):
            v = v[:-1] + "+00:00"
        d = datetime.fromisoformat(v)
        if d.tzinfo is not None:
            d = d.astimezone(timezone.utc).replace(tzinfo=None)
        return d
    except Exception:
        return None


def _day_of(dt: datetime) -> str:
    return dt.strftime("%Y-%m-%d")


def _day_add(day_key: str, delta: int) -> str:
    d = datetime.strptime(day_key, "%Y-%m-%d") + timedelta(days=delta)
    return d.strftime("%Y-%m-%d")


def _day_start(day_key: str) -> datetime:
    return datetime.strptime(day_key, "%Y-%m-%d")


def _app_limit_window_covers(row, now: datetime) -> bool:
    """True se la finestra opzionale della limit per app copre il momento attuale."""
    if row is None:
        return True
    start = row.start_minute
    end = row.end_minute
    if start is None and end is None:
        return True
    minute = now.hour * 60 + now.minute
    sm = int(start) if start is not None else 0
    em = int(end) if end is not None else 1440
    return sm <= minute < em


def _usage_day_state(db: Session, child_id: int, day: str) -> dict:
    rows = db.execute(
        select(UsageStat).where(UsageStat.child_id == child_id, UsageStat.day == day)
    ).scalars().all()
    total = int(sum(int(r.minutes or 0) for r in rows))
    per: dict[str, int] = {}
    for r in rows:
        per[r.package_name] = per.get(r.package_name, 0) + int(r.minutes or 0)
    rule = db.execute(select(DeviceRule).where(DeviceRule.child_id == child_id)).scalar_one_or_none()
    total_limit = int((rule.daily_limit_minutes if rule else 0) or 0)
    limit_rows = {r.package_name: r for r in db.execute(
        select(AppUsageLimit).where(AppUsageLimit.child_id == child_id)).scalars().all()}
    limits: dict[str, int] = {}
    for r in limit_rows.values():
        limits[r.package_name] = int(r.limit_minutes or 0)
    now = datetime.utcnow()
    breaches: list[dict] = []
    blocked_apps: set[str] = set()
    warnings: list[dict] = []
    if total_limit > 0 and total > total_limit:
        breaches.append({"kind": "total", "package_name": None, "minutes": total, "limit_minutes": total_limit})
    if total_limit > 0:
        warn_total = (total_limit * 4 + 4) // 5
        if total < total_limit and total >= warn_total:
            warnings.append({"scope": "total", "used": total, "limit": total_limit, "remaining": total_limit - total})
    for pkg in sorted(per):
        m = int(per[pkg])
        lim = int(limits.get(pkg, 0) or 0)
        row = limit_rows.get(pkg)
        # Una finestra oraria opzionale: il limite entra in vigore solo
        # mentre il momento corrente è dentro [start_minute, end_minute).
        if row is not None and not _app_limit_window_covers(row, now):
            continue
        if lim > 0 and m > lim:
            breaches.append({"kind": "app", "package_name": pkg, "minutes": m, "limit_minutes": lim})
            blocked_apps.add(pkg)
        elif lim > 0 and m < lim and m >= (lim * 4 + 4) // 5:
            warnings.append({"scope": "app", "package_name": pkg, "used": m, "limit": lim, "remaining": lim - m})
    return {
        "day": day,
        "total_minutes": total,
        "apps": dict(sorted(per.items())),
        "total_limit_minutes": total_limit,
        "app_limits": limits,
        "breaches": breaches,
        "blocked_apps": sorted(blocked_apps),
        "warnings": warnings,
    }


def _notify_family(db: Session, family_id: int, title: str, body: str, kind: str, sender_id: int | None = None):
    users = db.execute(select(User).where(User.family_id == family_id)).scalars().all()
    for u in users:
        notify(db, u.id, title, body, family_id, kind=kind, sender_id=sender_id)


def _record_usage_breach(db: Session, auth: Auth | None, child: Child, day: str, b: dict) -> bool:
    existing = db.execute(
        select(UsageBreach).where(
            UsageBreach.child_id == child.id,
            UsageBreach.day == day,
            UsageBreach.kind == b["kind"],
            UsageBreach.package_name == b["package_name"],
        )
    ).scalar_one_or_none()
    if existing is not None:
        return False
    db.add(UsageBreach(
        family_id=child.family_id, child_id=child.id, day=day,
        kind=b["kind"], package_name=b["package_name"],
        minutes=int(b["minutes"]), limit_minutes=int(b["limit_minutes"]),
    ))
    if b["kind"] == "total":
        title = "Limite totale superato"
        body = f"Uso totale {b['minutes']} min nel giorno {day} (limite {b['limit_minutes']} min)"
    else:
        title = f"Limite superato: {b['package_name']}"
        body = f"{b['package_name']}: {b['minutes']} min (limite {b['limit_minutes']} min) nel giorno {day}"
    _notify_family(db, child.family_id, title, body, "usage_breach", auth.user_id if auth else None)
    return True


def _record_usage_warning(db: Session, auth: Auth | None, child: Child, day: str, w: dict) -> bool:
    key = (child.id, day, w["scope"], w.get("package_name"))
    existing = db.execute(
        select(UsageWarning).where(
            UsageWarning.child_id == child.id,
            UsageWarning.day == day,
            UsageWarning.scope == w["scope"],
            UsageWarning.package_name == w.get("package_name"),
        )
    ).scalar_one_or_none()
    if existing is not None:
        return False
    db.add(UsageWarning(
        family_id=child.family_id, child_id=child.id, day=day,
        scope=w["scope"], package_name=w.get("package_name"),
        used=int(w["used"]), limit=int(w["limit"]),
    ))
    if w["scope"] == "total":
        title = "Avviso limite vicino"
        body = f"Uso totale {w['used']} min (limite {w['limit']} min) nel giorno {day}"
    else:
        title = f"Avviso limite vicino: {w['package_name']}"
        body = f"{w['package_name']}: {w['used']} min (limite {w['limit']} min) nel giorno {day}"
    _notify_family(db, child.family_id, title, body, "usage_warning", auth.user_id if auth else None)
    return True


def _evaluate_child_day(db: Session, child_id: int, day: str) -> dict | None:
    child = db.get(Child, child_id)
    if child is None:
        return None
    state = _usage_day_state(db, child_id, day)
    for b in state["breaches"]:
        _record_usage_breach(db, None, child, day, b)
    for w in state["warnings"]:
        _record_usage_warning(db, None, child, day, w)
    _check_time_block_starts(db, child, datetime.utcnow())
    return state


def _check_time_block_starts(db: Session, child: Child, now: datetime):
    blocks = db.execute(
        select(TimeBlock).where(TimeBlock.child_id == child.id, TimeBlock.active == True)
    ).scalars().all()
    for tb in blocks:
        if tb.notified_start:
            continue
        start_dt = _day_start(_day_of(now)) + timedelta(minutes=int(tb.start_minute))
        end_dt = _day_start(_day_of(now)) + timedelta(minutes=int(tb.end_minute))
        if start_dt <= now < end_dt:
            tb.notified_start = True
            if child.user_id:
                notify(db, child.user_id,
                       f"Blocco attivo: {tb.mode}",
                       f"Programma '{tb.mode}' attivo (fino a {_minute_to_hhmm(int(tb.end_minute))})",
                       child.family_id, kind="wb_block")


def _covers(moment: datetime, start, end) -> bool:
    if start is not None and moment < start:
        return False
    if end is not None and moment > end:
        return False
    return True


def _blocked_packages_now(db: Session, child_id: int, now: datetime) -> list[str]:
    state = _usage_day_state(db, child_id, _day_of(now))
    blocked: set[str] = set(state["blocked_apps"])
    blanket = False
    allowed: set[str] = set()

    for rb in db.execute(select(RemoteBlock).where(RemoteBlock.child_id == child_id)).scalars().all():
        if not rb.active or rb.action != "block":
            continue
        if _covers(now, _parse_dt(rb.start), _parse_dt(rb.end)):
            if rb.package_name:
                blocked.add(rb.package_name)
            else:
                blanket = True

    for d in db.execute(select(DeviceBlock).where(DeviceBlock.child_id == child_id, DeviceBlock.active == True)).scalars().all():
        if _covers(now, _parse_dt(d.start), _parse_dt(d.end)):
            blanket = True
            for ex in db.execute(select(DeviceBlockException).where(DeviceBlockException.device_block_id == d.id)).scalars().all():
                allowed.add(ex.package_name)

    for tb in db.execute(select(TimeBlock).where(TimeBlock.child_id == child_id, TimeBlock.active == True)).scalars().all():
        start_dt = _day_start(_day_of(now)) + timedelta(minutes=int(tb.start_minute))
        end_dt = _day_start(_day_of(now)) + timedelta(minutes=int(tb.end_minute))
        if start_dt <= now < end_dt:
            blanket = True
            for ex in db.execute(select(BlockException).where(BlockException.block_id == tb.id)).scalars().all():
                allowed.add(ex.package_name)

    if blanket:
        installed = {r.package_name for r in db.execute(
            select(InstalledApp).where(InstalledApp.child_id == child_id)).scalars().all()}
        installed.update(state["apps"].keys())
        blocked = {p for p in (blocked | installed) if p not in allowed}
    return sorted(blocked)


def _app_days_used(db: Session, child_id: int, package_name: str) -> int:
    rows = db.execute(
        select(UsageStat.day).where(UsageStat.child_id == child_id, UsageStat.package_name == package_name)
    ).scalars().all()
    return len(set(rows))


def _child_of(db: Session, auth: Auth, child_id: int, admin: bool) -> Child:
    if admin:
        return child_in_family(db, auth.family_id, child_id)
    return require_own_child(db, auth, child_id)


# ───────────────────────── Serializzatori ─────────────────────────

def _wb_time_block_dict(db: Session, tb: TimeBlock) -> dict:
    ex = [r.package_name for r in db.execute(
        select(BlockException).where(BlockException.block_id == tb.id)).scalars().all()]
    return {
        "id": tb.id, "child_id": tb.child_id, "mode": tb.mode,
        "label": tb.label, "start": _minute_to_hhmm(int(tb.start_minute)),
        "end": _minute_to_hhmm(int(tb.end_minute)), "active": tb.active,
        "exceptions": ex,
    }


def _wb_remote_block_dict(rb: RemoteBlock) -> dict:
    return {
        "id": rb.id, "child_id": rb.child_id, "package_name": rb.package_name,
        "action": rb.action, "device_token": rb.device_token,
        "start": rb.start.isoformat() + "Z" if rb.start else None,
        "end": rb.end.isoformat() + "Z" if rb.end else None,
        "note": rb.note, "active": rb.active,
    }


def _wb_device_block_dict(db: Session, d: DeviceBlock) -> dict:
    ex = [r.package_name for r in db.execute(
        select(DeviceBlockException).where(DeviceBlockException.device_block_id == d.id)).scalars().all()]
    return {
        "id": d.id, "child_id": d.child_id,
        "start": d.start.isoformat() + "Z" if d.start else None,
        "end": d.end.isoformat() + "Z" if d.end else None,
        "note": d.note, "active": d.active, "exceptions": ex,
    }


def _wb_app_limit_dict(r: AppUsageLimit) -> dict:
    return {"id": r.id, "child_id": r.child_id, "package_name": r.package_name,
            "limit_minutes": int(r.limit_minutes or 0),
            "start_minute": int(r.start_minute) if r.start_minute is not None else None,
            "end_minute": int(r.end_minute) if r.end_minute is not None else None}


AFFILIATION_BONUS_REASONS = (AFFILIATION_BONUS_PERSONA, AFFILIATION_BONUS_UTENTE)


def _user_child_id(db: Session, user) -> int | None:
    if user is None or user.role != "child":
        return None
    row = db.execute(select(Child.id).where(Child.user_id == user.id)).scalar_one_or_none()
    return row if row is not None else None


def _affiliation_wallet_id(db: Session, user) -> int | None:
    cid = _user_child_id(db, user)
    if cid is None:
        return None
    row = db.execute(select(Wallet.id).where(Wallet.child_id == cid)).scalar_one_or_none()
    return row if row is not None else None


def _affiliation_ledger_rows(db: Session, wallet_id: int) -> list[LedgerEntry]:
    return db.execute(
        select(LedgerEntry).where(
            LedgerEntry.wallet_id == wallet_id,
            LedgerEntry.reason.in_(AFFILIATION_BONUS_REASONS),
        ).order_by(LedgerEntry.id.asc())
    ).scalars().all()


@app.get("/affiliation")
def get_affiliation(db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    """Dati dell'area affiliazione per l'utente corrente."""
    user = db.get(User, auth.user_id)
    if user is None:
        raise HTTPException(404, "Utente non trovato")
    invited = db.execute(
        select(User).where(User.referrer_id == user.id)).scalars().all()
    total = 0
    history = []
    w_id = _affiliation_wallet_id(db, user)
    if w_id is not None:
        for e in _affiliation_ledger_rows(db, w_id):
            total += int(e.amount_cents)
            history.append({
                "id": e.id, "amount_cents": int(e.amount_cents),
                "reason": e.reason, "date": e.created_at.strftime("%d/%m/%Y %H:%M") if e.created_at else None,
            })
    return {
        "code": user.affiliate_code,
        "invite_link": f"https://myfamilybank.app/invite?code={user.affiliate_code}" if user.affiliate_code else None,
        "total_invited": len(invited),
        "total_completed": len(invited),
        "total_mvc_earned": total,
        "history": history,
    }


@app.get("/affiliation/admin")
def get_affiliation_admin(db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    """Vista admin: utenti invitati, relazione referente/invitato e dettaglio operazioni."""
    fam_users = db.execute(
        select(User).where(User.family_id == auth.family_id)).scalars().all()
    by_id = {u.id: u for u in fam_users}
    all_invited = db.execute(
        select(User).where(User.referrer_id.isnot(None))).scalars().all()
    invited_users = list(all_invited)
    total = 0
    operations = []
    all_child_users = db.execute(
        select(User).where(User.role == "child")).scalars().all()
    for u in all_child_users:
        w_id = _affiliation_wallet_id(db, u)
        if w_id is not None:
            for e in _affiliation_ledger_rows(db, w_id):
                total += int(e.amount_cents)
                operations.append({
                    "id": e.id, "child_id": e.child_id, "amount_cents": int(e.amount_cents),
                    "reason": e.reason, "date": e.created_at.strftime("%d/%m/%Y %H:%M") if e.created_at else None,
                })
    return {
        "total_distributed_mvc": total,
        "people": [{
            "user_id": u.id, "name": u.name, "role": u.role,
            "referrer_id": u.referrer_id,
            "referrer_name": by_id[u.referrer_id].name if u.referrer_id in by_id else None,
        } for u in invited_users],
        "operations": operations,
    }


# ───────────────────────── Stato figlio (uso, blocchi, programmi) ─────────────────────────

@app.get("/wb/state")
def wb_state(child_id: int | None = None, db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    ids = visible_child_ids(db, auth)
    if not ids:
        raise HTTPException(403, "Nessun figlio disponibile")
    if child_id is None:
        child_id = ids[0]
    child = _child_of(db, auth, child_id, admin=auth.is_admin)
    now = datetime.utcnow()
    day = _day_of(now)
    state = _usage_day_state(db, child.id, day)
    rule = db.execute(select(DeviceRule).where(DeviceRule.child_id == child.id)).scalar_one_or_none()
    apps = []
    installed = [r for r in db.execute(
        select(InstalledApp.package_name).where(InstalledApp.child_id == child.id)
        .order_by(InstalledApp.package_name.asc())).scalars()]
    for pkg in sorted(set(installed) | set(state["apps"])):
        m = int(state["apps"].get(pkg, 0))
        lim = int(state["app_limits"].get(pkg, 0) or 0)
        apps.append({"package_name": pkg, "minutes": m, "limit_minutes": lim,
                      "blocked": pkg in state["blocked_apps"],
                      "days": _app_days_used(db, child.id, pkg)})
    top_apps = list(apps[:5])
    scheduled = []
    for tb in db.execute(select(TimeBlock).where(TimeBlock.child_id == child.id, TimeBlock.active == True)).scalars().all():
        start_dt = _day_start(_day_of(now)) + timedelta(minutes=int(tb.start_minute))
        end_dt = _day_start(_day_of(now)) + timedelta(minutes=int(tb.end_minute))
        if end_dt > now:
            scheduled.append(_wb_time_block_dict(db, tb))
    remote_blocks = [r for r in db.execute(
        select(RemoteBlock).where(RemoteBlock.child_id == child.id)).scalars().all()]
    device_blocks = [r for r in db.execute(
        select(DeviceBlock).where(DeviceBlock.child_id == child.id, DeviceBlock.active == True)).scalars().all()]
    return {
        "child_id": child.id,
        "day": day,
        "total_minutes": state["total_minutes"],
        "total_limit_minutes": state["total_limit_minutes"],
        "total_limit_set": state["total_limit_minutes"] > 0,
        "apps": apps,
        "top_apps": top_apps,
        "blocked_now": _blocked_packages_now(db, child.id, now),
        "scheduled_blocks": scheduled,
        "time_blocks": [_wb_time_block_dict(db, tb) for tb in db.execute(
            select(TimeBlock).where(TimeBlock.child_id == child.id)).scalars().all()],
        "remote_blocks": [_wb_remote_block_dict(rb) for rb in remote_blocks],
        "device_blocks": [_wb_device_block_dict(db, d) for d in device_blocks],
        "breaches": list(state["breaches"]),
        "warnings": list(state["warnings"]),
        "rules": {
            "daily_limit_minutes": int((rule.daily_limit_minutes if rule else 0) or 0),
            "bedtime_start": rule.bedtime_start if rule else None,
            "bedtime_end": rule.bedtime_end if rule else None,
            "notes": rule.notes if rule else "",
        },
    }


@app.post("/wb/installed")
def wb_installed(payload: InstalledIn, db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    child = require_own_child(db, auth, payload.child_id)
    added = 0
    for p in payload.packages:
        p = (p or "").strip()
        if not p:
            continue
        db.flush()
        exists = db.execute(select(InstalledApp).where(
            InstalledApp.family_id == auth.family_id,
            InstalledApp.child_id == child.id,
            InstalledApp.package_name == p[:200]),
        ).scalar_one_or_none()
        if exists is None:
            db.add(InstalledApp(family_id=auth.family_id, child_id=child.id, package_name=p[:200]))
            added += 1
    db.commit()
    return {"ok": True, "added": added}


@app.post("/wb/installed/sync")
def sync_installed(payload: InstalledIn, db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    # Merge: aggiunge le app non ancora presenti senza togliere quelle già
    # inviate dal dispositivo del figlio (o da un'altra sincronizzazione).
    child = require_own_child(db, auth, payload.child_id)
    known = {r for r in db.execute(
        select(InstalledApp.package_name).where(InstalledApp.child_id == child.id)).scalars()}
    added = 0
    for p in payload.packages:
        p = (p or "").strip()
        if p and p[:200] not in known:
            db.add(InstalledApp(family_id=auth.family_id, child_id=child.id, package_name=p[:200]))
            known.add(p[:200])
            added += 1
    db.commit()
    return {"ok": True, "added": added}


@app.get("/admin/wb/installed")
def list_installed(child_id: int | None = None, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    ids = visible_child_ids(db, auth)
    if not ids:
        raise HTTPException(403, "Nessun figlio disponibile")
    if child_id is None:
        child_id = ids[0]
    child = _child_of(db, auth, child_id, admin=auth.is_admin)
    rows = db.execute(
        select(InstalledApp).where(InstalledApp.child_id == child.id)
        .order_by(InstalledApp.package_name.asc())).scalars().all()
    return [{"package_name": r.package_name, "child_id": r.child_id} for r in rows]


@app.delete("/admin/wb/installed/{package_name}")
def delete_installed(package_name: str, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    pkg = (package_name or "").strip()[:200]
    if not pkg:
        raise HTTPException(400, "package_name obbligatorio")
    rows = db.execute(
        select(InstalledApp).where(InstalledApp.family_id == auth.family_id,
                                   InstalledApp.package_name == pkg)).scalars().all()
    db.execute(delete(InstalledApp).where(InstalledApp.family_id == auth.family_id,
                                           InstalledApp.package_name == pkg))
    db.commit()
    return {"ok": True, "removed": len(rows)}


# ───────────────────────── Endpoint: limiti per app ─────────────────────────

@app.get("/admin/wb/app-limits")
def list_app_limits(child_id: int | None = None, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    stmt = select(AppUsageLimit).where(AppUsageLimit.family_id == auth.family_id)
    if child_id is not None:
        child_in_family(db, auth.family_id, child_id)
        stmt = stmt.where(AppUsageLimit.child_id == child_id)
    rows = db.execute(stmt).scalars().all()
    return [_wb_app_limit_dict(r) for r in rows]


@app.post("/admin/wb/app-limits")
def create_app_limit(payload: AppUsageLimitIn, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    child = child_in_family(db, auth.family_id, payload.child_id)
    pkg = (payload.package_name or "").strip()
    if not pkg:
        raise HTTPException(400, "package_name obbligatorio")
    lim = max(0, int(payload.limit_minutes))
    _validate_app_limit_window(payload.start_minute, payload.end_minute)
    existing = db.execute(select(AppUsageLimit).where(
        AppUsageLimit.family_id == auth.family_id,
        AppUsageLimit.child_id == child.id,
        AppUsageLimit.package_name == pkg)).scalar_one_or_none()
    if existing is None:
        db.add(AppUsageLimit(family_id=child.family_id, child_id=child.id,
                              package_name=pkg, limit_minutes=lim,
                              start_minute=payload.start_minute, end_minute=payload.end_minute))
    else:
        existing.limit_minutes = lim
        if payload.start_minute is not None:
            existing.start_minute = payload.start_minute
        if payload.end_minute is not None:
            existing.end_minute = payload.end_minute
        existing.updated_at = datetime.utcnow()
    audit(db, auth, "wb.app_limit", f"{child.name}:{pkg}", {"limit_minutes": lim})
    db.commit()
    return {"ok": True}


@app.patch("/admin/wb/app-limits/{limit_id}")
def update_app_limit(limit_id: int, payload: AppUsageLimitIn, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    r = db.execute(select(AppUsageLimit).where(AppUsageLimit.id == limit_id)).scalar_one_or_none()
    if r is None:
        raise HTTPException(404, "Limite non trovato")
    child = child_in_family(db, auth.family_id, r.child_id)
    if payload.child_id is not None and payload.child_id != r.child_id:
        raise HTTPException(400, "child_id non valido")
    pkg = (payload.package_name or "").strip()
    if not pkg:
        raise HTTPException(400, "package_name obbligatorio")
    r.package_name = pkg
    r.limit_minutes = max(0, int(payload.limit_minutes))
    if payload.start_minute is not None:
        r.start_minute = payload.start_minute
    if payload.end_minute is not None:
        r.end_minute = payload.end_minute
    _validate_app_limit_window(r.start_minute, r.end_minute)
    r.updated_at = datetime.utcnow()
    audit(db, auth, "wb.app_limit.update", f"{child.name}:{pkg}", {"limit_minutes": r.limit_minutes})
    db.commit()
    return {"ok": True}


@app.delete("/admin/wb/app-limits/{limit_id}")
def delete_app_limit(limit_id: int, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    r = db.execute(select(AppUsageLimit).where(AppUsageLimit.id == limit_id, AppUsageLimit.family_id == auth.family_id)).scalar_one_or_none()
    if r is None:
        raise HTTPException(404, "Limite non trovato")
    child_in_family(db, auth.family_id, r.child_id)
    db.delete(r)
    audit(db, auth, "wb.app_limit.delete", r.package_name)
    db.commit()
    return {"ok": True}


# ───────────────────────── Endpoint: fasce orarie (programmi) ─────────────────────────

def _validate_app_limit_window(start_minute, end_minute) -> None:
    if start_minute is None and end_minute is None:
        return
    if start_minute is None or end_minute is None:
        raise HTTPException(400, "Finestra oraria completa: start_minute e end_minute insieme")
    if not (0 <= int(start_minute) < int(end_minute) <= 1440):
        raise HTTPException(400, "Intervallo non valido (0 <= start < end <= 1440)")


def _validate_time_block_payload(payload: TimeBlockIn) -> None:
    if payload.mode not in WB_MODES:
        raise HTTPException(400, "mode deve essere study, night o free")
    if not (0 <= int(payload.start_minute) < int(payload.end_minute) <= 1440):
        raise HTTPException(400, "Intervallo non valido (start < end, end <= 24:00)")


@app.post("/admin/wb/time-blocks")
def create_time_block(payload: TimeBlockIn, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    child = child_in_family(db, auth.family_id, payload.child_id)
    _validate_time_block_payload(payload)
    db.add(TimeBlock(family_id=child.family_id, child_id=child.id,
                     start_minute=int(payload.start_minute), end_minute=int(payload.end_minute),
                     mode=payload.mode, label=(payload.label or "")[:120], active=bool(payload.active)))
    audit(db, auth, "wb.time_block.create", f"{child.name}", {"mode": payload.mode,
                  "start": _minute_to_hhmm(int(payload.start_minute)), "end": _minute_to_hhmm(int(payload.end_minute))})
    db.commit()
    return {"ok": True}


@app.get("/admin/wb/time-blocks")
def list_time_blocks(child_id: int | None = None, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    stmt = select(TimeBlock).where(TimeBlock.family_id == auth.family_id)
    if child_id is not None:
        child_in_family(db, auth.family_id, child_id)
        stmt = stmt.where(TimeBlock.child_id == child_id)
    rows = db.execute(stmt).scalars().all()
    return [_wb_time_block_dict(db, tb) for tb in rows]


@app.patch("/admin/wb/time-blocks/{block_id}")
def update_time_block(block_id: int, payload: TimeBlockIn, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    tb = db.execute(select(TimeBlock).where(TimeBlock.id == block_id, TimeBlock.family_id == auth.family_id)).scalar_one_or_none()
    if tb is None:
        raise HTTPException(404, "Fascia non trovata")
    child_in_family(db, auth.family_id, tb.child_id)
    _validate_time_block_payload(payload)
    tb.start_minute = int(payload.start_minute)
    tb.end_minute = int(payload.end_minute)
    tb.mode = payload.mode
    tb.label = (payload.label or "")[:120]
    tb.active = bool(payload.active)
    tb.updated_at = datetime.utcnow()
    audit(db, auth, "wb.time_block.update", str(tb.id), {"mode": tb.mode})
    db.commit()
    return {"ok": True}


@app.delete("/admin/wb/time-blocks/{block_id}")
def delete_time_block(block_id: int, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    tb = db.execute(select(TimeBlock).where(TimeBlock.id == block_id, TimeBlock.family_id == auth.family_id)).scalar_one_or_none()
    if tb is None:
        raise HTTPException(404, "Fascia non trovata")
    child_in_family(db, auth.family_id, tb.child_id)
    db.delete(tb)
    audit(db, auth, "wb.time_block.delete", str(block_id))
    db.commit()
    return {"ok": True}


@app.post("/admin/wb/time-blocks/{block_id}/exceptions")
def add_time_block_exception(block_id: int, payload: BlockExceptionIn, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    tb = db.execute(select(TimeBlock).where(TimeBlock.id == block_id)).scalar_one_or_none()
    if tb is None:
        raise HTTPException(404, "Fascia non trovata")
    child_in_family(db, auth.family_id, tb.child_id)
    if payload.child_id is not None and payload.child_id != tb.child_id:
        raise HTTPException(400, "child_id non valido")
    pkg = (payload.package_name or "").strip()
    if not pkg:
        raise HTTPException(400, "package_name obbligatorio")
    exists = db.execute(select(BlockException).where(
        BlockException.block_id == block_id, BlockException.package_name == pkg)).scalar_one_or_none()
    if exists is None:
        db.add(BlockException(family_id=tb.family_id, child_id=tb.child_id,
                               block_id=block_id, package_name=pkg))
    db.commit()
    return {"ok": True}


@app.delete("/admin/wb/time-blocks/{block_id}/exceptions/{exception_id}")
def delete_time_block_exception(block_id: int, exception_id: int, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    ex = db.execute(select(BlockException).where(BlockException.id == exception_id, BlockException.family_id == auth.family_id)).scalar_one_or_none()
    if ex is None:
        raise HTTPException(404, "Eccezione non trovata")
    tb = db.execute(select(TimeBlock).where(TimeBlock.id == block_id, TimeBlock.family_id == auth.family_id)).scalar_one_or_none()
    if tb is None or ex.block_id != block_id:
        raise HTTPException(404, "Eccezione non trovata")
    child_in_family(db, auth.family_id, tb.child_id)
    db.delete(ex)
    db.commit()
    return {"ok": True}


# ───────────────────────── Endpoint: blocchi temporanei dispositivo ─────────────────────────

@app.post("/admin/wb/device-blocks")
def create_device_block(payload: DeviceBlockIn, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    child = child_in_family(db, auth.family_id, payload.child_id)
    start = _parse_dt(payload.start)
    end = _parse_dt(payload.end)
    if start and end and start > end:
        raise HTTPException(400, "start deve essere precedente a end")
    db.add(DeviceBlock(family_id=child.family_id, child_id=child.id,
                       start=start, end=end, note=(payload.note or "")[:300]))
    audit(db, auth, "wb.device_block.create", child.name, {"start": payload.start, "end": payload.end})
    db.commit()
    return {"ok": True}


@app.get("/admin/wb/device-blocks")
def list_device_blocks(child_id: int | None = None, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    stmt = select(DeviceBlock).where(DeviceBlock.family_id == auth.family_id)
    if child_id is not None:
        child_in_family(db, auth.family_id, child_id)
        stmt = stmt.where(DeviceBlock.child_id == child_id)
    rows = db.execute(stmt).scalars().all()
    return [_wb_device_block_dict(db, d) for d in rows]


@app.patch("/admin/wb/device-blocks/{block_id}")
def update_device_block(block_id: int, payload: DeviceBlockIn, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    d = db.execute(select(DeviceBlock).where(DeviceBlock.id == block_id)).scalar_one_or_none()
    if d is None:
        raise HTTPException(404, "Blocco dispositivo non trovato")
    child_in_family(db, auth.family_id, d.child_id)
    if payload.child_id is not None and payload.child_id != d.child_id:
        raise HTTPException(400, "child_id non valido")
    start = _parse_dt(payload.start) if payload.start is not None else None
    end = _parse_dt(payload.end) if payload.end is not None else None
    if start is None and end is None:
        raise HTTPException(400, "Specificare almeno start o end")
    if start and end and start > end:
        raise HTTPException(400, "start deve essere precedente a end")
    d.start = start
    d.end = end
    d.note = (payload.note or "")[:300]
    d.updated_at = datetime.utcnow()
    audit(db, auth, "wb.device_block.update", str(block_id))
    db.commit()
    return {"ok": True}


@app.delete("/admin/wb/device-blocks/{block_id}")
def delete_device_block(block_id: int, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    d = db.execute(select(DeviceBlock).where(DeviceBlock.id == block_id, DeviceBlock.family_id == auth.family_id)).scalar_one_or_none()
    if d is None:
        raise HTTPException(404, "Blocco dispositivo non trovato")
    child_in_family(db, auth.family_id, d.child_id)
    db.delete(d)
    audit(db, auth, "wb.device_block.delete", str(block_id))
    db.commit()
    return {"ok": True}


@app.post("/admin/wb/device-blocks/{block_id}/exceptions")
def add_device_block_exception(block_id: int, payload: DeviceBlockExceptionIn, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    d = db.execute(select(DeviceBlock).where(DeviceBlock.id == block_id)).scalar_one_or_none()
    if d is None:
        raise HTTPException(404, "Blocco dispositivo non trovato")
    child_in_family(db, auth.family_id, d.child_id)
    if payload.child_id is not None and payload.child_id != d.child_id:
        raise HTTPException(400, "child_id non valido")
    pkg = (payload.package_name or "").strip()
    kind = payload.kind if payload.kind in ("essential", "emergency") else "essential"
    exists = db.execute(select(DeviceBlockException).where(
        DeviceBlockException.device_block_id == block_id, DeviceBlockException.package_name == pkg)).scalar_one_or_none()
    if exists is None:
        db.add(DeviceBlockException(family_id=d.family_id, child_id=d.child_id,
                                    device_block_id=block_id, package_name=pkg, kind=kind))
    db.commit()
    return {"ok": True}


@app.delete("/admin/wb/device-blocks/{block_id}/exceptions/{exception_id}")
def delete_device_block_exception(block_id: int, exception_id: int, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    ex = db.execute(select(DeviceBlockException).where(DeviceBlockException.id == exception_id, DeviceBlockException.family_id == auth.family_id)).scalar_one_or_none()
    if ex is None:
        raise HTTPException(404, "Eccezione non trovata")
    dbm = db.execute(select(DeviceBlock).where(DeviceBlock.id == block_id, DeviceBlock.family_id == auth.family_id)).scalar_one_or_none()
    if dbm is None or ex.device_block_id != block_id:
        raise HTTPException(404, "Eccezione non trovata")
    child_in_family(db, auth.family_id, dbm.child_id)
    db.delete(ex)
    db.commit()
    return {"ok": True}


# ───────────────────────── Endpoint: blocchi remoti per app ─────────────────────────

@app.get("/admin/wb/remote-blocks")
def list_remote_blocks(child_id: int | None = None, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    stmt = select(RemoteBlock).where(RemoteBlock.family_id == auth.family_id)
    if child_id is not None:
        child_in_family(db, auth.family_id, child_id)
        stmt = stmt.where(RemoteBlock.child_id == child_id)
    rows = db.execute(stmt).scalars().all()
    return [_wb_remote_block_dict(rb) for rb in rows]


@app.post("/admin/wb/remote-blocks")
def create_remote_block(payload: RemoteBlockIn, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    child = child_in_family(db, auth.family_id, payload.child_id)
    if payload.action not in ("block", "unblock"):
        raise HTTPException(400, "action deve essere block o unblock")
    pkg = (payload.package_name or "").strip()
    if payload.action == "block" and not pkg:
        raise HTTPException(400, "package_name obbligatorio per il blocco dell'app")
    start = _parse_dt(payload.start)
    end = _parse_dt(payload.end)
    if start and end and start > end:
        raise HTTPException(400, "start deve essere precedente a end")
    rb = RemoteBlock(
        family_id=child.family_id, child_id=child.id,
        package_name=pkg or None, action=payload.action,
        device_token=(payload.device_token or "").strip()[:200] or None,
        start=start, end=end, note=(payload.note or "")[:300],
        created_by=auth.user_id)
    db.add(rb)
    audit(db, auth, "wb.remote_block.create", child.name,
          {"package_name": pkg or "tutto", "action": payload.action})
    db.commit()
    if rb.action == "block" and _covers(datetime.utcnow(), rb.start, rb.end):
        _notify_remote_block(db, rb)
    return {"ok": True}


@app.patch("/admin/wb/remote-blocks/{block_id}")
def update_remote_block(block_id: int, payload: RemoteBlockIn, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    rb = db.execute(select(RemoteBlock).where(RemoteBlock.id == block_id, RemoteBlock.family_id == auth.family_id)).scalar_one_or_none()
    if rb is None:
        raise HTTPException(404, "Blocco remoto non trovato")
    child_in_family(db, auth.family_id, rb.child_id)
    if payload.child_id is not None and payload.child_id != rb.child_id:
        raise HTTPException(400, "child_id non valido")
    if payload.action not in ("block", "unblock"):
        raise HTTPException(400, "action deve essere block o unblock")
    if payload.action == "block" and not (payload.package_name or "").strip():
        raise HTTPException(400, "package_name obbligatorio per il blocco dell'app")
    was_blocking = rb.active and _covers(datetime.utcnow(), rb.start, rb.end)
    rb.action = payload.action
    rb.package_name = (payload.package_name or "").strip()[:200] or None
    rb.device_token = (payload.device_token or "").strip()[:200] or None
    rb.start = _parse_dt(payload.start) if payload.start is not None else rb.start
    rb.end = _parse_dt(payload.end) if payload.end is not None else rb.end
    rb.note = (payload.note or "")[:300]
    rb.active = payload.action == "block"
    rb.updated_at = datetime.utcnow()
    audit(db, auth, "wb.remote_block.update", str(block_id))
    db.commit()
    is_blocking_now = rb.active and _covers(datetime.utcnow(), rb.start, rb.end)
    if was_blocking != is_blocking_now:
        _notify_remote_block(db, rb)
    return {"ok": True}


@app.delete("/admin/wb/remote-blocks/{block_id}")
def delete_remote_block(block_id: int, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    rb = db.execute(select(RemoteBlock).where(RemoteBlock.id == block_id, RemoteBlock.family_id == auth.family_id)).scalar_one_or_none()
    if rb is None:
        raise HTTPException(404, "Blocco remoto non trovato")
    child = child_in_family(db, auth.family_id, rb.child_id)
    was_blocking = rb.active and _covers(datetime.utcnow(), rb.start, rb.end)
    pkg_label = rb.package_name or "tutte"
    db.delete(rb)
    audit(db, auth, "wb.remote_block.delete", str(block_id))
    db.commit()
    if was_blocking and child.user_id:
        notify(db, child.user_id,
               f"Blocco rimosso: {child.name}",
               f"'{pkg_label}' non è più bloccato.",
               auth.family_id, kind="wb_block",
               data_extra={"child_id": str(rb.child_id), "call_type": "remote_block",
                           "call_status": "unblock", "call_id": "0"})
    return {"ok": True}


def _notify_remote_block(db: Session, rb: RemoteBlock):
    """Notifica il figlio quando un blocco remoto entra o esce in vigore."""
    child = db.get(Child, rb.child_id)
    target_id = child.user_id if child is not None and child.user_id else None
    if target_id is None:
        return
    now = datetime.utcnow()
    active = rb.active and _covers(now, rb.start, rb.end)
    if active:
        notify(db, target_id,
               f"Blocco app attivo: {rb.package_name or 'tutte'}",
               f"L'app '{rb.package_name or 'tutte'}' è ora bloccato per questo figlio.",
               rb.family_id, kind="wb_block",
               data_extra={"child_id": str(rb.child_id), "call_type": "remote_block",
                           "call_status": "block", "call_id": "0"})
    else:
        notify(db, target_id,
               f"Blocco app rimosso: {rb.package_name or 'tutte'}",
               f"L'app '{rb.package_name or 'tutte'}' non è più bloccata.",
               rb.family_id, kind="wb_block",
               data_extra={"child_id": str(rb.child_id), "call_type": "remote_block",
                           "call_status": "unblock", "call_id": "0"})


# ───────────────────────── Dashboard genitore ─────────────────────────

@app.get("/admin/wb/dashboard/{child_id}")
def wb_dashboard(child_id: int, days: int = 7,
                 db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    child = child_in_family(db, auth.family_id, child_id)
    try:
        days = max(1, min(int(days), 31))
    except (TypeError, ValueError):
        days = 7
    today = _day_of(datetime.utcnow())
    states = []
    for i in range(days - 1, -1, -1):
        day = _day_add(today, -i)
        states.append(_usage_day_state(db, child.id, day))
    daily = [{"day": s["day"], "total_minutes": s["total_minutes"],
              "apps_count": len(s["apps"]), "breaches": len(s["breaches"])} for s in states]
    agg: dict[str, int] = {}
    for s in states:
        for pkg, m in s["apps"].items():
            agg[pkg] = agg.get(pkg, 0) + int(m)
    limits_all: dict[str, int] = {}
    for r in db.execute(select(AppUsageLimit).where(AppUsageLimit.child_id == child.id)).scalars().all():
        limits_all[r.package_name] = int(r.limit_minutes or 0)
    top_apps = []
    for pkg in sorted(agg, key=lambda p: (-agg[p], p))[:5]:
        top_apps.append({"package_name": pkg, "minutes": agg[pkg], "limit_minutes": limits_all.get(pkg, 0),
                         "days": _app_days_used(db, child.id, pkg)})
    breach_rows = db.execute(
        select(UsageBreach).where(UsageBreach.child_id == child.id)
    ).scalars().all()
    breaches = [{"day": r.day, "kind": r.kind, "package_name": r.package_name,
                  "minutes": int(r.minutes), "limit_minutes": int(r.limit_minutes)}
                 for r in sorted(breach_rows, key=lambda r: (r.day, r.id))]
    now = datetime.utcnow()
    return {
        "child_id": child.id,
        "days": days,
        "today_total_minutes": states[-1]["total_minutes"],
        "today_limit_minutes": states[-1]["total_limit_minutes"],
        "daily": daily,
        "top_apps": top_apps,
        "breaches": breaches,
        "blocked_now": _blocked_packages_now(db, child.id, now),
        "warnings": list(states[-1]["warnings"]),
    }

Base.metadata.create_all(engine)
# ═════════════════════════════════ Hub Commerciale / Monetizzazione ═════════════════════════════════

class AdCampaign(Base):
    __tablename__ = "ad_campaigns"
    __table_args__ = (UniqueConstraint("family_id", "name", name="uq_ad_campaign"),)
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    name = Column(String(160), nullable=False)
    description = Column(Text, default="", nullable=False)
    status = Column(String(16), default="active", nullable=False)  # active|paused
    start_date = Column(String(10), nullable=True)
    end_date = Column(String(10), nullable=True)
    image_url = Column(String(300), nullable=True)
    link = Column(String(300), nullable=True)
    commission_percent = Column(Integer, default=0, nullable=False)
    created_at = Column(DateTime, default=datetime.utcnow, nullable=False)


class Sponsor(Base):
    __tablename__ = "sponsors"
    __table_args__ = (UniqueConstraint("family_id", "name", name="uq_sponsor"),)
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    name = Column(String(160), nullable=False)
    contact = Column(String(200), nullable=True)
    website = Column(String(300), nullable=True)
    active = Column(Boolean, default=True, nullable=False)
    created_at = Column(DateTime, default=datetime.utcnow, nullable=False)


class CampaignSponsor(Base):
    __tablename__ = "campaign_sponsors"
    __table_args__ = (UniqueConstraint("campaign_id", "sponsor_id", name="uq_campaign_sponsor"),)
    id = Column(Integer, primary_key=True)
    campaign_id = Column(Integer, ForeignKey("ad_campaigns.id", ondelete="CASCADE"), nullable=False, index=True)
    sponsor_id = Column(Integer, ForeignKey("sponsors.id", ondelete="CASCADE"), nullable=False, index=True)


class ShopProduct(Base):
    __tablename__ = "shop_products"
    __table_args__ = (UniqueConstraint("family_id", "name", name="uq_shop_product"),)
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    name = Column(String(160), nullable=False)
    description = Column(Text, default="", nullable=False)
    image_url = Column(String(300), nullable=True)
    category = Column(String(80), default="", nullable=False)
    price_cents = Column(Integer, default=0, nullable=False)
    affiliate_link = Column(String(300), nullable=True)
    active = Column(Boolean, default=True, nullable=False)
    created_at = Column(DateTime, default=datetime.utcnow, nullable=False)


class Coupon(Base):
    __tablename__ = "coupons"
    __table_args__ = (UniqueConstraint("family_id", "code", name="uq_coupon"),)
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    code = Column(String(80), nullable=False)
    description = Column(String(300), default="", nullable=False)
    discount_percent = Column(Integer, default=0, nullable=False)
    valid_from = Column(String(10), nullable=True)
    valid_to = Column(String(10), nullable=True)
    active = Column(Boolean, default=True, nullable=False)
    created_at = Column(DateTime, default=datetime.utcnow, nullable=False)


class PartnerBusiness(Base):
    __tablename__ = "partner_businesses"
    __table_args__ = (UniqueConstraint("family_id", "name", name="uq_partner_business"),)
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    name = Column(String(160), nullable=False)
    category = Column(String(80), default="", nullable=False)
    link = Column(String(300), nullable=True)
    active = Column(Boolean, default=True, nullable=False)
    created_at = Column(DateTime, default=datetime.utcnow, nullable=False)


class PremiumPlan(Base):
    __tablename__ = "premium_plans"
    __table_args__ = (UniqueConstraint("family_id", "name", name="uq_premium_plan"),)
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    name = Column(String(120), nullable=False)
    price_cents = Column(Integer, nullable=False)
    interval = Column(String(16), default="monthly", nullable=False)  # monthly|annual
    features = Column(Text, default="[]", nullable=False)
    active = Column(Boolean, default=True, nullable=False)
    created_at = Column(DateTime, default=datetime.utcnow, nullable=False)


class PremiumFeature(Base):
    __tablename__ = "premium_features"
    __table_args__ = (UniqueConstraint("plan_id", "name", name="uq_premium_feature"),)
    id = Column(Integer, primary_key=True)
    plan_id = Column(Integer, ForeignKey("premium_plans.id", ondelete="CASCADE"), nullable=False, index=True)
    name = Column(String(120), nullable=False)


class Subscription(Base):
    __tablename__ = "subscriptions"
    __table_args__ = (UniqueConstraint("child_id", name="uq_subscription_child"),)
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    child_id = Column(Integer, ForeignKey("children.id", ondelete="CASCADE"), nullable=False, index=True)
    plan_id = Column(Integer, ForeignKey("premium_plans.id", ondelete="SET NULL"), nullable=True)
    status = Column(String(16), default="active", nullable=False)  # active|canceled
    renews_at = Column(DateTime, nullable=True)
    purchased_at = Column(DateTime, default=datetime.utcnow, nullable=False)
    source = Column(String(64), default="billing", nullable=False)
    created_at = Column(DateTime, default=datetime.utcnow, nullable=False)


class GiftCard(Base):
    __tablename__ = "gift_cards"
    __table_args__ = (UniqueConstraint("family_id", "name", name="uq_gift_card"),)
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    name = Column(String(160), nullable=False)
    provider = Column(String(200), nullable=True)
    value_cents = Column(Integer, default=0, nullable=False)
    code = Column(String(64), unique=True, nullable=True)
    active = Column(Boolean, default=True, nullable=False)
    created_at = Column(DateTime, default=datetime.utcnow, nullable=False)


class PartnerPayment(Base):
    __tablename__ = "partner_payments"
    __table_args__ = (
        Index("ix_partner_payment_family_child", "family_id", "child_id", "requested_at"),
    )
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    partner_id = Column(Integer, ForeignKey("partner_businesses.id", ondelete="CASCADE"), nullable=False, index=True)
    child_id = Column(Integer, ForeignKey("children.id", ondelete="CASCADE"), nullable=False, index=True)
    amount_cents = Column(Integer, nullable=False)  # MVC in centesimi
    status = Column(String(16), default="pending", nullable=False)  # pending|approved|rejected
    requested_at = Column(DateTime, default=datetime.utcnow, nullable=False)
    reviewed_at = Column(DateTime, nullable=True)
    reviewed_by = Column(Integer, ForeignKey("users.id", ondelete="SET NULL"), nullable=True)


class AdPlacement(Base):
    __tablename__ = "ad_placements"
    __table_args__ = (UniqueConstraint("family_id", "position", name="uq_ad_placement_position"),)
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    campaign_id = Column(Integer, ForeignKey("ad_campaigns.id", ondelete="SET NULL"), nullable=True)
    position = Column(String(16), nullable=False)  # banner|interstitial|rewarded
    rule = Column(Text, default="{}", nullable=False)
    active = Column(Boolean, default=True, nullable=False)
    created_at = Column(DateTime, default=datetime.utcnow, nullable=False)


class AdEvent(Base):
    __tablename__ = "ad_events"
    __table_args__ = (Index("ix_ad_event_day", "day"),)
    id = Column(Integer, primary_key=True)
    family_id = Column(Integer, ForeignKey("families.id", ondelete="CASCADE"), nullable=False, index=True)
    placement_id = Column(Integer, ForeignKey("ad_placements.id", ondelete="SET NULL"), nullable=True)
    campaign_id = Column(Integer, ForeignKey("ad_campaigns.id", ondelete="SET NULL"), nullable=True)
    day = Column(String(10), nullable=False)
    type = Column(String(16), nullable=False)  # impression|click|conversion
    package_name = Column(String(200), nullable=True)
    value_cents = Column(Integer, default=0, nullable=False)
    created_at = Column(DateTime, default=datetime.utcnow, nullable=False)

# ───────────────────────── DTO ─────────────────────────

class AdCampaignIn(BaseModel):
    name: str
    description: str = ""
    status: str = "active"
    start_date: str | None = None
    end_date: str | None = None
    image_url: str | None = None
    link: str | None = None
    commission_percent: int = 0


class SponsorIn(BaseModel):
    name: str
    contact: str | None = None
    website: str | None = None
    active: bool = True


class ShopProductIn(BaseModel):
    name: str
    description: str = ""
    image_url: str | None = None
    category: str = ""
    price_cents: int = 0
    affiliate_link: str | None = None
    active: bool = True


class CouponIn(BaseModel):
    code: str
    description: str = ""
    discount_percent: int = 0
    valid_from: str | None = None
    valid_to: str | None = None
    active: bool = True


class PartnerBusinessIn(BaseModel):
    name: str
    category: str = ""
    link: str | None = None
    active: bool = True


class PremiumPlanIn(BaseModel):
    name: str
    price_cents: int
    interval: str = "monthly"
    features: list[str] = []
    active: bool = True


class GiftCardIn(BaseModel):
    name: str
    provider: str | None = None
    value_cents: int = 0
    code: str | None = None
    active: bool = True


class AdPlacementIn(BaseModel):
    campaign_id: int | None = None
    position: str  # banner|interstitial|rewarded
    rule: dict = {}
    active: bool = True


class AdEventIn(BaseModel):
    placement_id: int
    type: str  # impression|click|conversion
    package_name: str | None = None
    value_cents: int = 0


class VerifySubscriptionIn(BaseModel):
    child_id: int
    product_id: int
    purchase_token: str


# ───────────────────────── Helper ─────────────────────────

def _parse_features(text: str) -> list[str]:
    try:
        data = json.loads(text or "[]")
        return [str(x) for x in data] if isinstance(data, list) else []
    except Exception:
        return []


def _serialize_plan(p: PremiumPlan) -> dict:
    return {"id": p.id, "name": p.name, "price_cents": int(p.price_cents),
            "interval": p.interval, "active": p.active, "features": _parse_features(p.features)}


def _add_child_feature(db: Session, plan_id: int, name: str):
    exists = db.execute(select(PremiumFeature).where(
        PremiumFeature.plan_id == plan_id, PremiumFeature.name == name)).scalar_one_or_none()
    if exists is None:
        db.add(PremiumFeature(plan_id=plan_id, name=name))
        db.flush()
        plan = db.execute(select(PremiumPlan).where(PremiumPlan.id == plan_id)).scalar_one()
        feats = [r.name for r in db.execute(
            select(PremiumFeature).where(PremiumFeature.plan_id == plan_id)).scalars().all()]
        plan.features = json.dumps(feats)


# ───────────────────────── Endpoint: campagne pubblicitarie ─────────────────────────

@app.get("/admin/commercial/campaigns")
def list_campaigns(db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    rows = db.execute(select(AdCampaign).where(AdCampaign.family_id == auth.family_id)).scalars().all()
    return [{"id": c.id, "name": c.name, "description": c.description, "status": c.status,
             "start_date": c.start_date, "end_date": c.end_date, "image_url": c.image_url,
             "link": c.link, "commission_percent": int(c.commission_percent or 0)} for c in rows]


@app.post("/admin/commercial/campaigns")
def create_campaign(payload: AdCampaignIn, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    if payload.status not in ("active", "paused"):
        raise HTTPException(400, "status deve essere active o paused")
    c = AdCampaign(family_id=auth.family_id, name=payload.name[:160],
                    description=(payload.description or "")[:1000],
                    status=payload.status,
                    start_date=payload.start_date, end_date=payload.end_date,
                    image_url=payload.image_url, link=payload.link,
                    commission_percent=max(0, min(int(payload.commission_percent or 0), 100)))
    db.add(c)
    audit(db, auth, "commercial.campaign.create", c.name, {"commission_percent": c.commission_percent})
    db.commit()
    return {"ok": True}


@app.patch("/admin/commercial/campaigns/{campaign_id}")
def update_campaign(campaign_id: int, payload: AdCampaignIn, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    c = db.execute(select(AdCampaign).where(AdCampaign.id == campaign_id)).scalar_one_or_none()
    if c is None:
        raise HTTPException(404, "Campagna non trovata")
    if payload.status not in ("active", "paused"):
        raise HTTPException(400, "status deve essere active o paused")
    c.name = (payload.name or c.name)[:160]
    c.description = (payload.description or "")[:1000]
    c.status = payload.status
    c.start_date = payload.start_date
    c.end_date = payload.end_date
    c.image_url = payload.image_url
    c.link = payload.link
    c.commission_percent = max(0, min(int(payload.commission_percent or 0), 100))
    audit(db, auth, "commercial.campaign.update", c.name)
    db.commit()
    return {"ok": True}


@app.delete("/admin/commercial/campaigns/{campaign_id}")
def delete_campaign(campaign_id: int, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    c = db.execute(select(AdCampaign).where(AdCampaign.id == campaign_id)).scalar_one_or_none()
    if c is None:
        raise HTTPException(404, "Campagna non trovata")
    for cs in db.execute(select(CampaignSponsor).where(CampaignSponsor.campaign_id == campaign_id)).scalars().all():
        db.delete(cs)
    db.delete(c)
    audit(db, auth, "commercial.campaign.delete", str(campaign_id))
    db.commit()
    return {"ok": True}


@app.post("/admin/commercial/campaigns/{campaign_id}/sponsors")
def add_campaign_sponsor(campaign_id: int, payload: dict, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    c = db.execute(select(AdCampaign).where(AdCampaign.id == campaign_id)).scalar_one_or_none()
    if c is None:
        raise HTTPException(404, "Campagna non trovata")
    try:
        sid = int((payload or {}).get("sponsor_id", 0))
    except (TypeError, ValueError):
        raise HTTPException(400, "sponsor_id obbligatorio")
    s = db.execute(select(Sponsor).where(Sponsor.id == sid)).scalar_one_or_none()
    if s is None:
        raise HTTPException(404, "Sponsor non trovato")
    ex = db.execute(select(CampaignSponsor).where(
        CampaignSponsor.campaign_id == campaign_id, CampaignSponsor.sponsor_id == sid)).scalar_one_or_none()
    if ex is None:
        db.add(CampaignSponsor(campaign_id=campaign_id, sponsor_id=sid))
    db.commit()
    return {"ok": True}


@app.delete("/admin/commercial/campaigns/{campaign_id}/sponsors/{sponsor_id}")
def remove_campaign_sponsor(campaign_id: int, sponsor_id: int, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    db.execute(delete(CampaignSponsor).where(
        CampaignSponsor.campaign_id == campaign_id,
        CampaignSponsor.sponsor_id == sponsor_id))
    db.commit()
    return {"ok": True}

# ───────────────────────── Endpoint: sponsor ─────────────────────────

@app.get("/admin/commercial/sponsors")
def list_sponsors(db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    rows = db.execute(select(Sponsor).where(Sponsor.family_id == auth.family_id)).scalars().all()
    return [{"id": s.id, "name": s.name, "contact": s.contact, "website": s.website, "active": s.active} for s in rows]


@app.post("/admin/commercial/sponsors")
def create_sponsor(payload: SponsorIn, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    db.add(Sponsor(family_id=auth.family_id, name=payload.name[:160],
                   contact=payload.contact, website=payload.website, active=payload.active))
    db.commit()
    return {"ok": True}


@app.patch("/admin/commercial/sponsors/{sponsor_id}")
def update_sponsor(sponsor_id: int, payload: SponsorIn, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    s = db.execute(select(Sponsor).where(Sponsor.id == sponsor_id)).scalar_one_or_none()
    if s is None:
        raise HTTPException(404, "Sponsor non trovato")
    s.name = (payload.name or s.name)[:160]
    s.contact = payload.contact
    s.website = payload.website
    s.active = payload.active
    db.commit()
    return {"ok": True}


@app.delete("/admin/commercial/sponsors/{sponsor_id}")
def delete_sponsor(sponsor_id: int, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    s = db.execute(select(Sponsor).where(Sponsor.id == sponsor_id)).scalar_one_or_none()
    if s is None:
        raise HTTPException(404, "Sponsor non trovato")
    db.execute(delete(CampaignSponsor).where(CampaignSponsor.sponsor_id == sponsor_id))
    db.execute(delete(AdCampaign).where(
        AdCampaign.id.in_(select(CampaignSponsor.campaign_id).where(CampaignSponsor.sponsor_id == sponsor_id))))
    db.delete(s)
    db.commit()
    return {"ok": True}

# ───────────────────────── Endpoint: shop, coupon, partner, gift card ─────────────────────────

@app.get("/admin/commercial/products")
def list_products(db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    rows = db.execute(select(ShopProduct).where(ShopProduct.family_id == auth.family_id)).scalars().all()
    return [{"id": p.id, "name": p.name, "description": p.description, "image_url": p.image_url,
             "category": p.category, "price_cents": int(p.price_cents or 0),
             "affiliate_link": p.affiliate_link, "active": p.active} for p in rows]


@app.post("/admin/commercial/products")
def create_product(payload: ShopProductIn, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    db.add(ShopProduct(family_id=auth.family_id, name=payload.name[:160],
                       description=(payload.description or "")[:1000], image_url=payload.image_url,
                       category=payload.category[:80], price_cents=max(0, int(payload.price_cents or 0)),
                       affiliate_link=payload.affiliate_link, active=payload.active))
    db.commit()
    return {"ok": True}


@app.patch("/admin/commercial/products/{product_id}")
def update_product(product_id: int, payload: ShopProductIn, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    p = db.execute(select(ShopProduct).where(ShopProduct.id == product_id)).scalar_one_or_none()
    if p is None:
        raise HTTPException(404, "Prodotto non trovato")
    p.name = (payload.name or p.name)[:160]
    p.description = (payload.description or "")[:1000]
    p.image_url = payload.image_url
    p.category = (payload.category or "")[:80]
    p.price_cents = max(0, int(payload.price_cents or 0))
    p.affiliate_link = payload.affiliate_link
    p.active = payload.active
    db.commit()
    return {"ok": True}


@app.delete("/admin/commercial/products/{product_id}")
def delete_product(product_id: int, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    p = db.execute(select(ShopProduct).where(ShopProduct.id == product_id)).scalar_one_or_none()
    if p is None:
        raise HTTPException(404, "Prodotto non trovato")
    db.delete(p)
    db.commit()
    return {"ok": True}


@app.get("/admin/commercial/coupons")
def list_coupons(db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    rows = db.execute(select(Coupon).where(Coupon.family_id == auth.family_id)).scalars().all()
    return [{"id": c.id, "code": c.code, "description": c.description,
             "discount_percent": int(c.discount_percent or 0),
             "valid_from": c.valid_from, "valid_to": c.valid_to, "active": c.active} for c in rows]


@app.post("/admin/commercial/coupons")
def create_coupon(payload: CouponIn, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    db.add(Coupon(family_id=auth.family_id, code=payload.code[:80],
                  description=(payload.description or "")[:300],
                  discount_percent=max(0, min(int(payload.discount_percent or 0), 100)),
                  valid_from=payload.valid_from, valid_to=payload.valid_to, active=payload.active))
    db.commit()
    return {"ok": True}


@app.patch("/admin/commercial/coupons/{coupon_id}")
def update_coupon(coupon_id: int, payload: CouponIn, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    c = db.execute(select(Coupon).where(Coupon.id == coupon_id)).scalar_one_or_none()
    if c is None:
        raise HTTPException(404, "Coupon non trovato")
    c.code = (payload.code or c.code)[:80]
    c.description = (payload.description or "")[:300]
    c.discount_percent = max(0, min(int(payload.discount_percent or 0), 100))
    c.valid_from = payload.valid_from
    c.valid_to = payload.valid_to
    c.active = payload.active
    db.commit()
    return {"ok": True}


@app.delete("/admin/commercial/coupons/{coupon_id}")
def delete_coupon(coupon_id: int, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    c = db.execute(select(Coupon).where(Coupon.id == coupon_id)).scalar_one_or_none()
    if c is None:
        raise HTTPException(404, "Coupon non trovato")
    db.delete(c)
    db.commit()
    return {"ok": True}


@app.get("/admin/commercial/partners")
def list_partners(db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    rows = db.execute(select(PartnerBusiness).where(PartnerBusiness.family_id == auth.family_id)).scalars().all()
    return [{"id": p.id, "name": p.name, "category": p.category, "link": p.link, "active": p.active} for p in rows]


@app.post("/admin/commercial/partners")
def create_partner(payload: PartnerBusinessIn, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    db.add(PartnerBusiness(family_id=auth.family_id, name=payload.name[:160],
                           category=payload.category[:80], link=payload.link, active=payload.active))
    db.commit()
    return {"ok": True}


@app.patch("/admin/commercial/partners/{partner_id}")
def update_partner(partner_id: int, payload: PartnerBusinessIn, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    p = db.execute(select(PartnerBusiness).where(PartnerBusiness.id == partner_id)).scalar_one_or_none()
    if p is None:
        raise HTTPException(404, "Partner non trovato")
    p.name = (payload.name or p.name)[:160]
    p.category = (payload.category or "")[:80]
    p.link = payload.link
    p.active = payload.active
    db.commit()
    return {"ok": True}


@app.delete("/admin/commercial/partners/{partner_id}")
def delete_partner(partner_id: int, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    p = db.execute(select(PartnerBusiness).where(PartnerBusiness.id == partner_id)).scalar_one_or_none()
    if p is None:
        raise HTTPException(404, "Partner non trovato")
    db.delete(p)
    db.commit()
    return {"ok": True}


@app.get("/admin/commercial/giftcards")
def list_giftcards(db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    rows = db.execute(select(GiftCard).where(GiftCard.family_id == auth.family_id)).scalars().all()
    return [{"id": g.id, "name": g.name, "provider": g.provider,
             "value_cents": int(g.value_cents or 0), "active": g.active} for g in rows]


@app.post("/admin/commercial/giftcards")
def create_giftcard(payload: GiftCardIn, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    code = (payload.code or "").strip()[:64] or f"GIFT-{uuid.uuid4().hex[:8].upper()}"
    if db.execute(select(GiftCard).where(GiftCard.code == code)).scalar_one_or_none():
        raise HTTPException(409, "Codice già in uso")
    db.add(GiftCard(family_id=auth.family_id, name=payload.name[:160],
                    provider=payload.provider, value_cents=max(0, int(payload.value_cents or 0)),
                    code=code, active=payload.active))
    db.commit()
    return {"ok": True}


@app.patch("/admin/commercial/giftcards/{giftcard_id}")
def update_giftcard(giftcard_id: int, payload: GiftCardIn, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    g = db.execute(select(GiftCard).where(GiftCard.id == giftcard_id)).scalar_one_or_none()
    if g is None:
        raise HTTPException(404, "Gift card non trovata")
    if payload.code is not None:
        code = payload.code.strip()[:64]
        if db.execute(select(GiftCard).where(GiftCard.code == code, GiftCard.id != giftcard_id)).scalar_one_or_none():
            raise HTTPException(409, "Codice già in uso")
        g.code = code
    g.name = (payload.name or g.name)[:160]
    g.provider = payload.provider
    g.value_cents = max(0, int(payload.value_cents or 0))
    g.active = payload.active
    db.commit()
    return {"ok": True}


@app.delete("/admin/commercial/giftcards/{giftcard_id}")
def delete_giftcard(giftcard_id: int, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    g = db.execute(select(GiftCard).where(GiftCard.id == giftcard_id)).scalar_one_or_none()
    if g is None:
        raise HTTPException(404, "Gift card non trovata")
    db.delete(g)
    db.commit()
    return {"ok": True}


# ───────────────────────── Endpoint: piani Premium ─────────────────────────

@app.get("/admin/commercial/plans")
def list_plans(db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    rows = db.execute(select(PremiumPlan).where(PremiumPlan.family_id == auth.family_id)).scalars().all()
    return [_serialize_plan(p) for p in rows]


@app.post("/admin/commercial/plans")
def create_plan(payload: PremiumPlanIn, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    if payload.interval not in ("monthly", "annual"):
        raise HTTPException(400, "interval deve essere monthly o annual")
    p = PremiumPlan(family_id=auth.family_id, name=payload.name[:120],
                    price_cents=max(0, int(payload.price_cents)), interval=payload.interval,
                    features=json.dumps(payload.features or []), active=payload.active)
    db.add(p)
    db.flush()
    for f in (payload.features or []):
        _add_child_feature(db, p.id, str(f))
    audit(db, auth, "commercial.plan.create", p.name)
    db.commit()
    return {"ok": True}


@app.patch("/admin/commercial/plans/{plan_id}")
def update_plan(plan_id: int, payload: PremiumPlanIn, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    p = db.execute(select(PremiumPlan).where(PremiumPlan.id == plan_id)).scalar_one_or_none()
    if p is None:
        raise HTTPException(404, "Piano non trovato")
    if payload.interval not in ("monthly", "annual"):
        raise HTTPException(400, "interval deve essere monthly o annual")
    p.name = (payload.name or p.name)[:120]
    p.price_cents = max(0, int(payload.price_cents))
    p.interval = payload.interval
    p.features = json.dumps(payload.features or [])
    p.active = payload.active
    db.commit()
    return {"ok": True}


@app.delete("/admin/commercial/plans/{plan_id}")
def delete_plan(plan_id: int, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    db.execute(delete(PremiumFeature).where(PremiumFeature.plan_id == plan_id))
    p = db.execute(select(PremiumPlan).where(PremiumPlan.id == plan_id)).scalar_one_or_none()
    if p is None:
        raise HTTPException(404, "Piano non trovato")
    db.delete(p)
    db.commit()
    return {"ok": True}


@app.post("/admin/commercial/plans/{plan_id}/features")
def add_plan_feature(plan_id: int, payload: dict, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    p = db.execute(select(PremiumPlan).where(PremiumPlan.id == plan_id)).scalar_one_or_none()
    if p is None:
        raise HTTPException(404, "Piano non trovato")
    name = (payload or {}).get("name")
    if not name:
        raise HTTPException(400, "name obbligatorio")
    _add_child_feature(db, plan_id, str(name)[:120])
    db.commit()
    return {"ok": True}


@app.delete("/admin/commercial/plans/{plan_id}/features/{feature_id}")
def delete_plan_feature(plan_id: int, feature_id: int, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    f = db.execute(select(PremiumFeature).where(PremiumFeature.id == feature_id)).scalar_one_or_none()
    if f is None or f.plan_id != plan_id:
        raise HTTPException(404, "Funzionalità non trovata")
    db.delete(f)
    db.commit()
    return {"ok": True}

# ───────────────────────── Endpoint: posizioni pubblicitarie e abbonamenti ─────────────────────────

@app.get("/admin/commercial/placements")
def list_placements(db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    rows = db.execute(select(AdPlacement).where(AdPlacement.family_id == auth.family_id)).scalars().all()
    return [{"id": p.id, "campaign_id": p.campaign_id, "position": p.position,
             "rule": json.loads(p.rule or "{}"), "active": p.active} for p in rows]


@app.post("/admin/commercial/placements")
def create_placement(payload: AdPlacementIn, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    if payload.position not in ("banner", "interstitial", "rewarded"):
        raise HTTPException(400, "position deve essere banner, interstitial o rewarded")
    if db.execute(select(AdPlacement).where(
        AdPlacement.family_id == auth.family_id, AdPlacement.position == payload.position)).scalar_one_or_none():
        raise HTTPException(400, "Esiste già una posizione per ogni tipo di annuncio")
    db.add(AdPlacement(family_id=auth.family_id, campaign_id=payload.campaign_id,
                       position=payload.position, rule=json.dumps(payload.rule or {}), active=payload.active))
    db.commit()
    return {"ok": True}


@app.patch("/admin/commercial/placements/{placement_id}")
def update_placement(placement_id: int, payload: AdPlacementIn, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    p = db.execute(select(AdPlacement).where(AdPlacement.id == placement_id)).scalar_one_or_none()
    if p is None:
        raise HTTPException(404, "Posizione non trovata")
    if payload.position not in ("banner", "interstitial", "rewarded"):
        raise HTTPException(400, "position non valido")
    p.campaign_id = payload.campaign_id
    p.position = payload.position
    p.rule = json.dumps(payload.rule or {})
    p.active = payload.active
    db.commit()
    return {"ok": True}


@app.delete("/admin/commercial/placements/{placement_id}")
def delete_placement(placement_id: int, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    p = db.execute(select(AdPlacement).where(AdPlacement.id == placement_id)).scalar_one_or_none()
    if p is None:
        raise HTTPException(404, "Posizione non trovata")
    db.delete(p)
    db.commit()
    return {"ok": True}


def _verify_subscription(payload: VerifySubscriptionIn, db: Session, auth: Auth) -> dict:
    child = child_in_family(db, auth.family_id, payload.child_id)
    plan = db.execute(select(PremiumPlan).where(PremiumPlan.id == payload.product_id)).scalar_one_or_none()
    if plan is None:
        raise HTTPException(404, "Piano non trovato")
    existing = db.execute(select(Subscription).where(Subscription.child_id == child.id)).scalar_one_or_none()
    now = datetime.utcnow()
    if existing is not None:
        existing.status = "active"
        existing.plan_id = plan.id
        existing.source = (payload.purchase_token or "billing")[:64]
        existing.renews_at = now + (timedelta(days=365) if plan.interval == "annual" else timedelta(days=30))
    else:
        db.add(Subscription(family_id=child.family_id, child_id=child.id, plan_id=plan.id,
                             status="active", renews_at=now + (timedelta(days=365) if plan.interval == "annual" else timedelta(days=30)),
                             source=(payload.purchase_token or "billing")[:64]))
    db.commit()
    notify(db, child.user_id, "Abbonamento Premium attivato",
           f"Piano '{plan.name}' attivo per il figlio {child.name}", child.family_id,
           kind="subscription", sender_id=auth.user_id)
    return {"ok": True, "child_id": child.id, "plan_id": plan.id, "plan_name": plan.name}


@app.post("/admin/commercial/subscriptions/verify")
def verify_subscription(payload: VerifySubscriptionIn, db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    return _verify_subscription(payload, db, auth)


# ───────────────────────── Endpoint: eventi pubblicità ─────────────────────────

@app.post("/ad/events")
def record_ad_event(payload: AdEventIn, db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    pl = db.execute(select(AdPlacement).where(AdPlacement.id == payload.placement_id)).scalar_one_or_none()
    if pl is None:
        raise HTTPException(404, "Posizione pubblicità non trovata")
    if payload.type not in ("impression", "click", "conversion"):
        raise HTTPException(400, "type deve essere impression, click o conversion")
    db.add(AdEvent(family_id=auth.family_id, placement_id=pl.id, campaign_id=pl.campaign_id,
                    day=datetime.utcnow().strftime("%Y-%m-%d"), type=payload.type,
                    package_name=payload.package_name, value_cents=max(0, int(payload.value_cents or 0))))
    db.commit()
    return {"ok": True}


# ───────────────────────── Statistiche e ricavi ─────────────────────────

@app.get("/admin/commercial/stats")
def commercial_stats(db: Session = Depends(get_db), auth: Auth = Depends(admin_only)):
    events = db.execute(select(AdEvent)).scalars().all()
    per_campaign: dict[int, dict] = {}
    for e in events:
        c = db.execute(select(AdCampaign).where(AdCampaign.id == e.campaign_id)).scalar_one_or_none() if e.campaign_id else None
        key = e.campaign_id if e.campaign_id is not None else ("placement", e.placement_id)
        d = per_campaign.setdefault(key, {"impressions": 0, "clicks": 0, "conversions": 0, "revenue_cents": 0, "commission_cents": 0})
        if e.type == "impression":
            d["impressions"] += 1
        elif e.type == "click":
            d["clicks"] += 1
        else:
            d["conversions"] += 1
            d["revenue_cents"] += int(e.value_cents or 0)
    total = {"impressions": 0, "clicks": 0, "conversions": 0, "revenue_cents": 0, "commission_cents": 0}
    for key, d in per_campaign.items():
        for k in total:
            total[k] += d[k]
        c = None
        if isinstance(key, int):
            c = db.execute(select(AdCampaign).where(AdCampaign.id == key)).scalar_one_or_none()
        if c is not None and c.commission_percent:
            total["commission_cents"] += int(round(d["revenue_cents"] * c.commission_percent / 100.0))
    return {"impressions": total["impressions"], "clicks": total["clicks"],
            "conversions": total["conversions"], "revenue_cents": total["revenue_cents"],
            "commission_cents": total["commission_cents"]}


# ───────────────────────── Endpoint pubblici per l'app User ─────────────────────────

@app.get("/commercial/products")
def public_products(db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    rows = db.execute(select(ShopProduct).where(ShopProduct.family_id == auth.family_id, ShopProduct.active == True)).scalars().all()
    return [{"id": p.id, "name": p.name, "description": p.description,
             "image_url": p.image_url, "category": p.category,
             "price_cents": int(p.price_cents or 0), "affiliate_link": p.affiliate_link} for p in rows]


@app.get("/commercial/coupons")
def public_coupons(db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    today = datetime.utcnow().strftime("%Y-%m-%d")
    rows = db.execute(select(Coupon).where(
        Coupon.family_id == auth.family_id, Coupon.active == True)).scalars().all()
    out = [c for c in rows
           if (not c.valid_from or c.valid_from <= today) and (not c.valid_to or c.valid_to >= today)]
    return [{"id": c.id, "code": c.code, "description": c.description,
             "discount_percent": int(c.discount_percent or 0)} for c in out]


@app.get("/commercial/giftcards")
def public_giftcards(db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    rows = db.execute(select(GiftCard).where(GiftCard.family_id == auth.family_id, GiftCard.active == True)).scalars().all()
    return [{"id": g.id, "name": g.name, "provider": g.provider, "value_cents": int(g.value_cents or 0)} for g in rows]


@app.get("/commercial/plans")
def public_plans(db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    rows = db.execute(select(PremiumPlan).where(PremiumPlan.family_id == auth.family_id, PremiumPlan.active == True)).scalars().all()
    return [_serialize_plan(p) for p in rows]


@app.get("/family/premium")
def family_premium(child_id: int | None = None, db: Session = Depends(get_db), auth: Auth = Depends(current_auth)):
    ids = visible_child_ids(db, auth)
    if child_id is None:
        if not ids:
            raise HTTPException(403, "Nessun figlio")
        child_id = ids[0] if auth.is_admin else ids[0]
    child = _child_of(db, auth, child_id, admin=auth.is_admin)
    sub = db.execute(select(Subscription).where(Subscription.child_id == child.id)).scalar_one_or_none()
    plan = None
    if sub is not None and sub.plan_id is not None:
        plan = db.execute(select(PremiumPlan).where(PremiumPlan.id == sub.plan_id)).scalar_one_or_none()
    if sub is None or sub.status != "active":
        return {"active": False, "plans": [ _serialize_plan(p) for p in db.execute(
            select(PremiumPlan).where(PremiumPlan.family_id == auth.family_id, PremiumPlan.active == True)).scalars().all()]}
    features = []
    if plan is not None:
        features = [r.name for r in db.execute(select(PremiumFeature).where(PremiumFeature.plan_id == plan.id)).scalars().all()]
    return {"active": True, "child_id": child.id,
            "plan": _serialize_plan(plan) if plan else None,
            "features": features,
            "renews_at": sub.renews_at.isoformat() + "Z" if sub.renews_at else None}

Base.metadata.create_all(engine)
