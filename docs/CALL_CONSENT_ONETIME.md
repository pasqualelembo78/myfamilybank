# Consenso audio/video una sola volta (User)

Modifica richiesta: non chiedere la conferma a ogni verifica audio/video. Il consenso viene dato **una sola volta sul dispositivo User**, preferibilmente al primo accesso/installazione, ed è sempre revocabile.

## Comportamento

### App User
- Al primo avvio dopo login (o dopo reinstallazione) Melissa vede `CallConsentActivity`: sceglie separatamente chiamate audio, ascolto ambientale e verifiche video, quindi conferma una volta. Android chiede `RECORD_AUDIO` sempre, `CAMERA` solo se è stato selezionato video, e `POST_NOTIFICATIONS` su Android 13+ (se negato, le sessioni restano visibili nell'app).
- I tre consensi e lo stato dei permessi vengono inviati a `PATCH /calls/consent`.
- Nelle schermate successive non compare più il pulsante `ACCETTA`: la chiamata si apre direttamente in `CallSessionActivity` con indicatore visibile e pulsante `Chiudi / Termina`.
- `Il mio dispositivo` mostra lo stato del consenso, i permessi effettivi e permite la revoca in qualsiasi momento.
- Se Android revoca i permessi, l'app aggiorna il backend (`permissions_granted=false`) e le richieste tornano a richiedere conferma.

### App Admin
- Le richieste audio, video e ambientali coperte dal consenso attivo arrivano già come `accepted`: il genitore apre la sessione senza attendere una nuova accettazione per sessione.
- Se il consenso non è stato dato o è stato revocato, resta il flusso originale con richiesta `pending` e ACCETTA/RIFIUTA sul dispositivo User.

### Backend
- Tabella `call_consents` unica per child; migrazione additiva della colonna `ambient`, predefinita a `false` per non estendere il vecchio consenso audio.
- `GET /calls/consent` — lettura per genitore o figlio della propria famiglia.
- `PATCH /calls/consent` — solo il figlio può dare/revocare il consenso; include `permissions_granted` comunicato dall'app dopo il grant Android.
- `POST /calls/request` — se `enabled && permissions_granted` e il tipo richiesto è consentito (audio, ambient e video richiedono ciascuno il proprio consenso esplicito), crea la sessione già `accepted` con `accepted_at`/`consent_at`, notifica l'User con `call_status=accepted` e l'Admin con "Verifica avviata". Se il tipo non è consentito resta `pending`.
- `GET /calls/config` mantiene `consent_required=true` e aggiunge `consent_mode=one_time`, `one_time_consent_active`.

FCM e notifica in-app usano il sistema esistente; il tap sulla notifica apre direttamente la sessione.

## Test
- `python -m pytest backend/tests -q` → **11 passed** (aggiunti `test_call_consent.py`: auto-accettazione, revoca, consenso specifico per audio/video, permessi Android non concessi, isolamento famiglie, divieto per admin di dare il consenso).
- `assembleUserDebug`, `assembleAdminDebug`, `assembleUserRelease`, `assembleAdminRelease` → **BUILD SUCCESSFUL**.

## Limiti
- La conferma una sola volta resta una scelta esplicita dell'utente: se revoca, il flusso torna a quello con ACCETTA per chiamata. Il microfono e la fotocamera non vengono attivati in background senza una sessione visibile; Android mantiene i propri indicatori e vincoli sui servizi in primo piano.
- La richiesta dei permessi Android è gestita dal sistema operativo e può variare in base alla versione/Android e alle policy del dispositivo.
- WebRTC, indicatori di microfono/camera, registrazione (assente) e pulsante di interruzione restano invariati.
