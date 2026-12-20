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

Non raccolta: dati personali per pubblicità, profilazione, vendita di dati.
Riferimenti: Google Play Data Safety (Play Console), "Information for families" (topic 6209538).
