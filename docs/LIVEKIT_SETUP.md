# LiveKit self-hosted — MyFamilyBank

LiveKit è il **motore multimediale predefinito** per audio, video e ascolto
ambientale autorizzato (`MEDIA_ENGINE=livekit`). Il precedente trasporto
**WebRTC resta completamente intatto** come alternativa per test e rollback
(`MEDIA_ENGINE=webrtc`), attivabile lato backend **senza ricompilare le app**.

Non sono state rimosse API, funzionalità, chat, pagamenti, DB o servizi esistenti.

## Architettura

```text
App Android (User / Admin)
   │  wss://www.myfamilybank.it/livekit/rtc?access_token=<JWT temporaneo>
   ▼
Apache 443 (TLS/WSS, certificato Let's Encrypt esistente)
   │  ProxyPass /livekit ws://127.0.0.1:7880/
   ▼
LiveKit Server v1.14.1 (network_mode: host, HTTP :7880 loopback)
   ├── Redis 7.4.2-alpine dedicato su 127.0.0.1:6380 (isolato da :6379)
   ├── RTC UDP :50000-50100 (UFW), node_ip 82.165.218.56, external_ip_only
   └── TURN esistente (coturn :3478 UDP/TCP, :5349 TLS) via secret_file
        └── stesse credenziali HMAC del fallback WebRTC (/etc/myfamilybank/turn_secret)
```

Backend FastAPI `:5110` (dietro `/api`):
- `GET /calls/config` → `media_engine` e `livekit_url` (oltre a `iceServers` WebRTC).
- `GET /media/engine` → stato del motore.
- `POST /media/token` → emette **solo il backend** un JWT HS256 temporaneo
  (`iss = LIVEKIT_API_KEY`, `sub = ruolo:id`, `video.room = mfb-{family_id}-{call_id}`,
  `roomJoin`, `canPublish`/`canSubscribe`, `canPublishSources`, `exp`).
- `POST /media/tokens/revoke` → revoca i token in DB e chiama
  `DeleteRoom` su LiveKit per chiudere le sessioni attive.
- Su `end` / `cancel` / `reject` / `expire` / revoca del consenso: revoca
  automatica dei token + `DeleteRoom`.
- Ogni emissione/revoca è registrata in `audit_logs` (`media.token.create`,
  `media.token.revoke`), e i token in `media_tokens` (con `jti`, `user_id`,
  `family_id`, `call_id`, `expires_at`, `revoked`).

Permessi minimi per ruolo/tipo:
| Tipo | Admin | Figlio |
|---|---|---|
| `audio` | `canPublish=true` (`microphone`) | `canPublish=true` (`microphone`) |
| `video` | `canPublish=true` (`microphone`, `camera`) | `canPublish=true` (`microphone`, `camera`) |
| `ambient` | **`canPublish=false`**, `canSubscribe=true` (solo ascolto) | `canPublish=true` (`microphone`) |

Nessun token LiveKit è mai generato nel client Android; l'app riceve solo
il JWT dal backend autenticato con la sessione utente.

## Installazione / configurazione sul VPS

Tutti i file di deploy stanno in `infra/livekit/` nel repo (senza segreti).
La copia operativa è in `/opt/myfamilybank/livekit/`.

1. **Backup preventivo** (già eseguito prima delle modifiche):
   `/root/backups/myfamilybank-prelivekit-20261223-234253`
   (percorso in `/root/backups/.latest-prelivekit`): repo HEAD, dump DB,
   `backend/.env`, Apache, `turnserver.conf`, APK, certificati, UFW, dpkg.

2. **Docker / Compose** già installati (`docker.io`, `docker-compose-v2`).
   Versioni fisse: `livekit/livekit-server:v1.14.1`, `redis:7.4.2-alpine`.

3. **Chiavi API** (fuori dal repo, `chmod 600`):
   ```bash
   mkdir -p /opt/myfamilybank/livekit
   cp infra/livekit/docker-compose.yml infra/livekit/livekit.yaml /opt/myfamilybank/livekit/
   docker run --rm --entrypoint /livekit-server livekit/livekit-server:v1.14.1 generate-keys
   # -> LIVEKIT_API_KEY / LIVEKIT_API_SECRET
   printf 'LIVEKIT_API_KEY=...\nLIVEKIT_API_SECRET=...\n' > /opt/myfamilybank/livekit/.env
   chmod 600 /opt/myfamilybank/livekit/.env
   cd /opt/myfamilybank/livekit && docker compose up -d
   ```
   Le stesse chiavi vanno in `backend/.env` (`LIVEKIT_API_KEY`,
   `LIVEKIT_API_SECRET`, `LIVEKIT_PUBLIC_URL=wss://www.myfamilybank.it/livekit`,
   `LIVEKIT_TOKEN_TTL_SECONDS=3600`, `LIVEKIT_ADMIN_URL=http://127.0.0.1:7880`).

4. **Firewall UFW** (servizi esistenti invariati):
   ```bash
   ufw allow 50000:50100/udp comment 'LiveKit RTC UDP'
   # 443/tcp (Apache WSS), 3478/tcp+udp, 5349/tcp (coturn) già aperti
   ```

5. **Apache** (`/etc/apache2/sites-available/myfamilybank.it-le-ssl.conf`),
   **dopo** le regole `/api` e prima di servire i file statici:
   ```apache
   ProxyPass /livekit ws://127.0.0.1:7880/
   ProxyPassReverse /livekit ws://127.0.0.1:7880/
   ```
   `apache2ctl configtest && apache2ctl graceful`.
   Il path `/livekit` è volutamente ristretto: le APK e il sito restano
   serviti da `DocumentRoot /var/www/myfamilybank` senza interferenze.
   Nessun nuovo record DNS: si usa lo stesso hostname `www.myfamilybank.it`
   e il certificato Let's Encrypt già presente.

6. **Verifiche infrastrutturali**:
   ```bash
   docker compose ps                       # livekit + redis healthy
   curl -s http://127.0.0.1:7880/          # OK
   curl -sk https://www.myfamilybank.it/api/health
   curl -skI https://www.myfamilybank.it/MyFamilyBank-user-release.apk
   # WSS con token emesso dal backend -> primo frame protobuf JoinResponse
   ```

   Il backend è gestito da `systemd` (`myfamilybank.service`, `Restart=always`,
   `EnvironmentFile=backend/.env`) e i contenitori LiveKit da Compose
   (`restart: unless-stopped`). Dopo qualsiasi modifica a `backend/.env` usare
   **sempre** `systemctl restart myfamilybank.service`: avviare uvicorn a mano
   creerebbe un processo in conflitto con il riavvio automatico di systemd.

## Android

- `app/build.gradle`: `io.livekit:livekit-android:2.32.0` +
  `io.github.webrtc-sdk:android:114.5735.10` (fallback). L'SDK LiveKit usa
  `io.github.webrtc-sdk:android-prefixed` (package `livekit.org.webrtc`),
  quindi coesiste senza conflitti di classi con `org.webrtc`.
- `settings.gradle`: repository JitPack per `audioswitch`.
- `LiveKitMediaSession.kt`: connessione, pubblicazione tracce, mute/camera,
  eventi di riconnessione (`Reconnecting`/`Reconnected`), errori e logging in
  `AppLog` (visualizzabile in `AppLogActivity`).
  Verifica della pubblicazione audio: `setMicrophoneEnabled(true)` restituisce
  `Boolean` e viene controllato insieme alla presenza di una
  `LocalTrackPublication` di tipo `AUDIO`; se la pubblicazione non è confermata
  la sessione viene chiusa con errore esplicito. Stessa verifica su
  `updateAudioMuted`. La room restituita da `/media/token` (`mfb-{family_id}-{call_id}`)
  viene confrontata con `room.name` per confermare che Admin e Figlio entrino
  nella stessa room. Gli eventi `TrackPublished`, `TrackUnpublished`,
  `LocalTrackSubscribed`, `TrackSubscribed`, `TrackUnsubscribed`,
  `TrackPublicationFailed`, `TrackSubscriptionFailed`, `ParticipantConnected`
  e `ParticipantDisconnected` loggano room, identità, sid, kind e sorgente.
- `CallSessionActivity.kt` / `CallForegroundService.kt`: leggono
  `media_engine` e `livekit_url` da `/calls/config` e instradano verso
  LiveKit o `CallMediaSession` (WebRTC). Nessun nuovo permesso Android
  sensibile, nessuna chiamata/SMS automatica; posizione allegata solo se
  già condivisa e recente.
  `CallForegroundService` interrompe l'avvio (`stopSelf()` + `START_NOT_STICKY`)
  se `startForeground()` fallisce e non avvia alcuna sessione media;
  `CallSessionActivity` non avvia la sessione dal lato activity quando il
  foreground service è richiesto, evitando corse e avvii duplicati.
  Per l'ascolto ambientale l'admin resta solo sottoscrittore
  (`canPublish=false`) senza avviare il foreground service.

### Chiavi di log per l'audio ambientale (`AppLog`, tag `LIVEKIT`)

- `token ricevuto: callId=... kind=... expectedRoom=mfb-<family>-<call>` — conferma
  che backend e client puntano alla stessa room deterministica.
- `connesso alla room ... (attesa=..., local=..., remote=[...])` e
  `partecipante connesso: ... room=...` — verificano la presenza di
  `admin:<id>` e `child:<id>` nella stessa room.
- `setMicrophoneEnabled(true)=true audioPub=.../AUDIO ... confermata=true` sul
  dispositivo User — conferma la pubblicazione della traccia audio.
- `TrackPublished: ... kind=AUDIO source=MICROPHONE` (lato User) e
  `TrackSubscribed: ... kind=AUDIO source=MICROPHONE` + `traccia audio remota ricevuta`
  (lato Admin) — confermano il flusso audio end-to-end.
- `FGS startForeground negato` / `FGS avvio fallito` / `start FGS fallito` —
  indicano un blocco del servizio in primo piano che impedisce l'avvio media.

## Test eseguiti

- `cd backend && python3 -m pytest -q` → **82 passed**.
- `python3 -m py_compile backend/app.py` → OK.
- `./gradlew :app:testUserDebugUnitTest :app:testAdminDebugUnitTest --no-daemon` → **BUILD SUCCESSFUL** (5 test per flavor).
- `./build.sh --apk-only` → build Debug e Release firmati di entrambe le app
  (`MyFamilyBank-user-debug.apk`, `MyFamilyBank-admin-debug.apk`,
  `MyFamilyBank-user-release.apk`, `MyFamilyBank-admin-release.apk`,
  v2 signature verificata), copiati in `/var/www/myfamilybank` e `dist/`.
- WSS reale `wss://www.myfamilybank.it/livekit/rtc?access_token=...` con token
  emesso dal backend → `JoinResponse` protobuf ricevuto; `DeleteRoom` via
  Twirp verificato.

## Test da eseguire sui dispositivi (non automatizzabili dal VPS)

Installare i nuovi APK Admin e User su due dispositivi reali e verificare:
1. audio, video e ascolto ambientale con consenso esplicito (Wi-Fi e rete mobile);
2. mute/camera, notifica foreground, indicatore microfono;
3. interruzione da entrambi i lati e revoca del consenso;
4. riconnessione (passaggio Wi-Fi ↔ 4G/5G) e messaggi in `AppLog`;
5. rollback `MEDIA_ENGINE=webrtc` + riavvio backend, senza reinstallare gli APK.

Per l'audio ambientale, avviare una sessione con entrambi i dispositivi online e
confrontare `AppLog` dei due lati e `docker compose logs livekit`:
- Admin e User devono mostrare lo stesso `expectedRoom` / `room` (`mfb-<family>-<call>`)
  e vedere entrambi `admin:<id>` e `child:<id>` in `partecipanti=[...]`;
- sul dispositivo User: `setMicrophoneEnabled(true)=true ... confermata=true` e
  `TrackPublished ... kind=AUDIO source=MICROPHONE`;
- sul dispositivo Admin: `TrackSubscribed ... kind=AUDIO` e
  `traccia audio remota ricevuta da child:<id>`;
- se la traccia non arriva, verificare in `docker compose logs livekit` gli
  `ICE candidate pair stats`: errori `state: failed` verso l'IP pubblico del
  server indicano blocco UDP/NAT o hairpin sulla rete del telefono, non un
  difetto di pubblicazione della traccia.

## Backup e rollback

### Rollback immediato del motore (senza ricompilare le app)
In `backend/.env`:
```ini
MEDIA_ENGINE=webrtc
```
Riavviare il backend con `systemctl restart myfamilybank.service`.
`/calls/config` restituisce `media_engine=webrtc` e
`livekit_url=null`; le app usano `CallMediaSession` (WebRTC + coturn esistente)
senza aggiornamenti APK. I contenitori LiveKit possono restare fermi:
```bash
cd /opt/myfamilybank/livekit && docker compose down
```

### Ripristino completo pre-LiveKit
```bash
cd /opt/myfamilybank/livekit && docker compose down
# ripristinare da /root/backups/myfamilybank-prelivekit-20261223-234253:
#   repo-HEAD.tar.gz, db-myfamilybank.sql.gz, backend.env,
#   Apache conf, turnserver.conf, APK, certificati, UFW
ufw delete allow 50000:50100/udp
apache2ctl configtest && apache2ctl graceful
```

## Note operative

- **DNS**: gli errori `EAI_NODATA / Unable to resolve host` osservati su alcuni
  dispositivi avvengono nel resolver del telefono/ISP **prima** del contatto
  con il VPS e colpiscono anche chat/WS, non solo LiveKit. Non eliminabili
  al 100% lato server; mitigazioni: unico hostname (`www.myfamilybank.it`),
  monitoraggio DNS/health, eventuale DNS pubblico ridondante sul dispositivo.
- **Avvio figlio senza FCM**: se il token FCM del figlio non è registrato
  (`device_tokens` senza `user_id` del figlio / `POST /devices/register` 422),
  la notifica push non arriva e il figlio non apre `CallSessionActivity`.
  `CallForegroundService.syncAmbientChild` (chiamato da `BaseNavActivity` e
  `DeviceStatusActivity`) verifica `GET /calls` e avvia automaticamente il
  servizio in primo piano per una sessione `ambient` già `accepted` dal
  consenso, con notifica visibile e interruzione sempre disponibile; si ferma
  quando la sessione non è più attiva. Log: `CALL: syncAmbientChild`.
- **Dimensione APK**: ~100 MB (da ~46 MB) perché per il rollback sono
  incluse entrambe le librerie native WebRTC (`libjingle_peerconnection_so.so`
  e `liblkjingle_peerconnection_so.so`) più `liblivekit_ffi.so`, per 4 ABI.
- **Segreti**: `infra/livekit/.env`, `backend/.env`, chiavi e certificati
  sono esclusi da Git tramite `.gitignore`; nel repo sono presenti solo
  `.env.example` e configurazioni senza credenziali.
