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
- Per chiamate affidabili dietro NAT configurare TURN con credenziali temporanee; senza TURN il client usa solo STUN di fallback.
- Per notifiche push FCM servono `google-services.json` per le due varianti e `FCM_SERVER_KEY`; senza credenziali le richieste sono visibili solo tramite polling in app.
- Non esporre porte di segnalazione o TURN senza autenticazione.

## Verifica

Verificato in questa branch:

- `python3 -m py_compile backend/app.py`
- `./build.sh --backend-only --restart`
- `./build.sh --apk-only` con APK firmati e verificati per entrambe le varianti.
- Smoke test API con DB temporaneo: `config`, richiesta, ruoli, accettazione, segnali e chiusura.

Da verificare prima del rilascio operativo:

- Test end-to-end su due dispositivi Android reali, Wi-Fi e mobile, rifiuto, scadenza, revoca permessi, disconnessione, terminazione da entrambi i lati e isolamento tra famiglie.
- Configurazione TURN e, se richiesta, migrazione FCM a HTTP v1.

Nessuna registrazione, attivazione invisibile o riattivazione automatica è prevista.
