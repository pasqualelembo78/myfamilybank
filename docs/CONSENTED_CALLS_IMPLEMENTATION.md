# Verifiche live con consenso esplicito

Questa branch implementa richieste audio/video WebRTC tra Admin e figlio senza ascolto nascosto, senza attivazione remota silenziosa e senza registrazione dei contenuti.

## Stato del repository

Il progetto usa un unico modulo Android Kotlin con product flavors `user` e `admin`, package `com.intelligame.bank` e `com.intelligame.bank.admin`. Il backend è FastAPI + SQLAlchemy con JWT, famiglie, figli, notifiche e token dispositivo.

## Regole di consenso

- L'Admin può solo inviare una richiesta: non può aprire microfono o videocamera del figlio.
- Il figlio vede richiedente, motivo, sensori richiesti e pulsanti `ACCETTA`/`RIFIUTA` in `Il mio dispositivo` o in `Richieste verifica`.
- Microfono/camera e foreground service partono solo dopo il consenso esplicito dell'utente e la concessione dei permessi Android.
- Il figlio può rifiutare o chiudere in qualunque momento; l'Admin può annullare o chiudere.
- La chiamata ha un limite massimo (default 5 minuti, massimo 15 lato backend), con scadenza della richiesta dopo 2 minuti.
- Viene mostrato un indicatore persistente nella notifica foreground e nel testo della schermata.
- Il backend registra audit degli eventi ma non salva audio/video.
- Offer/answer non sono riutilizzabili; i segnali sono autorizzati solo per sessioni `accepted`.

## Backend

Endpoint nuovi in `backend/app.py`:

- `GET /calls/config`: configurazione ICE, `consent_required=true`, `recording=false`.
- `POST /calls/request`: Admin crea richiesta `audio|video`, `max_minutes`, `reason`.
- `GET /calls`, `GET /calls/{id}`: elenco/dettaglio con filtro `status`.
- `POST /calls/{id}/respond`: `accept|reject` solo figlio, `cancel` solo Admin, `end` per entrambi.
- `POST /calls/{id}/signal`: segnali WebRTC `offer|answer|ice|hangup|ready` solo con chiamata `accepted`.
- `GET /calls/{id}/signals?after_id=...`: polling segnali.

Le sessioni accettate scadono dopo `max_seconds + 60`. Ogni endpoint verifica JWT, famiglia, ruolo e partecipante effettivo.

Le attività supportano `verification` con valori: `nessuna`, `foto_facoltativa`, `foto_obbligatoria`, `videochiamata`, `manuale`. La modalità `videochiamata` fa segnare il completamento al figlio e lascia all'Admin la richiesta live; il credito resta subordinato all'approvazione esistente.

## Android

Flussi principali:

- Admin: `Controllo parentale` → seleziona figlio → richiesta Audio/Video → sessione.
- Figlio: `Il mio dispositivo` → richiesta in arrivo → `ACCETTA` o `RIFIUTA` → sessione.
- `CallRequestActivity`: storico e gestione richieste.
- `CallSessionActivity`: WebRTC (peer connection, ICE, offer/answer), permessi runtime, timer e chiusura.
- `CallForegroundService`: notifica ongoing con indicatore di sessione attiva.
- Dipendenza WebRTC: `io.github.webrtc-sdk:android:114.5735.10`.

La build release usa HTTPS-only (`usesCleartextTraffic=false`) e il backend resta su localhost dietro Apache.

## Configurazione produzione

- `JWT_SECRET` deve essere presente e sicuro; il backend fa fail closed senza un valore valido.
- TURN è servito da Coturn su `mail.mevacoin.com`: porte `3478/tcp+udp`, `5349/tcp` (TLS), relay `49152-49252/tcp+udp`; il firewall è limitato a IP pubblico, porte TURN e porta 22.
- Il backend genera credenziali TURN temporanee con HMAC-SHA1 e `TURN_TTL_SECONDS` (default 3600). Il secret è in `/etc/myfamilybank/turn_secret`, fuori dal repository; `TURN_SECRET_FILE` punta a quel file.
- `STUN_URLS` e `TURN_URLS` in `backend/.env` sono restituiti da `GET /calls/config`; `/etc/turnserver.conf` usa `use-auth-secret`, `static-auth-secret`, realm `mail.mevacoin.com` e certificati Let's Encrypt.
- Il rinnovo TLS copia i certificati in `/etc/coturn/certs` tramite `/etc/letsencrypt/renewal-hooks/deploy/myfamilybank-coturn.sh` e ricarica Coturn.
- Firebase Cloud Messaging è integrato con `firebase-messaging`, `MfbFirebaseMessagingService`, registro token e notifiche con dati `kind`, `call_id`, `call_type`, `call_status`. Il polling in app resta il fallback.
- Per attivare FCM: sostituire i file `app/src/user/google-services.json` e `app/src/admin/google-services.json` generati dai placeholder con la configurazione reale dei due package, impostare `FCM_ENABLED=true` nella build e configurare `FCM_PROJECT_ID` e `FCM_SERVICE_ACCOUNT_JSON` (oppure `FCM_SERVER_KEY` solo come fallback legacy) in `backend/.env`.
- I file `google-services.json` reali e il service account Firebase non devono essere committati; i placeholder sono in `google-services.example.json` per flavor e vengono copiati automaticamente se i file reali mancano.
- Il backend invia notifiche HTTP v1 con service account JWT RS256 quando `FCM_SERVICE_ACCOUNT_JSON` è un percorso valido; senza credenziali FCM le notifiche non vengono inviate e il polling resta attivo.
- Non esporre porte di segnalazione o TURN senza autenticazione.

## Verifica

Verificato in questa branch:

- `python3 -m py_compile backend/app.py`
- `python3 -m pytest backend/tests -q`: 4 test superati (approvazione attività su tutte le modalità con singolo credito, flusso chiamata con consenso/ruoli/segnali/chiusura, rifiuto/annullamento e credenziali TURN temporanee, payload FCM).
- `./gradlew assembleUserDebug assembleAdminDebug --stacktrace`
- `./build.sh --backend-only --restart`
- `./build.sh --apk-only` con APK firmati e verificati per entrambe le varianti.
- Smoke test API con DB temporaneo: `config`, richiesta, ruoli, accettazione, segnali e chiusura.
- Coturn attivo e raggiungibile su `3478/tcp+udp` e `5349/tcp`, certificato TLS valido per `mail.mevacoin.com`, test client con credenziali temporanee riuscito.
- `GET /calls/config` restituisce TURN URLs e username temporaneo con scadenza futura.

Da verificare prima del rilascio operativo:

- Credenziali FCM reali per admin e figlio, abilitazione `FCM_ENABLED=true` e test push su dispositivo con schermo spento.
- Test end-to-end su due dispositivi Android reali, Wi-Fi e mobile, rifiuto, scadenza, revoca permessi, disconnessione, terminazione da entrambi i lati e isolamento tra famiglie.

Nessuna registrazione, attivazione invisibile o riattivazione automatica è prevista.
