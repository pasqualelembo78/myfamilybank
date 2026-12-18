# MyFamilyBank — GPS e tracciamento degli spostamenti

Implementazione sul ramo `feature/consented-webrtc-calls`. Nessuna modifica a `main`, Huntix, WebRTC, paghette/attività/approvazioni.

## 1. Architettura

### Backend (`backend/app.py`)
- Modelli additivi: `LocationPing` (campi GPS estesi), `SafeZone`, `GeofenceState`, `GeofenceEvent`, `LocationSharingState`.
- Migrazioni non distruttive in `_migrate()`: nuove colonne e indici (`IF NOT EXISTS`), nessuna cancellazione di dati esistenti.
- API protette dal JWT esistente e sempre filtrate per `family_id`:
  - `POST /locations` (rilevamento; dedupe <25 m / 3 min; coda offline)
  - `POST /location/sharing`, `GET /location/state`
  - `GET /location/latest/{child_id}` (stato fresco/non fresco, GPS, condivisione, dispositivo)
  - `GET /location/history/{child_id}?date=AAAA-MM-GG` (punti, tratte, distanza, soste solo se sufficienti)
  - `GET/POST/PATCH/DELETE /admin/zones...` (zone sicure)
  - `GET /location/events/{child_id}` (ingressi/uscite)
  - `GET/PATCH /location/retention` (conservazione configurabile 1-365 giorni)
- Geofencing lato server: due conferme consecutive, tolleranza legata alla precisione GPS, cooldown di 15 minuti per evento uguale; notifiche tramite `notify()` (FCM + riserva in-app) con data/ora.
- Alert automatici una sola volta per finestra di 12 ore: posizione non aggiornata, condivisione sospesa, dispositivo non raggiungibile.

### App User
- `LocationSharingActivity`: interruttore esplicito, permessi, stato del servizio, cosa viene condiviso, zone, cronologia personale.
- `LocationTrackingService`: **foreground service dichiarato** con `foregroundServiceType="location"` e notifica permanente informativa. Usa `FusedLocationProviderClient`: 10 min a riposo, 30 sec per 5 minuti quando viene rilevato uno spostamento ≥50 m; distanza minima 25 m.
- `LocationStore`: coda offline (max 300 elementi, inviata quando torna la rete) e ultimo fix locale.
- `LocationBootReceiver`: riavvio dopo BOOT_COMPLETED solo se il consenso è ancora attivo e i permessi sono presenti.
- `LocationHistoryActivity`: cronologia in sola lettura con mappa e selettore data.

### App Admin
- `LocationTrackingActivity`: raggiungibile con un tap da **Controllo parentale → Posizione e spostamenti**. Schede: Mappa, Posizione, Cronologia, Zone, Notifiche, Impostazioni.
- Mappa Leaflet/OpenStreetMap: marcatori reali, linee di percorso, cerchi delle zone; nessuna posizione vecchia mostrata come attuale (`fresh` ≤15 min).
- `ParentalControlActivity` e `DeviceStatusActivity` collegati alle nuove schermate; `FcmHelper` indirizza le notifiche GPS alle schermate corrette. Nelle zone è possibile posizionare il centro toccando la mappa.

## 2. Permessi Android necessari
- `ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION`
- `ACCESS_BACKGROUND_LOCATION` (Android 10+; richiesta solo tramite impostazioni di sistema, mai automaticamente)
- `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_LOCATION`
- `POST_NOTIFICATIONS` (Android 13+)
- `RECEIVE_BOOT_COMPLETED`
- `INTERNET`, `ACCESS_NETWORK_STATE` (già presenti)

## 3. Configurazioni esterne
- Backend HTTPS raggiungibile dall'app (`SessionManager.baseUrl`, reverse proxy esistente).
- `Google Play Services` installati sul dispositivo User per FusedLocationProvider.
- FCM: service account/project id già presenti nel backend; se non configurato resta attiva la notifica in-app (`/notifications`).
- Mappa: Leaflet + tile OpenStreetMap via HTTPS (nessuna API key, nessun dato inviato a servizi pubblicitari).

## 4. Test

### Automatici (eseguiti)
- `backend/tests/test_gps.py` + suite esistente: **8 passed** (`python -m pytest backend/tests -q`).
  - ping, dedupe, latest/history, isolamento tra famiglie, geofence enter/exit senza duplicati, coda offline, conservazione.
- Build Gradle: `assembleUserDebug`, `assembleAdminDebug`, `assembleUserRelease`, `assembleAdminRelease` — **BUILD SUCCESSFUL** per admin e user.

### Richiedono dispositivo fisico (non dichiarati verificati)
- Fix GPS reale in background, precisione e consumo batteria.
- Notifiche FCM geografiche end-to-end su dispositivo.
- Riavvio del servizio dopo reboot e dopo il ripristino della rete.
- Comportamento di `ACCESS_BACKGROUND_LOCATION` sulle diverse versioni Android.

## 5. Limitazioni
- Indirizzi/luoghi non vengono inventati: la mappa mostra coordinate e, quando disponibili, i nomi delle zone create dal genitore.
- Le soste sono dedotte solo da ≥3 rilevamenti ravvicinati; nessun luogo viene etichettato automaticamente.
- Le notifiche geografiche sono confermate a livello API/database; il comportamento reale FCM/foreground richiede test su dispositivo.
- La conservazione predefinita è 90 giorni; i record scaduti vengono eliminati a ogni scrittura di rilevamento o quando si modifica l'impostazione.
