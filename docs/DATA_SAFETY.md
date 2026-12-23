# Data Safety declaration — MyFamilyBank

Dati raccolti dalle app Android (User e Admin) e dal backend:

| Dato | Tipo | Raccolta | Riferimento |
|---|---|---|---|
| Account (nome, email, username, ruolo, PIN, token JWT/FCM) | Identificativi | Login/registro | account |
| Wallet, movimenti, attività, premi, riduzioni, obiettivi | Dati di transazione/attività | Funzionalità familiari | attività |
| Foto, audio, video delle attività | Dati sensibili | Solo dopo consenso esplicito (`/calls/consent`, permessi Android) | prove |
| Posizione (GPS) e background location | Posizione | Solo con condivisione consensuale attiva | location |
| Tempi di utilizzo per app (UsageStats) | Dati di utilizzo | Solo se l'utente concede `PACKAGE_USAGE_STATS` | usage stats |
| Elenco app installate | Dati di utilizzo | Solo se accesso alle usage stats | usage stats |
| Eventi pubblicità (impression/click/conversione, posizionalità, package) | Dati di pubblicità | Monetizzazione (solo app User) | ads |
| Chiamate (audio/video, segnali) | Dati sensibili | Solo con consenso | call |
| Contatti emergenza (nome, numero, relazione, note) | Informazioni di contatto | Inseriti dal genitore, visibili alla famiglia | safety |
| Check-in e messaggi SOS | Dati di sicurezza / messaggi | Inviati dal figlio; posizione allegata solo se GPS già condiviso | safety |
| Codice buono regalo | Codice identificativo | Assegnato dal genitore per un buono da riscattare | gift_card |
| Pagamenti in negozi convenzionati (richieste e importo) | Dati di spesa | Richieste del figlio su negozi attivi della famiglia; importo in MVC | partner_payment |
| Ricalibrazioni di topup (importo, metodo, riferimento provider, nota) | Dati di transazione | Inseriti dall'admin per le ricariche reali | payment |
| Grant MVC virtuali (importo, motivo) | Dati di budget virtuale | Inseriti dall'admin; non sono pagamenti reali | payment |
| Registrazioni pagamenti reali esterni (importo EUR, equivalente MVC, riferimenti opzionali) | Dati dichiarati dall'admin | Dichiarazione manuale non verificata; non muove i saldi MVC | payment |

Non raccolta: dati personali per pubblicità, profilazione, vendita di dati.
Check-in e SOS non richiedono nuovi permessi Android e non effettuano chiamate o SMS
automatici: l'SOS invia una notifica prioritaria ai genitori via backend/FCM, mentre i
contatti emergenza vengono aperti nel dialer solo dopo azione esplicita del figlio.
Riferimenti: Google Play Data Safety (Play Console), "Information for families" (topic 6209538).
