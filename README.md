# Dialer Privato

Dialer Android per **arm64-v8a** con la logica scritta in **Rust**, ispirato
all'architettura del dialer AOSP (InCallService + Telecom). Nessun servizio
Google, nessuna telemetria, **nessun permesso INTERNET**: l'app non può
inviare dati fuori dal telefono. Le chiamate si possono registrare senza
alcun segnale acustico, e i file sono cifrati mentre si registra.

> Registrare una conversazione senza avvisare l'interlocutore è illegale in
> alcuni Paesi. Verifica le regole che valgono per te.

## Architettura

```
┌──────────────── Kotlin (strato minimo, solo API Android) ───────────────┐
│ MainActivity      tastierino, smart-dial, chiamate recenti              │
│ DialerInCallService  riceve le chiamate da Telecom (ruolo dialer)       │
│ InCallActivity    rispondi / chiudi / muto / vivavoce / registra        │
│ RecordingService  servizio in primo piano "microphone|phoneCall"        │
│ KeyVault          chiave dati protetta da Android Keystore              │
└──────────────────────────────┬──────────────────────────────────────────┘
                               │ JNI  (NativeCore.kt ⇄ jni_bridge.rs)
┌──────────────────────────────▼─────── Rust: libdialer_core.so ──────────┐
│ recorder.rs  cattura AAudio (stock) o PCM da Kotlin (root),             │
│              ring buffer lock-free, thread di scrittura                 │
│ crypto.rs    XChaCha20-Poly1305 a blocchi, rileva file troncati/alterati │
│ t9.rs        ricerca contatti T9 (nome, parole, iniziali, numero)       │
│ phone.rs     normalizzazione numeri, confronto, nomi file               │
└─────────────────────────────────────────────────────────────────────────┘
```

Il dialer AOSP originale è un progetto Java molto grande con dipendenze
interne alla piattaforma: questo progetto ne riprende la struttura
(InCallService, ruolo `ROLE_DIALER`, registro chiamate e rubrica di sistema)
ma la riscrive in modo compatto, con UI costruita da codice e **zero
dipendenze** oltre alla libreria standard Kotlin (niente AndroidX).

## Modalità di registrazione

| | Stock (senza root) | Root (modulo Magisk) |
|---|---|---|
| Installazione | APK normale | modulo Magisk in `/system/priv-app` |
| Sorgente | microfono, catturato da Rust via AAudio | `AudioRecord(VOICE_CALL)` → Rust |
| Cosa si sente | la tua voce; l'altra persona solo in vivavoce (opzione automatica) | entrambe le voci |
| Permesso chiave | `RECORD_AUDIO` | `CAPTURE_AUDIO_OUTPUT` (privilegiato) |

La modalità "Automatica" usa root quando l'app ha `CAPTURE_AUDIO_OUTPUT`,
altrimenti stock. In nessuna delle due l'app riproduce suoni.

Limiti noti della modalità stock: alcuni produttori silenziano il microfono
per le altre app durante la chiamata. Se la registrazione è vuota, prova
un'altra "Sorgente microfono" nelle impostazioni.

## Registrazioni

- Salvate in `files/recordings/` (memoria privata dell'app), formato `.rdrec`.
- Cifrate con una chiave casuale di 32 byte, a sua volta cifrata con una
  chiave AES dell'Android Keystore che non lascia mai il telefono.
- Ascolto dall'app: decifra in un WAV temporaneo, cancellato a fine ascolto.
- Ascolto su PC: Impostazioni → "Mostra chiave", poi
  `cargo run --release --bin dialer-decrypt -- <chiave-hex> file.rdrec uscita.wav`.
- Backup Android disattivato (`allowBackup=false`).

## Compilare

Requisiti: JDK 17, Android SDK (platform 35), Android NDK r26+, Rust stabile.

```bash
rustup target add aarch64-linux-android
cargo install cargo-ndk
export ANDROID_HOME=~/Android/Sdk
export ANDROID_NDK_HOME=$ANDROID_HOME/ndk/<versione>

cd rust && cargo test && cd ..           # test della logica Rust
cd android && ./gradlew assembleRelease  # compila anche la libreria Rust
```

L'APK esce in `android/app/build/outputs/apk/release/app-release.apk`.
Senza `keystore.properties` viene firmata con la chiave di debug; per una
firma tua:

```bash
keytool -genkey -v -keystore android/release.jks -keyalg RSA -keysize 4096 -validity 10000 -alias dialer
cat > android/keystore.properties <<EOT
storeFile=release.jks
storePassword=...
keyAlias=dialer
keyPassword=...
EOT
```

Su GitHub la firma fissa si attiva con due segreti (Settings → Secrets and
variables → Actions): `KEYSTORE_B64` (il keystore PKCS12 in base64, alias
`dialer`) e `KEYSTORE_PASSWORD`. Senza, l'APK usa una chiave di debug
temporanea e gli aggiornamenti non si installano sopra la versione precedente.

In alternativa, caricando il progetto su GitHub il workflow
`.github/workflows/build.yml` compila APK e modulo Magisk a ogni push.

### Modulo Magisk (modalità root)

```bash
./scripts/build-magisk.sh      # crea dist/PrivateDialer-magisk.zip
```

Installa lo zip da Magisk → Moduli, riavvia, poi apri l'app e accetta di
renderla dialer predefinito. Se avevi già installato l'APK normale,
disinstallalo prima di riavviare.

## Primo avvio

1. Apri "Dialer Privato" e accetta di impostarlo come app Telefono predefinita.
2. Concedi i permessi (telefono, contatti, registro chiamate, microfono, notifiche).
3. In Impostazioni scegli registrazione automatica, modalità e sorgente.

## Struttura

```
rust/       libreria dialer_core (cdylib) + strumento dialer-decrypt
android/    progetto Gradle (app Kotlin, nessuna dipendenza esterna)
magisk/     modello del modulo Magisk per la modalità root
scripts/    build-magisk.sh
```

## Licenza

Copyright (C) 2026 gli autori di Dialer Privato.

Questo programma è software libero: puoi ridistribuirlo e/o modificarlo nei
termini della GNU General Public License pubblicata dalla Free Software
Foundation, versione 3 o (a tua scelta) qualsiasi versione successiva.
È distribuito senza alcuna garanzia. Il testo completo è nel file
[LICENSE](LICENSE). L'architettura si ispira al dialer AOSP (Apache-2.0,
compatibile con la GPLv3), ma non ne copia il codice.

## Prossimi passi possibili

- Compressione Opus (oggi PCM 16 kHz mono, circa 115 MB/ora).
- Blocco numeri tramite `BlockedNumberContract` e filtro chiamate (`CallScreeningService`).
- Tastierino DTMF durante la chiamata, gestione conferenze e chiamate in attesa.
- Registrazione automatica solo per alcuni contatti.
