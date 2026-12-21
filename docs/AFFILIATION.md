# Affiliazione MyFamilyBank

Il programma di affiliazione è centrale e fisso nel backend: non è modificabile
da genitori, amministratori o utenti tramite l'app.

## Regole fisse

- La persona che invita un nuovo utente riceve **20 MVC** (movimento
  `credit`, causale `Bonus affiliazione`).
- Il nuovo utente invitato riceve **10 MVC** (movimento `credit`,
  causale `Bonus benvenuto`).
- Gli importi sono definiti in `backend/app.py`
  (`AFFILIATION_INVIETTA_PERSONA_CENTS = 20 * 100`,
  `AFFILIATION_INVIETTA_UTENTE_CENTS = 10 * 100`).

## Codice affiliato

Ogni utente abilitato riceve un codice univoco (`MFB-XXXXXXXX`), generato a
registrazione. Il codice è salvato in `users.affiliate_code` (univoco).

- La registrazione accetta il campo opzionale `invite_code`.
- Il codice non valido → `400 "Codice affiliato non valido"`.
- Auto-affiliazione → `400` (il codice non può essere usato per l'utente stesso).
- Il codice già utilizzato (un altro utente è già referente) → `409`.
- La registrazione senza codice resta possibile (senza bonus).
- Il nuovo utente viene associato permanentemente al referente
  (`users.referrer_id`).

## Accredito automatico

Al completamento della registrazione (commit dei dati utente), se c'è un
codice valido, vengono create **due** movimenti di tipo `credit` in una sola
transazione:

- referente: `+20 MVC`, causale `Bonus affiliazione`,
  `idempotency_key = affiliation:inviter:{referente_id}`;
- invitato: `+10 MVC`, causale `Bonus benvenuto`,
  `idempotency_key = affiliation:invitee:{invitato_id}`.

Se una delle due operazioni fallisce, la transazione viene annullata
(`db.rollback()`), quindi non resta un accredito parziale. Le chiavi
idempotentiche impediscono duplicati.

## Endpoint

- `GET /affiliation` (utente corrente): `code`, `invite_link`,
  `total_invited`, `total_completed`, `total_mvc_earned`, `history`.
- `GET /affiliation/admin` (admin): `total_distributed_mvc`,
  `people` (utenti invitati con relazione referente/invitato) e
  `operations` (dettaglio delle singole operazioni di affiliazione).

## UI Android

- `LoginActivity`: il form di registrazione ha il campo opzionale
  "Codice invito (facoltativo)".
- `AffiliationActivity` (menu ALTRO → "Affiliazione"): mostra il codice
  personale, i pulsanti copia codice e condividi invito, i conteggi
  (persone invitate, registrazioni completate), il totale Mevacoin guadagnati
  e lo storico delle reward. L'amministratore vede la vista admin
  (utenti invitati, relazione referente/invitato, totale distribuito e
  dettaglio delle operazioni).
