# Checklist per la pubblicazione su Google Play

Da completare **prima** di presentare le app (Admin e User) a Google Play Console.

## A. Privacy e Data Safety (BLOCCANTE)
1. Pubblicare la [Privacy Policy](PRIVACY_POLICY.md) su un URL pubblico e inserirlo nel Play Console.
2. Compilare il modulo **Data Safety** con i dati elencati in [DATA_SAFETY.md](DATA_SAFETY.md).
3. Dichiarare che le app sono pensate per famiglie con figli e indicare la gestione dei minori (COPPA/Families).
4. Inserire nel Play Console l'**URL di eliminazione account**: `https://www.myfamilybank.it/delete-account.html`.
   La cancellazione è disponibile anche in-app (Impostazioni → Elimina definitivamente il mio account).

## E. Materiali grafici
1. Icona app User (512x512): `img/playstore/myfamilybank-512.png` (`myfamilybank.png` originale).
2. Icona app Admin (512x512): `img/playstore/myfamilybankadmin-512.png` (`myfamilybankadmin.png` originale).
3. Le stesse immagini sono integrate come icona launcher, icona adattiva e logo nelle schermate Splash/Login di entrambi i flavor.

## B. Configurazione manuale (imposta su ogni dispositivo)
1. Concedere `android.permission.PACKAGE_USAGE_STATS` alle app (User), perché il monitoraggio utilizzo (Digital Wellbeing) richiede questa permission protetta.
2. Attivare l'accesso alle usage stats (impostazioni di utilizzo dell'app).

## C. AdMob e monetizzazione (User)
1. App ID di produzione nel manifest: `ca-app-pub-2572171530354182~9302575563`.
2. ID unità (banner/rewarded/interstitial) in `AdMobManager.kt`: banner `ca-app-pub-2572171530354182/4554837884`, rewarded `ca-app-pub-2572171530354182/3364366528`, interstitial `ca-app-pub-2572171530354182/4171694505`.
3. Per pubblico minorenne: configurare la policy child-directed di AdMob e verificare l'età.
4. Banner: inflato in fondo a ogni pagina da `AdMobBanner`. Per verificare il disegno usare **Impostazioni → Diagnosi annunci → Usa annunci di test Google**, riavviare l'app, poi disattivare prima del rilascio.
5. Se il log mostra `code=3 No fill` con le unità di produzione, è normale finché l'app non è pubblicata: Google non serve annunci ad app non rilasciate.

## D. Family Premium / Google Play Billing
1. Configurare merchant account e prodotti di billing (Piano mensile/annuale).
2. Attivare il pagamento reale solo con prodotti reali.

## E. Affiliazioni
1. Integrare Amazon Affiliazione, Awin o TradeDoubler con credenziali e implementare i link effettivi.

## F. Backend
1. Pubblicare il backend FastAPI con URL pubblico e TLS.
2. Dichiarare il provider backend nel Play Console, se le app comunicano con esso.

## G. Classificazione e contenuti
1. Scegliere categoria (es. "Parenting" per Admin; "Family" per User).
2. Compilare titolo, descrizione, screenshot, icona 512x512, contenuti adatti alle famiglie.

## Endpoint API

- Base ufficiale: `https://www.myfamilybank.it/api` (reverse proxy Apache verso `127.0.0.1:5110`; WebSocket chat su `https://www.myfamilybank.it/ws/chat`).
- Il vecchio percorso `https://mail.mevacoin.com/myfamilybank` resta attivo solo per retrocompatibilità con installazioni precedenti; le nuove installazioni e l'aggiornamento automatico di `SessionManager.init` usano il dominio ufficiale.
