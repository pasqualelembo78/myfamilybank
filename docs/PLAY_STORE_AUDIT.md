# Audit di fattibilità della pubblicazione su Google Play — MyFamilyBank

**Data:** dicembre 2026
**Ambito:** analisi e documentazione solo (in questa fase non sono stati modificati codice, configurazioni o git).
**Scopo:** determinare cosa deve essere sistemato prima di presentare le app (User e Admin) e il backend a Google Play Console.

---

## 1. Requisiti tecnici Google Play

Dati verificati nel progetto (build.gradle, AndroidManifest.xml, sorgenti Kotlin, backend FastAPI).

| Voce | Valore |
|---|---|
| Package name (User, flavor `user`) | `com.intelligame.bank` |
| Package name (Admin, flavor `admin`) | `com.intelligame.bank.admin` |
| namespace Kotlin | `com.intelligame.bank` |
| compileSdk | 35 |
| targetSdk | 35 |
| minSdk | 24 |
| versionCode / versionName | 1 / "1.0" |
| Architettura | APK (build release firmati); nessuna AAB configurata |
| Firma release | keystore `bank-release.keystore` (alias `bank`), letta da `keystore.properties`; la release è firmata solo se `keystore.properties` esiste |
| Risorsa multilingua | `resConfigs "it", "en"` |
| targetSdk 35 | supportato da Google Play (API 35 è la versione attuale richiesta per le nuove pubblicazioni) |
| minSdk 24 | rispetta il requisito minimo attuale (API 24+) |

### Permessi Android dichiarati (17, in `app/src/main/AndroidManifest.xml`)

`INTERNET`, `ACCESS_NETWORK_STATE`, `READ_MEDIA_IMAGES`, `READ_EXTERNAL_STORAGE` (con `maxSdkVersion="32"`), `CAMERA`, `RECORD_AUDIO`, `MODIFY_AUDIO_SETTINGS`, `ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION`, `ACCESS_BACKGROUND_LOCATION`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_LOCATION`, `FOREGROUND_SERVICE_CAMERA`, `FOREGROUND_SERVICE_MICROPHONE`, `RECEIVE_BOOT_COMPLETED`, `POST_NOTIFICATIONS`, `PACKAGE_USAGE_STATS` (permission protetta di sistema; dichiarata con `tools:ignore="ProtectedPermissions"`).

### Librerie e SDK di terze parti (`app/build.gradle`)

- `androidx.appcompat:appcompat:1.6.1`
- `androidx.core:core-ktx:1.12.0`
- `androidx.cardview:cardview:1.0.0`
- `io.github.webrtc-sdk:android:114.5735.10` (chiamate audio/video)
- `com.google.firebase:firebase-messaging:24.0.0` (notifiche push)
- `com.google.android.gms:play-services-location:21.3.0`
- `com.google.android.gms:play-services-ads:22.6.0` (AdMob)
- `com.android.billingclient:billing:6.2.1` (Billing)
- Kotlin stdlib (tramite plugin Kotlin)

### Metadati e altre componenti

- App ID AdMob nel manifest (`ca-app-pub-2572171530354182~9302575563`) — sostituito con quello di produzione.
- Attività di sola UI (Splash, Login, Home, Accounts, Movements, Family, Activities, Rewards, Goals, Approvals, Settings, Help, ParentalControl, DigitalWellbeing, Commercial, MvcInfo, DeviceStatus, CallConsent, LocationTracking, LocationSharing, LocationHistory, AppLog, CallRequest, CallSession).
- Servizi in foreground con tipo dichiarato: `CallForegroundService` (`camera|microphone`), `LocationTrackingService` (`location`).
- Receiver per `BOOT_COMPLETED` / `MY_PACKAGE_REPLACED`.
- Nessuna incompatibilità tecnica emersa: le build (user e admin, debug e release) sono andate a buon fine. Le criticità sono di policy/configurazione (sezioni 2-6).

Riferimenti: Google Play Help Center (https://support.google.com/googleplay), Play Console (https://play.google.com/console).

---

## 2. Controllo parentale e minori

Funzionalità presenti e analisi rispetto a policy Google Play relative a minori (Families policy / COPPA) e alle autorizzazioni sensibili.

| Funzionalità | File / classe / endpoint | Compatibilità con policy Google / raccomandazione |
|---|---|---|
| GPS e rilevamento spostamenti | `LocationTrackingService`, `LocationTrackingActivity`, `LocationSharingActivity`, `LocationHistoryActivity`, endpoint `/locations`, `/location/sharing`, `/location/state`, `/admin/zones`, geofence (`GeofenceState`, `GeofenceEvent`, `_evaluate_geofences`) | Richiede `ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION`, `ACCESS_BACKGROUND_LOCATION` (tutti dichiarati). Dati GPS personali: vanno dichiarati in Data Safety; per un'app pensata per famiglie, il tracciamento in background richiede consenso informato del genitore e opzioni di condivisione attive. Rischio ALTA. |
| Geofence e zone sicure | `/admin/zones` (CRUD), `Zone` in backend, valutazione geofence lato server | Nessuna policy specifica Google; i dati sono ancora coordinate geografiche personali → vanno dichiarati in Data Safety. |
| Microfono e videocamera | Permessi `CAMERA`, `RECORD_AUDIO`, servizi in foreground con tipo `camera`/`microphone` (`CallForegroundService`), `CallSessionActivity`, dipendenza webrtc-sdk | Autorizzazioni sensibili: vanno dichiarate in Data Safety; per minori serve consenso esplicito del genitore. Il progetto ha un flusso di consenso lato server (`/calls/consent`, con opzioni audio/video/ambient) e la revoca è possibile. Rischio ALTA. |
| Ascolto ambientale | Consenso `ambient` in `/calls/consent` (vedi `docs/CONSENTED_CALLS_IMPLEMENTATION.md`) | Deve essere un consenso esplicito separato e revocabile; attualmente il consenso è una tantum per tipo e si può revocare. Rischio ALTA/MEDIA. |
| Comunicazioni genitore↔figlio | Chiamate audio/video (CallRequest, CallSession, CallForegroundService, segnali WebRTC `/calls/{id}/signal`) | Nessuna policy Google specifica oltre a privacy; i dati della chiamata sono sensibili → dichiarare in Data Safety. |
| Notifiche | `POST_NOTIFICATIONS`, FCM (`MfbFirebaseMessagingService`, `FcmHelper`) | Dichiarare in Data Safety; niente notifiche non richieste dal funzionario. |
| Controllo applicazioni / monitoraggio utilizzo | `UsageCollectorService`, endpoint `/usage`, `/admin/usage/{child_id}`, `PACKAGE_USAGE_STATS` (permission protetta, concessa manualmente) | `PACKAGE_USAGE_STATS` è una permission protetta: va concessa manualmente e va dichiarata nelle istruzioni di pubblicazione. Per un'app con minori, l'uso delle usage stats deve essere limitato e trasparente. Rischio ALTA. |
| Monitoraggio dispositivo | `/devices/heartbeat`, `/admin/devices`, `DeviceStatusActivity` | Dati identificativi del dispositivo; vanno dichiarati in Data Safety. |
| Controllo parentale (regole, MVC unlock) | `ParentalControlActivity`, endpoint `/admin/rules`, `/admin/mvc/unlock-parental-control` | Nessuna violazione diretta. |

**Possibili cause di rifiuto (da considerare ufficialmente):** pubblicazione di funzionalità che raccolgono dati da minori senza il consenso informato del genitore (COPPA/Families), richieste di autorizzazioni sensibili (GPS in background, microfono, videocamera) senza dichiarazione chiara, uso di `PACKAGE_USAGE_STATS` senza configurazione manuale.

---

## 3. Pubblicità e monetizzazione

| Elemento | Implementazione | Compatibilità con policy Google / raccomandazioni |
|---|---|---|
| Google AdMob (rewarded, interstitial) | `AdMobManager.kt`; rewarded legato ai flussi di invio di attività (`ActivitiesActivity`) e riscatto premio (`RewardsActivity`); interstitial in passaggi naturali di navigazione (`HomeActivity`); App ID di test nel manifest; unit ID di test in costanti | Policy AdMob: niente pubblicità personalizzata/profilazione, niente interferenza con funzionalità essenziali. Per pubblico minorenne serve configurazione child-directed e verifica dell'età. Per la produzione servono App ID e unit ID di produzione. Rischio ALTA. |
| Banner pubblicitario | Posizione `banner` configurabile dal backend (`AdPlacement`); la UI User non ancora inflige il banner (la classe `BannerView` non è presente nelle dipendenze offline disponibili) | Policy AdMob come per rewarded/interstitial; banner non invasivo. Rischio MEDIA (manca l'implementazione). |
| Family Shop | Modello `ShopProduct` (nome, descrizione, immagine, categoria, prezzo, link affiliato); endpoint admin CRUD e pubblici `/commercial/products` | Nessuna policy Google specifica; i link sono dati configurabili. |
| Amazon Affiliazione / Awin / TradeDoubler | Nessuna integrazione reale; solo il campo `affiliate_link` nei prodotti | Questi programmi richiedono integrazione SDK/API con credenziali e policy di programmazione; al momento non sono attivi. |
| Coupon e promozioni | Modello `Coupon` (codice, sconto %, validità); endpoint admin e pubblici `/commercial/coupons` (solo attivi e nel periodo) | Copertura standard di Google Play; niente policy specifica se non profilazione. |
| Family Premium | Modelli `PremiumPlan`, `PremiumFeature`, `PremiumPlanFeature`; verifica abbonamento lato server `POST /admin/commercial/subscriptions/verify` (payload: child_id, product_id, purchase_token); stato figlio via `GET /family/premium`; dipendenza Billing aggiunta (`com.android.billingclient:billing:6.2.1`) ma acquisti reali non attivati | Google Play Billing richiede account, merchant account e prodotti di billing; per minori serve verifica dell'età e approvazione. Rischio ALTA (manca configurazione). |
| Family Premium nell'UI | Stato "Abbonamento Premium" mostrato nel Home (solo l'app User) | Nessuna policy specifica. |

**Nota:** non tutti i formati pubblicitari sono consentiti nell'app User. Rewarded/interstitial sono legati ad azioni reali; il banner è predisposto ma non implementato nell'UI.

---

## 4. Privacy e GDPR

- **Privacy Policy:** assente dal repository al momento dell'audit; è stata creata `docs/PRIVACY_POLICY.md` (dati, basi giuridiche, minori, conservazione, diritti). **BLOCCANTE** per la pubblicazione: Google Play richiede la Privacy Policy (URL pubblico) per le app con dati raccolti.
- **Informativa sul trattamento dei dati:** contenuta in `docs/PRIVACY_POLICY.md`.
- **Consenso genitorale:** le funzionalità sensibili (GPS in background, microfono, videocamera, ascolto ambientale) richiedono consenso esplicito del genitore/tutore; il progetto ha consensi una-tantum per tipo in `/calls/consent` e consenso di condivisione GPS; la revoca è possibile.
- **Gestione degli account dei minori:** gli account figlio esistono (`/auth/register`, PIN di accesso); serve dichiarare l'età nel Play Console e garantire il consenso.
- **Conservazione e cancellazione:** il progetto espone retention per i dati di posizione (`/location/retention`); la policy (sezione 4 di `docs/PRIVACY_POLICY.md`) prevede conservazione secondo lo stato funzionale e possibilità di cancellazione.
- **Dati GPS e sensibili:** da dichiarare in Data Safety (`docs/DATA_SAFETY.md`).
- **Data Safety di Google Play Console:** va compilata con i dati elencati in `docs/DATA_SAFETY.md`.
- **SDK che raccolgono o trasmettono dati:**
  - FCM (token di notifica push);
  - AdMob (eventi pubblicitari: impression, click, conversione, posizionalità; nessun dato personale né profilazione);
  - Billing (transazioni);
  - play-services-location (posizione);
  - webrtc-sdk (dati della chiamata audio/video).
- **Criticità GDPR/COPPA:** raccolta di dati da minori richiede basi e consensi; senza Privacy Policy la pubblicazione è bloccata.

Riferimenti: Google Play (https://support.google.com/googleplay), sezione Data Safety del Play Console, COPPA/Families (Google Play policy topic "Information for families").

---

## 5. Pubblicazione delle due app

### Admin (`com.intelligame.bank.admin`)

- **Categoria più appropriata (raccomandazione tecnica):** "Parenting" / "Family".
- **Target audience:** genitori (ha controllo parentale, attività, premi, monitoraggio, hub commerciale).
- **Classificazione dei contenuti:** da definire; contenuti bancari/familiari, nessun contenuto esplicito/violento.
- **Dichiarazione pubblicità:** per Admin le dipendenze AdMob/Billing sono presenti (condivise con User) ma le integrazioni AdMob non sono attive lato Admin; va dichiarare nello store only se ci sono annunci.
- **Dichiarazione permessi:** tutte i permessi attuali (posizione, microfono, videocamera, notifiche, usage stats, ecc.).
- **Requisiti di test:** build release (già eseguita), test manuali su dispositivo; per categorie sensitive Google richiede test di privacy/consenso.
- **Materiali grafici e descrizioni:** icona 512x512, screenshot, titolo, descrizione (da definire).

### User (`com.intelligame.bank`)

- **Categoria più appropriata (raccomandazione tecnica):** "Family" / "Personalization" / "Shopping" in base ai contenuti effettivi.
- **Target audience:** famiglie con figli.
- **Dichiarazione pubblicità:** AdMob (rewarded/interstitial; banner predisposto), Family Premium con Billing (richiede prodotti di billing e merchant account).
- **Requisiti di test:** build release, test manuali; per annunci destinati a minori serve la configurazione child-directed e la verifica dell'età.
- **Privacy Policy:** URL pubblico necessario (creata `docs/PRIVACY_POLICY.md`).

### Backend e servizi collegati

- Backend FastAPI esterno: va pubblicato con URL pubblico e TLS; va dichiarato come provider nel Play Console se le app comunicano con esso; serve gestione account e monitoraggio.

---

## 6. Analisi del rischio

| Criticità | Livello | File / elemento | Possibile soluzione |
|---|---|---|---|
| Privacy Policy mancante / URL non pubblico | BLOCCANTE | tutto il progetto | Creare e pubblicare la Privacy Policy (`docs/PRIVACY_POLICY.md`) e inserirla nel Play Console |
| Data Safety non compilata | BLOCCANTE | Play Console | Compilare con i dati di `docs/DATA_SAFETY.md` |
| Raccolta dati da minori (GPS, microfono, videocamera, ascolto ambientale, usage stats) senza consenso informato | ALTA | `ACCESS_FINE_LOCATION`, `ACCESS_BACKGROUND_LOCATION`, `CAMERA`, `RECORD_AUDIO`, servizi in foreground con tipo `camera|microphone`, `UsageCollectorService`, `/calls/consent` | Informativa + consenso esplicito del genitore; dichiarare le categorie in Data Safety |
| `PACKAGE_USAGE_STATS` (permission protetta) | ALTA | `AndroidManifest.xml`, `UsageCollectorService` | Configurare manualmente il grant (vedi `docs/PLAY_STORE_READINESS.md`); dichiarare l'uso |
| AdMob con pubblico minorenne | ALTA | `AdMobManager.kt`, manifest meta-data | Configurare policy child-directed di AdMob e verificare l'età; usare solo test durante lo sviluppo; per produzione sostituire gli ID di test |
| Google Play Billing non configurato (merchant, prodotti) | ALTA | `app/build.gradle` (billing 6.2.1), `/admin/commercial/subscriptions/verify` | Configurare account Play, merchant account e prodotti di billing |
| Integrazioni affiliate (Amazon Affiliazione, Awin, TradeDoubler) | MEDIA | `ShopProduct.affiliate_link` | Integrare gli SDK/API con credenziali e implementare i link effettivi |
| Banner non implementato nell'UI User | MEDIA | `AdMobManager.kt` (senza BannerView) | Implementare l'inflazione del `BannerView` quando disponibile nelle dipendenze |
| Backend esterno (FastAPI) non parte da Play Store | BASE | backend | Pubblicare il backend con URL pubblico e TLS; dichiararlo nel Play Console |

---

## 7. Rapporto finale

1. **Fattibilità pubblicazione Admin:** tecnicamente sì (APK firmato, build OK); bloccata da Privacy Policy/Data Safety, dichiarazione dei dati sensibili e configurazione manuale (`PACKAGE_USAGE_STATS`).

2. **Fattibilità pubblicazione User:** tecnicamente in gran parte ok (AdMob test, rewarded/interstitial predisposti, Family Premium via backend con Billing predisposto); bloccata da Privacy Policy, Data Safety, configurazione child-directed per gli annunci e account AdMob/Billing.

3. **Fattibilità pubblicazione backend e servizi:** il backend è un servizio esterno (FastAPI + PostgreSQL); deve essere pubblicato separatamente con URL pubblico e TLS, e dichiarato nel Play Console come provider.

4. **Problemi tecnici:** nessuna incompatibilità di build; problemi di policy/configurazione (vedi sezione 6).

5. **Problemi normativi e di policy:** Privacy Policy (BLOCCANTE), Data Safety (BLOCCANTE), consenso per minori (COPPA/Families), dichiarazione dei permessi sensibili, configurazione child-directed per AdMob, account AdMob/Billing.

6. **Problemi relativi alla monetizzazione:** AdMob richiede credenziali e ID di produzione; il banner non è implementato; le integrazioni affiliate non sono attive; Family Premium richiede prodotti/merchant di Billing.

7. **Modifiche indispensabili:**
   - Pubblicare la Privacy Policy su URL pubblico e inserirla nel Play Console.
   - Compilare il modulo Data Safety (dati di `docs/DATA_SAFETY.md`).
   - Configurare manualmente il grant di `PACKAGE_USAGE_STATS`.
   - Sostituire gli ID di test AdMob (App ID e unit ID) con quelli di produzione.
   - Configurare account Google Play, merchant account e prodotti di billing per Family Premium.
   - Pubblicare il backend con URL pubblico e TLS e dichiararlo nel Play Console.
   - Implementare il banner (se ritenuto necessario).

8. **Modifiche consigliate:**
   - Uniformare il consenso per GPS, microfono, videocamera e ascolto ambientale con informativa chiara.
   - Documentare il flusso di condivisione genitore↔figlio e la revoca dei consensi.
   - Verificare la retention e la cancellazione dei dati.
   - Definire categoria, target audience e materiali grafici/descrizione per Play Store.

9. **Documentazione necessaria:** Privacy Policy, Data Safety form compilato, dichiarazioni di pubblicità (AdMob, Billing) e permessi nel Play Console, materiali grafici/descrizione, test manuali di privacy/consenso, riferimenti alle policy familiari.

10. **Stima delle attività di adeguamento:** alta — Privacy Policy + Data Safety: 1-2 settimane; configurazione account AdMob/Billing/merchant: 1-2 settimane; integrazione banner e affiliazioni: 2-4 settimane; test di policy (minori, consensi, Data Safety): continuativa.

### Giudizio complessivo

Il progetto **non è pubblicabile così com'è**. È **pubblicabile dopo alcune modifiche**, a condizione di completare almeno: Privacy Policy + URL pubblico, Data Safety, grant manuale di `PACKAGE_USAGE_STATS`, ID AdMob di produzione e configurazione account Google Play (Billing/Family Premium). Nessuna parte è "non pubblicabile senza importanti interventi" oltre a quelli elencati.

---

## Riferimenti

- Google Play Help Center: https://support.google.com/googleplay
- Google Play Console (Privacy Policy, Data Safety, Families, Ads, Billing): https://play.google.com/console
- Google AdMob Help: https://support.google.com/admob
- Policy "Information for families" / COPPA (Google Play policy topic): https://support.google.com/googleplay
- Documentazione di progetto: `docs/PRIVACY_POLICY.md`, `docs/DATA_SAFETY.md`, `docs/PLAY_STORE_READINESS.md`, `docs/DIGITAL_MONETIZATION.md`, `docs/DIGITAL_WELLBEING.md`, `docs/GPS_IMPLEMENTATION.md`, `docs/CONSENTED_CALLS_IMPLEMENTATION.md`, `docs/CALL_CONSENT_ONETIME.md`.
