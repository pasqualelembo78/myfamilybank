# Resilient DNS per MyFamilyBank (Android)

## Scopo

Il telefono di alcune famiglie aveva un resolver DNS che restituiva
`EAI_NODATA` per `www.myfamilybank.it` (e quindi per gli hostname API/chat),
anche se il DNS pubblico (8.8.8.8, 1.1.1.1, ns1/ns2.register.it) risolveva
correttamente. Chrome funzionava perché usa un percorso DNS diverso.

Il modulo `ResilientDns` (source set **main**) interposta un fallback DoH
senza toccare DNS pubblici, VPS, firewall, certificati o servizi server.

## Architettura

```text
ApiClient (app)  ──>  OkHttpClient (ResilientHttpClient.client)
                          │   .dns(ResilientDns)
                          ▼
ResilientDns.lookup(host)
  1) cache (TTL 5 min)
  2) InetAddress.getAllByName(host)   [resolver Android]
  3) Google DoH  https://dns.google/resolve?name=<host>&type=A|AAAA
  4) Cloudflare DoH  https://1.1.1.1/dns-query?name=<host>&type=A|AAAA
  → elenco di InetAddress (A e AAAA) o UnknownHostException
```

- **Non** si disattiva la verifica TLS (il client OkHttp usa il default
  hostname verifier; gli URL mantengono hostname, SNI e certificati).
- Il cache è `ConcurrentHashMap` con scadenza (TTL 5 minuti) per evitare
  richieste duplicate e loop infiniti.
- I timeout delle richieste DoH sono 5 s.

## File modificati / creati

- `app/build.gradle`: aggiunta dipendenza `com.squareup.okhttp3:okhttp:4.12.0` (Apache 2.0) e `junit:junit:4.13.2` per i test unitari.
- `app/src/main/java/com/intelligame/bank/ResilientDns.kt` (nuovo): implementa
  `okhttp3.Dns` con i fallback descritti.
- `app/src/main/java/com/intelligame/bank/ResilientHttpClient.kt` (nuovo):
  singleton `OkHttpClient` configurato con `dns(ResilientDns)`.
- `app/src/main/java/com/intelligame/bank/ApiClient.kt`: riscritto per usare
  OkHttp (`ResilientHttpClient.client.newCall(...).execute()`) invece di
  `HttpURLConnection`. Le firme pubbliche di `ApiClient` sono invariate
  (`get`, `postJson`, `patchJson`, `delete`, `getBytes`, `postForm`,
  `postMultipart`). `postMultipart` ora usa `MultipartBody` di OkHttp.

## Integrazione completa (tutti i client di rete)

- **ApiClient / HTTP**: `ResilientHttpClient.client` (OkHttp con `.dns(ResilientDns)`).
- **LiveKit**: `LiveKit.create(..., overrides = LiveKitOverrides(okHttpClient = ResilientHttpClient.client))`
  in `LiveKitMediaSession`: il WebSocket di signaling e le chiamate HTTP della SDK LiveKit
  usano `ResilientDns` (prima resolver di sistema, poi DoH Google/Cloudflare).
- **Chat WebSocket custom** (`ChatRealtime.kt`): risolve l'host con `ResilientDns.lookup(host)`
  e apre il socket TCP sull'indirizzo risolto, mantenendo SNI e verifica del certificato
  sull'hostname (nessun downgrade TLS, nessun IP hardcoded).

## Limiti residui

- Il fallback **WebRTC nativo** (`org.webrtc`, attivabile con `MEDIA_ENGINE=webrtc`) usa il
  proprio stack di rete per ICE/TURN e non passa dal resolver resiliente.
- **FCM, AdMob, Google Play Services** sono SDK di terze parti e usano il DNS di sistema.

## Build

- `./gradlew assembleUserDebug assembleAdminDebug --no-daemon`
- `./gradlew assembleUserRelease assembleAdminRelease --no-daemon`
- oppure `./build.sh --apk-only` (build debug + release, test unitari, output in `dist/`)

## Test

- `./gradlew :app:testUserDebugUnitTest --no-daemon`
- `./gradlew :app:testAdminDebugUnitTest --no-daemon`

Test automatici per `ResilientDns` (`app/src/test/java/com/intelligame/bank/ResilientDnsTest.kt`):
resolver di sistema, fallback DoH (sistema fallisce/timeout), NODATA
(`UnknownHostException`), e cache (TTL 5 min, il secondo lookup non richiede
nuove interrogazioni).

## Esempio di utilizzo (log)

Attivare il pulsante “Diagnostica DNS” non è più disponibile (diagnostica temporanea rimossa). Per verificare, si può chiamare `ResilientDns.lookup("www.myfamilybank.it")` dal codice di debug, ma non è più parte del prodotto.
