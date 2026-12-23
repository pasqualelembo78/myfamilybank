# Monetizzazione (Admin hub + AdMob/Billing per User)

## 1. Centro commerciale (Admin)

Sezione **Centro commerciale**, raggiungibile da "Altro → Centro commerciale"
(`CommercialActivity`), con tutte le sezioni effettivamente collegate al backend:

- **Pubblicità e Sponsor**: campagne (`AdCampaign`: nome, descrizione, stato,
  date, immagine, link, commissione %), sponsor (`Sponsor`) e relazione
  campagna↔sponsor.
- **Family Shop**: prodotti (`ShopProduct`: nome, descrizione, immagine,
  categoria, prezzo, link affiliato).
- **Family Deals**: coupon (`Coupon`: codice, descrizione, sconto %, validità).
- **Family Premium**: piani (`PremiumPlan`: prezzo, intervallo mensile/annuale,
  funzionalità) e verifica abbonamento (`POST /admin/commercial/subscriptions/verify`).
- **Gift Card**: buoni regalo (`GiftCard`: nome, provider, valore).
- **Partner locali**: attività commerciali convenzionate (`PartnerBusiness`).
- **Statistiche e Ricavi**: `GET /admin/commercial/stats` (impressioni, click,
  conversioni, ricavi e commissioni, derivati dagli eventi pubblicità).

Endpoint principali:
`GET/POST /admin/commercial/campaigns|...`, `.../campaigns/{id}/sponsors`,
`.../sponsors`, `.../products`, `.../coupons`, `.../partners`, `.../giftcards`,
`.../plans`, `.../plans/{id}/features`, `.../placements`,
`POST /admin/commercial/subscriptions/verify`, `GET /admin/commercial/stats`,
`POST /ad/events`, `GET /commercial/products|coupons|giftcards|plans`,
`GET /family/premium`.

Endpoint pubblici (User): catalogo prodotti, coupon attivi, gift card, piani
Premium attivi, stato abbonamento del figlio.

## 2. Google AdMob (app User)

- App ID nel manifest (`ca-app-pub-2572171530354182~9302575563`).
- **Rewarded** (`AdMobManager.showRewarded`): collegato solo a azioni reali:
  - conferma di un obiettivo raggiunto (richiesta di attività → `ActivitiesActivity`);
  - riscatto di una ricompensa (richiesta premio → `RewardsActivity`).
  Il premio viene riconosciuto solo con `onUserEarnedReward` di Google; se
  l'annuncio non è disponibile il funzionamento dell'azione non viene
  compromesso.
- **Interstitial** (`AdMobManager.showInterstitial`): usato solo in passaggi
  naturali di navigazione (es. Home → Attività/Obiettivi/Premi).
- **Banner**: posizione `banner` configurabile dal backend
  (`AdPlacement`); la UI User può mostrarla come elemento non invasivo
  (integrazione residua: la classe BannerView non è disponibile con le
  dipendenze offline; predisporre tramite `AdPlacement.position = "banner"`).

Vincoli rispettati: niente pubblicità personalizzata/profilazione, niente
annunci durante attività/pagamenti/conferme delicate, errori di caricamento
gestiti senza bloccare l'uso dell'app.

## 3. Family Premium

- Pianisti mensili/annuali configurabili da Admin.
- Verifica abbonamento lato server: `POST /admin/commercial/subscriptions/verify`
  (payload: child_id, product_id, purchase_token) crea/aggiorna la
  `Subscription` del figlio e notifica il figlio.
- Lo stato è consultabile con `GET /family/premium`.
- Google Play Billing è predisposta come dipendenza (`com.android.billingclient:billing`)
  ma gli acquisti reali non sono attivati finché non configurati (prodotti di
  billing, merchant account).

## 4. Privacy

Non vengono raccolti dati per pubblicità: gli eventi pubblicità (`/ad/events`)
contengono solo tipo, posizionalità, package (opzionale) e valore della
conversione. Nessuna profilazione dei bambini.

## 5. Test

`backend/tests/test_commercial.py` (creazione entità, piani con funzionalità,
verifica abbonamento, eventi pubblicità e statistiche/commissioni).

## 6. Ricariche reali del wallet (fase 1: manual_cash / bank_transfer)

- Endpoint admin: `GET /payments/config`, `POST /admin/payments/topups`,
  `GET /admin/payments/topups`, `GET /admin/payments/topups/{id}`,
  `POST /admin/payments/topups/{id}/confirm`, `POST /admin/payments/topups/{id}/cancel`,
  `GET /admin/payments/wallet`.
- `POST /admin/payments/topups` accetta `amount_eur`, `provider`
  (`manual_cash|bank_transfer|paypal|stripe`), `note`, `idempotency_key`.
  L'importo è validato (minimo/massimo via env `PAYMENT_MIN_EUR_CENTS` /
  `PAYMENT_MAX_EUR_CENTS`) e convertito in MVC con il cambio `PAYMENT_MVC_PER_EUR`
  (default 100). Pagamenti automatici (`paypal`, `stripe`) richiedono le
  relative env (`PAYPAL_*`, `STRIPE_SECRET_KEY`) e creano un `checkout_url`;
  sono confermati via webhook (`/payments/webhooks/paypal|stripe`).
- La conferma manuale crea un `PaymentTopup` con `status=confirmed` e accredita
  `mvc_cents` al wallet genitore (`admin_mvc_cents`), con audit e notifica.
- Idempotenza tramite `idempotency_key`. I provider non configurati restano
  disabilitati (400 al tentativo di creazione).

UI: `AdminPaymentsActivity` (Admin, voce "Pagamenti" nel menu ALTRO) mostra
il saldo, il cambio, il metodo, l'importo e lo storico delle ricariche.

Fasi successive (out of scope per ora): trasferimento genitore→figlio con fondi reali,
spesa in circuito convenzionato, e cash-out tramite partner autorizzato
(PS2/AML). Vedi docs/SAFETY_CHECKIN_SOS.md e docs/PRIVACY_POLICY.md.

- PayPal: dopo la creazione dell'ordine (`_paypal_create_order`), `checkout_url`
  è il link di approvazione. Al completare l'approvazione, PayPal reindirizza
  a `/payments/paypal/return?token=...`; quella pagina invia
  `CHECKOUT.ORDER.COMPLETED` a `/payments/webhooks/paypal`, che cattura
  (moneta di `CAP-xx`) e accredita il topup.

- `GET /admin/payments/transfers?child_id=` e `POST /admin/payments/transfer`
  (admin-only): trasferimento dal saldo genitore (fondi reali) al wallet di un
  figlio, con idempotenza (`idempotency_key`), audit e notifica al figlio
  (`kind=transfer`). Il saldo genitore (`admin_mvc_cents`) viene ridotto e il
  figlio riceve gli MVC nel suo wallet: può spenderli (premio, obiettivo),
  non può prelevare denaro reale. UI: sezione "Trasferisci al figlio" in
  `AdminPaymentsActivity`.

### 7. Buoni regalo e pagamenti in negozi convenzionati (circuito chiuso)

- `POST /admin/commercial/giftcards` accetta un campo opzionale `code`; se
  assente viene generato (`GIFT-XXXX`). `PATCH` può cambiare il codice
  (univoco per famiglia).
- `GET /gift-cards` (lista buoni con codice e stato).
- `POST /gift-cards/redeem` (solo il dispositivo User/figlio): riscatta un
  buono per codice, lo segna utilizzato e accredita il suo valore (convertito
  in MVC con il cambio) nel wallet del figlio corrente.
- `GET /partners`: lista negozi convenzionati attivi della famiglia.
- `POST /partner-payments` (solo il figlio): richiede di spendere
  `amount_mvc_cents` MVC in un negozio (un solo pending per figlio+negozio).
- `GET /partner-payments` (lista; per Admin vedi tutte).
- `POST /admin/partner-payments/{id}/approve|reject`: su approvazione il
  wallet del figlio viene sdebitato dell'importo.

UI: `GiftCardRedeemActivity` (kid, inserimento codice), `PartnerPaymentActivity`
(kid, scelta negozio + importo) e `PartnerPaymentAdminActivity` (approva/rifiuta).

## 8. Modello economico (definitivo, A+B1+B2)

- **MVC = valuta virtuale di famiglia** (budget/paghetta). Non è denaro reale, non è un credito rimborsabile, non è custodito da MyFamilyBank.
- **Grant virtuale (admin)**: `POST /admin/payments/grant` (idempotente) aggiunge MVC virtuali al saldo genitore come budget familiare, senza pagamento esterno. `GET /admin/payments/grants`.
- **Ricarica reale (opzionale, esterna)**: le integrazioni PayPal/Stripe e le conferme manuali restano disponibili ma possono restare disabilitate/non usate. I soldi reali restano sul canale esterno (conto del genitore), mai sul conto del fondatore.
- **Trasferimento interno MVC (genitore→figlio)**: `POST /admin/payments/transfer` (idempotente) sposta MVC dal saldo genitore al wallet figlio (circuito chiuso, auditato).
- **Pagamento reale PayPal genitore→figlio (facoltativo, esterno)**: avviene fuori dall'app, direttamente tra i due conti PayPal. L'app registra solo una **dichiarazione manuale non verificata** tramite `POST /admin/payments/external-records` (importo EUR, equivalente MVC, riferimenti opzionali). `GET /admin/payments/external-records` (admin) e `GET /payments/external-records` (figlio). Questa registrazione **non muove i saldi MVC** e **non verifica automaticamente** la transazione.
- **Nessun denaro transita dal conto del fondatore.**
