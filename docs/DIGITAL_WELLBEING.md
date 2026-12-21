# Digital Wellbeing (Gestione del Tempo Digitale)

Sistema di monitoraggio e controllo dell'uso dello smartphone, integrato nella
sezione **Parental Control** (activity `ParentalControlActivity`) e nella
schermata del figlio (`DeviceStatusActivity`).

## Architettura

Il sistema è diviso in due parti che già convivono nel progetto:

- **Backend (FastAPI, `backend/app.py`)** — modelli, regole, endpoint e
  notifiche. I dati di utilizzo (`UsageStat`) e le regole esistenti
  (`DeviceRule`, `/admin/rules`) vengono riusati e integrati con:
  - limiti per singola app (`AppUsageLimit`);
  - fasce orarie / programmi con modalità `study`, `night`, `free`
    (`TimeBlock`) e relative eccezioni (`BlockException`);
  - blocchi remoti per app (`RemoteBlock`: block/unblock con scadenza opzionale);
  - blocchi temporanei del dispositivo (`DeviceBlock`) con eccezioni
    `essential`/`emergency` (`DeviceBlockException`);
  - superamento dei limiti (`UsageBreach`) con notifiche ai genitori e al figlio;
  - dashboard genitore (`/admin/wb/dashboard/{child_id}`).

Endpoint principali (tutto autenticato via Bearer JWT):

- `GET /wb/state?child_id=` — stato figlio: utilizzo totale, **tutte le app
  installate** (anche quelle senza dati di uso, con `minutes: 0`), limite e
  flag `blocked` per ogni app, `blocked_now`, programmi programmati,
  blocchi remoti, superazioni.
- `POST /wb/installed` — registra le app installate dal dispositivo figlio.
- `POST /usage` — il dispositivo figlio invia i dati di utilizzo (già esistente);
  a ogni report l'backend valuta i limiti e registra i superamenti.
- `GET /admin/wb/dashboard/{child_id}?days=7` — tempo totale giornaliero,
  classifica app, confronto giorni, storico superamenti.
- `GET/POST/PATCH/DELETE /admin/wb/app-limits[/{id}]` — limite giornaliero per app; `start_minute`/`end_minute` opzionali fissano la finestra oraria in cui il limite è attivo (fuori finestra il limite per app non entra in vigore).
- `GET/POST/PATCH/DELETE /admin/wb/time-blocks[/{id}][/{id}/exceptions]` — fasce orarie e eccezioni.
- `GET/POST/PATCH/DELETE /admin/wb/remote-blocks[/{id}]` — blocchi remoti per app.
- `GET/POST/PATCH/DELETE /admin/wb/device-blocks[/{id}][/{id}/exceptions]` — blocco temporaneo del dispositivo e funzioni essenziali/emergenza.

## Flusso di valutazione

1. Il dispositivo figlio (`UsageCollectorService`) raccoglie l'uso giornaliero
   con `UsageStatsManager.queryAndAggregateUsageStats` e invia i dati al backend.
2. Al report (`POST /usage`) l'backend calcola totale giornaliera e per app,
   con i limiti (`DeviceRule.daily_limit_minutes` per il totale, `AppUsageLimit`
   per ogni app; un limite per app con finestra opzionale è attivo solo dentro
   `[start_minute, end_minute)`).
3. Superamento del limite → record `UsageBreach` (una sola volta per giorno),
   blocco dell'app (per il limite per app) e notifica ai genitori e al figlio.
4. Avvicinamento al limite (>= 80%) → warning nella risposta `/wb/state`.
5. Fasce orarie attive → tutte le app non escluse sono "bloccate"
   (`blocked_now`); le eccezioni della fascia bloccata sono escluse.
6. Blocco temporaneo del dispositivo → tutto bloccato salvo le eccezioni
   `essential`/`emergency`.

## UI

- **Genitore**: `DigitalWellbeingActivity` (aperta da "Controllo parentale")
  con monitoraggio (totale oggi, top app, confronto giorni, storico superamenti),
  limiti per app, creazione/modifica delle fasce orarie (studio/notte/tempo
  libero), eccezioni, blocchi remoti per app (blocca/sblocca) e blocco
  temporaneo del dispositivo.
- **Figlio**: `DeviceStatusActivity` mostra stato `/wb/state` (totale uso,
  top app, app bloccate, programmi programmati, superamenti).
- `ParentalControlActivity` espone il link alla dashboard genitore.
- L'elenco delle app installate viene inviato dal **dispositivo del figlio**
  (`UsageCollectorService` → `/wb/installed`).
- Il pulsante "Sincronizza app ora (merge)" nella dashboard invia l'elenco
  corrente (anche dallo stesso telefono del genitore); l'endpoint
  `/wb/installed/sync` è un **merge**: aggiunge solo le app non ancora
  presenti e non toglie quelle già registrate.

## Permessi e configurazione manuale richiesta

- `android.permission.PACKAGE_USAGE_STATS` è già dichiarata nel manifest
  (permission protetta, `tools:ignore="ProtectedPermissions"`).
  Su ogni dispositivo **è necessario concederla manualmente** (impostazioni di
  utilizzo dell'app, oppure `adb shell pm grant <pkg> android.permission.PACKAGE_USAGE_STATS`).
- L'accesso alle usage stats richiede anche l'utente di aver scelto l'app come
  "app di riferimento" nelle impostazioni di utilizzo; su Android 9+ il
  servizio può richiedere l'activation del permission.
- Android **non consente di bloccare arbitrary le app** tramite API pubbliche
  (senza device admin). Il sistema quindi:
  - non segnala più l'uso delle app bloccate (policy di enforcement lato
    raccolta);
  - espone lo stato dei blocchi al figlio;
  - per blocchi OS reali (disabilitare un'app) sarebbe necessario abilitare
    la modalità device admin su entrambi i dispositivi (fuori dallo scope).
- Notifiche push ai dispositivi: token FCM registrati con `/devices/register`
  (già gestito da `FcmHelper`); le notifiche di superamento limite vengono
  create lato backend e inviate ai token registrati.

## Test

`backend/tests/test_wellbeing.py` copre limiti per app, limite totale,
fasce orarie con eccezioni, blocchi remoti, blocco dispositivo e app installate.
Rieseguire con: `cd backend && python3 -m pytest tests -q`.
