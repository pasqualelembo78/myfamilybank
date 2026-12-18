# Integrazione chiamate audio/video con consenso

## Stato del repository

Il progetto usa un unico modulo Android Kotlin con product flavors `user` e `admin`, package `com.intelligame.bank` e `com.intelligame.bank.admin`. Il backend è FastAPI + SQLAlchemy e dispone già di JWT, famiglie, figli, notifiche e registrazione dei token dispositivo.

## Architettura prevista

- L'Admin crea una richiesta `audio` o `video` associata a un `child_id` della propria famiglia.
- Il backend crea una sessione con stato `pending`, scadenza breve e destinatario legato all'account User del figlio.
- L'app User mostra il richiedente, il motivo, i sensori richiesti e i pulsanti Accetta/Rifiuta.
- Solo dopo l'accettazione dell'utente il backend autorizza la segnalazione WebRTC.
- Il media viaggia peer-to-peer cifrato tramite WebRTC; un servizio TURN viene usato solo quando necessario.
- Entrambi i partecipanti possono terminare la sessione. Durata massima iniziale: 5 minuti.
- Nessun contenuto audio/video viene registrato o conservato. Si conservano solo metadati della richiesta e della durata.

## Modifiche Android necessarie

1. Aggiungere una dipendenza WebRTC Android compatibile con la toolchain del progetto e verificare la disponibilità dell'artefatto Maven.
2. Aggiungere i permessi `CAMERA`, `RECORD_AUDIO`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_CAMERA`, `FOREGROUND_SERVICE_MICROPHONE` e `POST_NOTIFICATIONS` con le condizioni di versione Android appropriate.
3. Implementare una schermata di richiesta in User e una schermata di chiamata in entrambi i flavor.
4. Richiedere i permessi runtime solo dopo che il figlio ha premuto Accetta.
5. Avviare il foreground service solo per una chiamata accettata e visibile; terminare service e PeerConnection alla chiusura.
6. Non avviare camera o microfono dal ricevimento di una push o da un processo in background.

## Modifiche backend necessarie

- Tabella `control_call_sessions`: famiglia, figlio, admin, user destinatario, tipo, motivo, stato, scadenza e timestamp.
- Tabella `control_call_signals`: offer/answer/ICE con mittente e sessione.
- Endpoint per creare, elencare, accettare/rifiutare, annullare, terminare e scambiare segnali.
- Ogni endpoint deve verificare JWT, famiglia, ruolo e partecipante effettivo.
- Token e sessioni devono scadere; offer/answer non devono essere riutilizzabili.
- Limitare dimensione e frequenza dei segnali; eliminare i segnali a fine sessione secondo una retention breve.

## Integrazione con le attività

Riutilizzare `Activity.verification` e `Submission`. Aggiungere una modalità di verifica video che genera una richiesta di chiamata collegata alla submission. Il credito rimane subordinato all'approvazione Admin esistente; una chiamata o una foto non accredita automaticamente denaro.

## Sicurezza e collaudo richiesti prima del rilascio

- Fail closed se `JWT_SECRET` non è configurato: il valore di fallback `change-me` non è accettabile in produzione.
- Rimuovere `usesCleartextTraffic=true` dalla build release e usare HTTPS.
- Migrare FCM legacy a Firebase HTTP v1 prima di considerare affidabili le push.
- Non esporre porte di segnalazione o TURN senza autenticazione/credenziali temporanee.
- Testare due dispositivi Android reali, reti Wi-Fi e mobile, rifiuto, scadenza, revoca permessi, disconnessione, terminazione da entrambi i lati e isolamento tra famiglie.
- Non dichiarare la funzione operativa finché gli APK non sono compilati e il flusso end-to-end non è verificato.

## Vincoli

La videocamera e il microfono si attivano esclusivamente dopo l'accettazione esplicita sul dispositivo User e la concessione dei permessi Android. Nessuna registrazione, attivazione invisibile o riattivazione automatica.
