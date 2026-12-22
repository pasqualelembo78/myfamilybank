# Sicurezza: Check-in, SOS e Contatti emergenza

Implementazione completa delle sei voci della scheda *Sicurezza* (Admin e Kids),
senza nuovi permessi Android e senza chiamate/SMS automatici.

## Modello dati (backend/app.py)

- `emergency_contacts`: contatti configurati dall'admin, con `child_id` nullable
  (`NULL` = tutta la famiglia, altrimenti riservato a un figlio).
- `safety_check_ins`: check-in "sono al sicuro" del figlio, con messaggio,
  posizione opzionale e stato `ok`/`acknowledged`.
- `sos_alerts`: allarmi SOS con stato `active`/`acknowledged`/`resolved`,
  nota di chiusura e posizione opzionale.

Le tre tabelle vengono create da `Base.metadata.create_all(engine)` e gli indici
sono aggiunti in modo idempotente da `_migrate()`. La conservazione di check-in
e SOS usa la retention già configurata per la posizione (`_cleanup_safety_data`).

## Endpoint

| Metodo | Path | Ruolo | Descrizione |
|---|---|---|---|
| GET | `/safety/contacts?child_id=` | tutti | Contatti visibili (famiglia + propri) |
| POST/PATCH/DELETE | `/safety/contacts[/{id}]` | admin | Gestione contatti |
| POST | `/safety/check-in` | figlio | Invia check-in (`child_id`, `message`, `include_location`) |
| GET | `/safety/check-ins?child_id=&limit=` | tutti | Storico check-in nel proprio ambito |
| PATCH | `/safety/check-ins/{id}/ack` | admin | Conferma check-in |
| POST | `/safety/sos` | figlio | Invia SOS (`child_id`, `message`, `include_location`) |
| GET | `/safety/sos?child_id=&status=&limit=` | tutti | Storico/allarmi SOS |
| PATCH | `/safety/sos/{id}` | admin | `acknowledge` o `resolve` (con `note`) |

Tutti gli endpoint sono autenticati e filtrati per `family_id` e
`visible_child_ids`: un figlio può inviare segnali solo per il proprio profilo,
un admin non può inviarli per conto del figlio (coerente con `/calls/consent`).

## Posizione e notifiche

- La posizione viene allegata **solo** se `include_location=true`, la
  condivisione GPS è già attiva con consenso e l'ultimo rilevamento è recente
  (≤ 30 minuti). Nessun rilevamento nuovo viene effettuato.
- Check-in e SOS generano `notify()` con `kind=checkin`, `sos_alert` e
  `sos_status`, inviando FCM prioritario ai genitori e conferma/chiusura al
  figlio. I payload includono `checkin_id` / `sos_id`, `child_id`, `sos_status`
  e vengono instradati da `FcmHelper.kt`.
- Anti-abuso: massimo un SOS attivo per figlio (409) e cooldown di 60 secondi
  tra due invii (429).

## UI Android

- `AdminSafetyAlertsActivity`: check-in e SOS con presa in carico/chiusura,
  coordinate con accesso alla mappa GPS, filtro per figlio.
- `AdminEmergencyContactsActivity`: CRUD contatti con visibilità famiglia/figlio.
- `KidsSafetyCheckActivity`: invio check-in, conferma prima dell'SOS, stato degli
  allarmi e contatti con `Intent.ACTION_DIAL` (apre il dialer, nessuna chiamata
  automatica).

Le sei voci `HubItem` in `SectionHubs.kt` sono state attivate e le activity
registrate in `AndroidManifest.xml`.

## Test

`backend/tests/test_safety.py` copre CRUD, visibilità, notifiche FCM, consenso
GPS, ciclo di vita SOS, anti-duplicazione, isolamento famiglia e retention.
