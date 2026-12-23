# Privacy Policy — MyFamilyBank

**Ultimo aggiornamento:** dicembre 2026

Questa policy descrive la privacy del progetto MyFamilyBank, relativa alle due
applicazioni (User e Admin) e al backend FastAPI collegato. È necessaria per la
pubblicazione su Google Play (sezione "Privacy Policy" del Play Console).

## 1. Dati che raccogliamo

### Dati account
- Nome utente, email, nome, ruolo (genitore/admin o figlio), credenziali
  (password hashing, PIN), token di sessione (JWT), token dispositivo FCM.
- Per i figli: username e PIN di accesso.

### Dati di attività familiari
- Attività, assegnazioni, premi, riduzioni, obiettivi di risparmio.
- Richieste e approvazioni di attività; prove allegate: foto, audio, video
  (solo dopo consenso esplicito).
- Wallet e movimenti (saldo, transazioni).

### GPS e posizione
- Posizioni condivise dal genitore e rilevamenti in background (solo con
  consenso esplicito e opzioni di condivisione attive).

### Utilizzo smartphone (Digital Wellbeing)
- Tempi di utilizzo giornaliero per app, derivati da `UsageStatsManager`
  (richiede la permission `PACKAGE_USAGE_STATS`, concessa manualmente).
- Elenco delle app installate.

### Pubblicità e monetizzazione (solo app User)
- Eventi pubblicità (impression, click, conversion), posizionalità
  (banner/interstitial/rewarded), package (opzionale), valore della
  conversione. Nessun dato personale o profilazione.

### Chiamate
- Sessioni di chiamata audio/video, segnali WebRTC, consensi per microfono,
  videocamera e ascolto ambientale.

### Sicurezza: contatti emergenza, check-in e SOS
- Contatti emergenza (nome, numero di telefono, relazione, note facoltative)
  configurati dal genitore e visibili ai membri della famiglia.
- Messaggi di check-in ("sono al sicuro") e di allarme SOS inviati dal figlio,
  con stato di presa in carico/chiusura e nota facoltativa del genitore.
- Eventuale ultima posizione GPS nota allegata solo se la condivisione GPS è già
  attiva con consenso e il rilevamento è recente (entro 30 minuti).
- Registri delle ricariche (importo, metodo, riferimento del provider, nota), grant di MVC virtuali (budget, non denaro reale) e registrazioni manuali di pagamenti reali esterni dichiarati/non verificati (importo EUR, equivalente MVC, riferimenti opzionali)
  e dei buoni regalo (codice, stato) e dei pagamenti in negozi convenzionati
  (richiesta, importo in MVC, stato) sono conservati per la famiglia e
  accessibili solo ai membri con token JWT della famiglia.

- L'app non effettua chiamate o SMS automatici e non richiede permessi aggiuntivi:
  l'SOS genera una notifica prioritaria ai genitori, mentre il contatto viene
  aperto nel dialer del telefono solo su richiesta esplicita del figlio.

## 2. Base giuridica (GDPR)

- Esecuzione del contratto (funzionalità familiari).
- Consenso esplicito per dati sensibili: GPS in background, microfono, videocamera,
  ascolto ambientale, condivisione posizione.
- Interesse legittimo per notifiche e statistiche di utilizzo anonimizzate.

## 3. Minori (COPPA / Google Families)

MyFamilyBank è progettato per famiglie con figli. Per i minori (sotto la
digital age of consent, indicativamente 13 anni) il trattamento di dati
sensitive richiede il consenso informato del genitore o del tutore. Le
funzionalità di consenso (CallConsent, condivisione GPS, utilizzo app) sono
disabilitabili e revocabili.

## 4. Conservazione e cancellazione

I dati vengono conservati secondo lo stato funzionale dell'app (es. 365 giorni
per i dati di posizione, a scelta della famiglia). Check-in e SOS seguono la
stessa finestra di conservazione configurata per la posizione e vengono rimossi
automaticamente allo scadere.

**Cancellazione account:** l'utente può eliminare il proprio account e i dati
associati in modo autonomo, senza contattare il supporto:

- Dall'app: **Impostazioni → Elimina definitivamente il mio account**.
- Dal web: https://www.myfamilybank.it/delete-account.html — inserendo la
  propria email/username e password/PIN.

La cancellazione è immediata e definitiva. Un amministratore che elimina il
proprio account cancella l'intera famiglia (profili dei figli, conti,
movimenti, compiti, premi, cronologia posizione e dati collegati). Un figlio
che elimina il proprio account cancella solo il suo profilo e i suoi dati.
I token di accesso emessi precedentemente vengono disattivati.

## 5. Diritti dell'utente

Accesso, rettifica, cancellazione, portabilità e opposizione al trattamento.
Contatti: supporto del progetto (vedi documentazione del progetto).

## 6. Terze parti

Il backend espone i dati solo all'interno della famiglia (token JWT) e alle
notifiche push (token FCM). Non vengono venduti dati né usati per profilazione.

Riferimenti: Google Play "Privacy Policy" (support.google.com/googleplay),
"Information for families" (topic 6209538), COPPA/Families.
