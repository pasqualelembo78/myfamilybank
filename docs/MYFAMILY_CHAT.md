# MyFamily Chat

Messaggistica familiare integrata in MyFamilyBank (Admin e User), con stile WhatsApp adattato al tema lilla.

## Funzionalità

- Chat privata genitore ↔ figlio creata automaticamente per ogni profilo figlio attivo.
- Chat private tra figli solo se l'admin attiva `peer_chat` per l'utente.
- Gruppo famiglia automatico (`Gruppo famiglia`), più gruppi creati e gestiti dall'admin.
- Invio testo/emoji e allegati (jpg, jpeg, png, gif, webp, pdf, txt; max 10 MB) con validazione magic byte.
- Cronologia persistente e paginata (`before_id`, `after_id`, `limit` max 100), orari HH:MM e stato di lettura (✓ / ✓✓).
- Contatori non letti in Home, nella lista chat e tramite `/chat/unread`.
- Notifiche FCM con `kind=chat_message`: tap apre direttamente la conversazione.
- Realtime: WebSocket autenticato (`Authorization: Bearer` o query `token`) con fallback polling `/chat/events`, riconnessione con backoff e de-duplication degli eventi.

## Tabelle

`chat_conversations`, `chat_participants`, `chat_messages`, `chat_receipts`, `chat_permissions`.
Create via `Base.metadata.create_all`; indici aggiuntivi idempotenti in `_migrate()`. Nessuna migrazione distruttiva.

## Endpoint principali

| Metodo | Path | Ruolo |
| --- | --- | --- |
| GET/POST | `/chat/conversations` | tutti / admin (gruppi) |
| POST | `/chat/conversations/ensure`, `/chat/conversations/direct` | tutti |
| GET/POST | `/chat/conversations/{id}/messages` | partecipanti |
| POST | `/chat/conversations/{id}/messages/upload` | partecipanti |
| POST | `/chat/conversations/{id}/read` | partecipanti |
| GET | `/chat/messages/{id}/attachment` | partecipanti |
| GET | `/chat/contacts`, `/chat/unread`, `/chat/events` | tutti |
| GET/PUT/PATCH | `/admin/chat/permissions` | admin |
| GET/POST/DELETE | `/admin/chat/conversations` | admin |
| WS | `/ws/chat` | tutti (token) |

## Sicurezza

- Ogni endpoint verifica JWT, utente esistente/attivo e appartenenza alla famiglia.
- Partecipazione alla conversazione richiesta per messaggi, cronologia, allegati e "segna come letto".
- Utenti disattivati: token rifiutato, push saltati, WS chiuso. Utenti eliminati: partecipazioni/ricevute cascade, messaggi conservati con `sender_name` snapshot e `sender_id=NULL`.
- Allegati salvati fuori dalla cartella pubblica con nome casuale, serviti solo da endpoint autorizzato.
- Nessun token o dato sensibile nei log; il client usa l'header Bearer per il WebSocket.

## Limiti

- Dimensione massima allegato: 10 MB; corpo messaggio: 2000 caratteri; paginazione: 100 messaggi per richiesta.
- Anteprima immagini e file: visualizzazione in app; apertura di file non immagine tramite `FileProvider` e app esterna compatibile.
- Il gruppo famiglia viene creato una sola volta; le modifiche successive ai membri sono gestite dall'admin.

## Funzioni future (da implementare)

- **Gruppi pubblici / scoperta tra famiglie (opt-in)**: possibilità opzionale di cercare e contattare altri gruppi/utenti che hanno installato l’app, fuori dalla propria famiglia. Default: disattivato e nessuna visibilità pubblica.
- **Modello opt-in e visibilità**: profilo/gruppo pubblico solo su scelta esplicita; ricerca, invito e adesione con regole di visibilità (pubblico/privato/su invito) e revoca immediata.
- **Sicurezza e moderazione**: blocco/segnalazione utenti e gruppi, audit, limiti anti-abuso/spam; nessun contatto esterno senza consenso.
- **Minori**: consenso/controllo del genitore obbligatorio prima di qualsiasi esposizione o contatto fuori famiglia; per account minori default sempre privato e non ricercabile.
