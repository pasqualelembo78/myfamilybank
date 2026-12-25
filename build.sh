#!/usr/bin/env bash
#
# build.sh — MyFamilyBank: build debug+release dei due APK, test unitari + avvio del backend.
#
# Script di build e avvio backend per MyFamilyBank.
#
# Uso:
#   ./build.sh              # genera APK debug+release (user + admin), test unitari, poi avvia/riavvia il backend
#   ./build.sh --apk-only   # genera solo gli APK debug+release (niente backend)
#   ./build.sh --backend-only   # avvia/verifica solo il backend
#   ./build.sh --restart    # riavvia il backend (oltre alla build APK)
#   ./build.sh --stop       # ferma il backend
#   ./build.sh --status     # mostra stato del backend
#
# Output APK (debug: installabili via adb; release: firmati, installabili):
#   dist/MyFamilyBank-user-debug.apk     -> com.intelligame.bank
#   dist/MyFamilyBank-admin-debug.apk    -> com.intelligame.bank.admin
#   dist/MyFamilyBank-user-release.apk     -> com.intelligame.bank
#   dist/MyFamilyBank-admin-release.apk    -> com.intelligame.bank.admin
#
# ENV utili:
#   BANK_BACKEND_PORT=5110        porta del backend (default: libera sul VPS)
#   BANK_BACKEND_HOST=0.0.0.0
#   BANK_BACKEND_PYTHON=python3
#   BANK_LOG=/tmp/myfamilybank_backend.log
#   BANK_MIN_FREE_MB=200
#   BANK_SKIP_APK=1               salta la build APK
#   BANK_SKIP_BACKEND=1           salta l'avvio backend
#
set -euo pipefail

cd "$(dirname "$0")"
ROOT_DIR="$PWD"
BDIR="$ROOT_DIR/backend"

PORT="${BANK_BACKEND_PORT:-5110}"
HOST="${BANK_BACKEND_HOST:-0.0.0.0}"
LOG="${BANK_LOG:-/tmp/myfamilybank_backend.log}"
MIN_FREE_MB="${BANK_MIN_FREE_MB:-200}"
RESTART=1
ACTION="build"
DO_APK=1
DO_BACKEND=1

for arg in "$@"; do
    case "$arg" in
        --restart)       RESTART=1 ;;
        --stop)          ACTION="stop" ;;
        --status)        ACTION="status" ;;
        --apk-only)      DO_APK=1; DO_BACKEND=0 ;;
        --backend-only)  DO_APK=0; DO_BACKEND=1 ;;
        *)
            echo ">> [args] argomento ignorato: $arg" >&2
            ;;
    esac
done

[ "${BANK_SKIP_APK:-0}" = "1" ] && DO_APK=0
[ "${BANK_SKIP_BACKEND:-0}" = "1" ] && DO_BACKEND=0

if [ ! -f "$BDIR/app.py" ] || [ ! -f "$BDIR/start_backend.sh" ]; then
    echo "!! Backend MyFamilyBank non trovato in $BDIR" >&2
    exit 1
fi
chmod +x "$BDIR/start_backend.sh" 2>/dev/null || true

free_mb() {
    local m
    m="$(df -Pm "$ROOT_DIR" 2>/dev/null | awk 'NR==2 {print int($4)}')"
    echo "${m:-0}"
}

ensure_space() {
    local free
    free="$(free_mb)"
    echo ">> Spazio libero: ${free} MB"
    if [ "$free" -lt "$MIN_FREE_MB" ]; then
        echo "!! Spazio insufficiente (< ${MIN_FREE_MB} MB): build interrotta." >&2
        exit 1
    fi
}

port_in_use() {
    ss -ltn 2>/dev/null | awk -v p=":$PORT" '$4 ~ p"$" {found=1} END {exit found ? 0 : 1}'
}

health_url() {
    echo "http://127.0.0.1:$PORT/api/health"
}

is_healthy() {
    curl -fsS -m 3 "$(health_url)" 2>/dev/null | grep -q '"service":"myfamilybank"'
}

ensure_fw_port() {
    command -v ufw >/dev/null 2>&1 || return 0
    ufw status 2>/dev/null | grep -qi "Status: active" || return 0
    if ufw status 2>/dev/null | grep -qw "$PORT/tcp"; then
        echo ">> Firewall: porta $PORT/tcp gia' aperta."
    else
        echo ">> Firewall: apro la porta $PORT/tcp..."
        ufw allow "$PORT/tcp" comment "MyFamilyBank backend" >/dev/null 2>&1 || true
    fi
}

stop_backend() {
    local pattern="uvicorn app:app --host $HOST --port $PORT"
    if pkill -f "$pattern" 2>/dev/null; then
        echo ">> Backend su :$PORT fermato."
    else
        echo ">> Nessun backend MyFamilyBank attivo su :$PORT."
    fi
    sleep 1
}

show_status() {
    if is_healthy; then
        echo ">> Backend ATTIVO su http://$HOST:$PORT"
        echo ">> Health: $(health_url)"
        echo ">> Log: $LOG"
        curl -fsS -m 3 "$(health_url)" 2>/dev/null || true
        echo
    else
        echo ">> Backend NON attivo su :$PORT."
        if port_in_use; then
            echo "!! Porta $PORT occupata da un altro processo." >&2
        fi
        [ -f "$LOG" ] && tail -20 "$LOG" || true
    fi
}

prepare_keystore() {
    local KS="$ROOT_DIR/bank-release.keystore"
    local PROPS="$ROOT_DIR/keystore.properties"
    if [ -f "$KS" ] && [ -f "$PROPS" ]; then
        echo ">> Keystore release presente: $KS"
        return 0
    fi
    echo ">> Genero keystore release MyFamilyBank..."
    rm -f "$KS" "$PROPS"
    local PW
    PW="$(cat /proc/sys/kernel/random/uuid)"
    keytool -genkeypair -v \
        -keystore "$KS" -alias bank \
        -keyalg RSA -keysize 2048 -validity 10000 \
        -storepass "$PW" -keypass "$PW" \
        -dname "CN=MyFamilyBank, OU=MyFamilyBank, O=MyFamilyBank, L=IT, S=IT, C=IT" \
        >/dev/null 2>&1
    ( umask 077
      cat > "$PROPS" <<EOF
storeFile=bank-release.keystore
storePassword=$PW
keyAlias=bank
keyPassword=$PW
EOF
    )
    chmod 600 "$PROPS" "$KS"
    echo ">> Keystore generato (password salvate in $PROPS, chmod 600)."
}

ensure_firebase_configs() {
    local USER_GS="$ROOT_DIR/app/src/user/google-services.json"
    local ADMIN_GS="$ROOT_DIR/app/src/admin/google-services.json"
    local missing=0

    if [ ! -f "$USER_GS" ]; then
        echo "!! Manca Firebase config User: $USER_GS" >&2
        missing=1
    fi
    if [ ! -f "$ADMIN_GS" ]; then
        echo "!! Manca Firebase config Admin: $ADMIN_GS" >&2
        missing=1
    fi

    if [ "$missing" -ne 0 ]; then
        cat >&2 <<'EOF'
!! Configurazione Firebase mancante.
   Scarica i file google-services.json da Firebase Console:
   1) Apri https://console.firebase.google.com/ > progetto "my-familybank"
   2) Impostazioni progetto (icona ingranaggio) > Le tue app
   3) Per l'app Android "com.intelligame.bank" (user) scarica google-services.json
      e salvalo in: app/src/user/google-services.json
   4) Per l'app Android "com.intelligame.bank.admin" (admin) scarica google-services.json
      e salvalo in: app/src/admin/google-services.json
   5) Verifica permessi leggibili dal processo di build, poi rilancia ./build.sh
   Nota: non committare mai credenziali private; google-services.json è già in .gitignore.
EOF
        exit 1
    fi

    echo ">> Firebase config presenti: user + admin google-services.json"
}

clean_old_apks() {
    local PUB_DIR="/var/www/myfamilybank"
    local targets=(
        "$ROOT_DIR/dist/MyFamilyBank-user-release.apk"
        "$ROOT_DIR/dist/MyFamilyBank-admin-release.apk"
        "$ROOT_DIR/dist/MyFamilyBank-user-debug.apk"
        "$ROOT_DIR/dist/MyFamilyBank-admin-debug.apk"
        "$ROOT_DIR/app/build/outputs/apk/user/release/app-user-release.apk"
        "$ROOT_DIR/app/build/outputs/apk/admin/release/app-admin-release.apk"
        "$ROOT_DIR/app/build/outputs/apk/user/debug/app-user-debug.apk"
        "$ROOT_DIR/app/build/outputs/apk/admin/debug/app-admin-debug.apk"
        "$PUB_DIR/MyFamilyBank-user-release.apk"
        "$PUB_DIR/MyFamilyBank-admin-release.apk"
    )
    echo ">> Pulizia APK precedenti (dist, build release, sito myfamilybank.it)..."
    for f in "${targets[@]}"; do
        if [ -f "$f" ]; then
            rm -f "$f"
            echo "   - rimosso: $f"
        fi
    done
}

build_apks() {
    local USER_SRC="$ROOT_DIR/app/build/outputs/apk/user/release/app-user-release.apk"
    local ADMIN_SRC="$ROOT_DIR/app/build/outputs/apk/admin/release/app-admin-release.apk"
    local USER_DEBUG_SRC="$ROOT_DIR/app/build/outputs/apk/user/debug/app-user-debug.apk"
    local ADMIN_DEBUG_SRC="$ROOT_DIR/app/build/outputs/apk/admin/debug/app-admin-debug.apk"

    ensure_firebase_configs
    clean_old_apks
    prepare_keystore
    chmod +x "$ROOT_DIR/gradlew"

    echo ">> Build unit test (UserDebug + AdminDebug)..."
    ( cd "$ROOT_DIR" && ./gradlew :app:testUserDebugUnitTest :app:testAdminDebugUnitTest --no-daemon )

    echo ">> Build APK debug (user + admin)..."
    ( cd "$ROOT_DIR" && FCM_ENABLED="${FCM_ENABLED:-true}" ./gradlew assembleUserDebug assembleAdminDebug --no-daemon )

    echo ">> Build APK release (user + admin)..."
    ( cd "$ROOT_DIR" && FCM_ENABLED="${FCM_ENABLED:-true}" ./gradlew assembleUserRelease assembleAdminRelease --no-daemon )

    [ -f "$USER_SRC" ]  || { echo "!! APK user non generato" >&2; exit 1; }
    [ -f "$ADMIN_SRC" ] || { echo "!! APK admin non generato" >&2; exit 1; }
    [ -f "$USER_DEBUG_SRC" ]  || { echo "!! APK user debug non generato" >&2; exit 1; }
    [ -f "$ADMIN_DEBUG_SRC" ] || { echo "!! APK admin debug non generato" >&2; exit 1; }

    mkdir -p "$ROOT_DIR/dist"
    cp -f "$USER_SRC"  "$ROOT_DIR/dist/MyFamilyBank-user-release.apk"
    cp -f "$ADMIN_SRC" "$ROOT_DIR/dist/MyFamilyBank-admin-release.apk"
    cp -f "$USER_DEBUG_SRC"  "$ROOT_DIR/dist/MyFamilyBank-user-debug.apk"
    cp -f "$ADMIN_DEBUG_SRC" "$ROOT_DIR/dist/MyFamilyBank-admin-debug.apk"
    rm -f "$ROOT_DIR/dist"/*release-unsigned.apk
    rm -f "$ROOT_DIR/dist"/*debug-unsigned.apk

    local AAPT2 APKSIGNER
    AAPT2="$(ls -d /root/Android/Sdk/build-tools/*/aapt2 2>/dev/null | sort -V | tail -1)"
    APKSIGNER="$(dirname "$AAPT2")/apksigner"

    for apk in "$ROOT_DIR/dist/MyFamilyBank-user-release.apk" "$ROOT_DIR/dist/MyFamilyBank-admin-release.apk"; do
        "$APKSIGNER" verify "$apk"
        echo ">> $(basename "$apk"): firmato OK"
        "$AAPT2" dump badging "$apk" 2>/dev/null | grep '^package:' || true
    done

    local PUB_DIR="/var/www/myfamilybank"
    mkdir -p "$PUB_DIR"
    cp -f "$ROOT_DIR/dist/MyFamilyBank-user-release.apk" "$PUB_DIR/MyFamilyBank-user-release.apk"
    cp -f "$ROOT_DIR/dist/MyFamilyBank-admin-release.apk" "$PUB_DIR/MyFamilyBank-admin-release.apk"
    chmod 644 "$PUB_DIR/MyFamilyBank-user-release.apk" "$PUB_DIR/MyFamilyBank-admin-release.apk"
    echo ">> APK copiati in $PUB_DIR (MyFamilyBank-user-release.apk, MyFamilyBank-admin-release.apk)"
    echo ">> APK debug copiati in $ROOT_DIR/dist (MyFamilyBank-user-debug.apk, MyFamilyBank-admin-debug.apk)"
}
if [ "$ACTION" = "status" ]; then
    if command -v systemctl >/dev/null 2>&1 && [ -f /etc/systemd/system/myfamilybank.service ]; then
        systemctl status myfamilybank --no-pager -l | head -20 || true
    fi
    show_status
    exit 0
fi

if [ "$ACTION" = "stop" ]; then
    if command -v systemctl >/dev/null 2>&1 && [ -f /etc/systemd/system/myfamilybank.service ]; then
        systemctl stop myfamilybank && echo ">> Backend systemd fermato (myfamilybank.service)."
    else
        stop_backend
    fi
    exit 0
fi

ensure_space

if [ "$DO_APK" = "1" ]; then
    build_apks
else
    echo ">> Build APK saltata."
fi

if [ "$DO_BACKEND" != "1" ]; then
    echo ">> Backend saltato."
    exit 0
fi

if is_healthy && [ "$RESTART" != "1" ]; then
    echo ">> Backend MyFamilyBank gia' attivo su :$PORT."
    show_status
    exit 0
fi

if port_in_use && ! is_healthy; then
    echo "!! La porta $PORT e' occupata da un altro servizio." >&2
    echo "   Usa BANK_BACKEND_PORT=5111 $0" >&2
    exit 1
fi

if ! python3 -c 'import fastapi, uvicorn' >/dev/null 2>&1; then
    echo "!! fastapi/uvicorn non disponibili su python3." >&2
    exit 1
fi

ensure_fw_port

if command -v systemctl >/dev/null 2>&1 && [ -f /etc/systemd/system/myfamilybank.service ]; then
    echo ">> Avvio backend MyFamilyBank via systemd..."
    systemctl daemon-reload
    systemctl enable myfamilybank >/dev/null 2>&1 || true
    if [ "$RESTART" = "1" ]; then
        systemctl restart myfamilybank
    else
        systemctl start myfamilybank
    fi
    for _ in $(seq 1 15); do
        sleep 1
        if is_healthy; then
            echo ">> Backend ATTIVO (systemd) su http://$HOST:$PORT"
            systemctl status myfamilybank --no-pager -l | head -8 || true
            exit 0
        fi
    done
    echo "!! Backend systemd non raggiungibile dopo 15s." >&2
    systemctl status myfamilybank --no-pager -l | tail -20 >&2 || true
    exit 1
fi

if [ "$RESTART" = "1" ] && is_healthy; then
    stop_backend
fi

echo ">> Avvio backend MyFamilyBank su http://$HOST:$PORT ..."
(
    cd "$BDIR"
    BANK_BACKEND_PORT="$PORT" \
    BANK_BACKEND_HOST="$HOST" \
    BANK_LOG="$LOG" \
    BANK_BACKEND_PYTHON="${BANK_BACKEND_PYTHON:-python3}" \
    ./start_backend.sh
)

for _ in $(seq 1 15); do
    sleep 1
    if is_healthy; then
        echo ">> Backend ATTIVO su http://$HOST:$PORT"
        exit 0
    fi
done

echo "!! Backend non raggiungibile dopo 15s. Log: $LOG" >&2
[ -f "$LOG" ] && tail -30 "$LOG" >&2 || true
exit 1
