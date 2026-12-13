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

## Funzioni

- **Interfaccia stile dialer AOSP**: schede Preferiti / Recenti / Contatti, barra di
  ricerca, tastierino a scomparsa con ricerca T9, schermata di chiamata scura con
  muto, tastiera DTMF, vivavoce, attesa, aggiungi chiamata, registrazione; tema
  chiaro/scuro.
- **Impostazioni come in AOSP**: visualizzazione (tema, ordinamento, formato nomi),
  suoni e vibrazione, risposte rapide, account di chiamata, numeri bloccati,
  segreteria, accessibilità, impostazioni dell'operatore (deviazioni, avviso di chiamata).
- **Filtro spam locale** (`CallScreeningService` + regole in Rust): call center italiani
  (prefissi 0843 e 0844, bloccati di default), numeri nascosti, non in rubrica (squillano,
  silenziati o bloccati), esteri, prefissi personalizzati, elenco di schemi (`+39899*`,
  `?` = una cifra), eccezioni; rifiuta o silenzia. "Segnala come spam" dai Recenti e
  dicitura "Sospetto spam" nei Recenti e in chiamata. Nessun numero viene inviato a servizi esterni.
- **Avviso numeri a sovrapprezzo**: prima di chiamare un numero italiano a pagamento (892, 893,
  894, 895, 899, 1240-1299) l'app chiede conferma. L'elenco è `liste/italia-sovrapprezzo.txt`,
  incluso nell'app a ogni versione; un controllo mensile su GitHub segnala le nuove delibere AGCOM.
- **VoLTE e chiamate Wi-Fi**: in modalità stock apre le pagine di sistema; con il
  modulo Magisk (permessi `MODIFY_PHONE_STATE`/`READ_PRECISE_PHONE_STATE`) si
  attivano direttamente dall'app.
- **VoIP**: tramite gli account di chiamata di app SIP esterne (es. Linphone,
  Baresip) registrate in Android. Il dialer resta senza permesso Internet.
- **ID chiamante per le attività**: i numeri non in rubrica vengono confrontati con
  un database di attività commerciali italiane ricavato da OpenStreetMap, incluso
  nell'app e rigenerato a ogni versione. La ricerca è solo locale.
- **Card di chiamata**: per ogni contatto un'immagine (scelta col selettore foto di
  sistema, senza permessi) o un colore e un carattere, mostrati a tutto schermo in
  arrivo e durante la chiamata.
- **Suonerie per contatto**: scelte nel dialer e salvate nella scheda del contatto
  (permesso "modifica contatti", chiesto solo al primo uso); le suona il sistema.
- **Recenti**: filtro Tutte / In entrata / In uscita, chiamate perse evidenziate in
  rosso, durata delle chiamate visibile a scelta (spenta di default); tenendo premuta
  una chiamata si selezionano più chiamate (anche "Seleziona tutto") da eliminare.
- **Animazioni**: complete, limitate (predefinite) o disattivate, per la massima
  reattività anche sui telefoni vecchi.
- **Lingue**: italiano, inglese, tedesco, francese e spagnolo; in più portoghese,
  russo, cinese e giapponese, ancora **sperimentali**: se trovi un errore
  segnalalo da Informazioni › Segnala un bug. La lingua segue quella del
  telefono (o la "Lingua delle app" di Android 13+) e si può scegliere in Aspetto.
  I testi stanno in `android/app/src/main/assets/i18n/`; `scripts/i18n.py check`
  verifica che ogni testo abbia la traduzione in tutte le lingue.
- **Paese di utilizzo**: rilevato dalla SIM o scelto a mano (Rete e SIM); decide il
  prefisso di casa, come si toglie lo 0 iniziale dei numeri nazionali e quali numeri
  sono "esteri" per il filtro spam. Il riconoscimento delle attività è solo per l'Italia.
- **Backup cifrato** (Sicurezza e privacy › Backup cifrato): impostazioni, numeri
  bloccati, liste antispam, chiamata rapida, schede e, a scelta, registrazioni in un
  file `.pdbk` protetto da password (PBKDF2 + AES-256-GCM). Il file si salva e si
  riapre col selettore di sistema, senza permessi di archiviazione e senza cloud;
  prima di importare l'app mostra il contenuto e si sceglie se unire o sostituire.
- **Registrazione**: WAV, MP3 (LAME), AAC (ADTS), Opus (Ogg), AMR-NB/WB; frequenza,
  bitrate, qualità MP3, stereo; cifratura attivabile, sblocco per l'ascolto,
  eliminazione automatica.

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
un'altra "Sorgente microfono" nelle impostazioni. Su alcuni telefoni, per
esempio il Samsung Galaxy M31 con Android 12, il sistema silenzia tutte le
sorgenti anche con il connettore attivo: lì si registra solo in modalità root.

## Registrazioni

- Salvate in `files/recordings/` (memoria privata dell'app): `.rdrec` se cifrate,
  altrimenti `.wav`/`.mp3`/`.aac`/`.opus`/`.amr`.
- La codifica avviene in Rust: PCM e MP3 (LAME) direttamente, AAC/Opus/AMR con
  gli encoder di Android via NDK `AMediaCodec`; i contenitori (ADTS, Ogg, AMR)
  sono scritti in Rust, quindi il file decifrato è riproducibile ovunque.
- Cifrate con una chiave casuale di 32 byte, a sua volta cifrata con una
  chiave AES dell'Android Keystore che non lascia mai il telefono.
- Ascolto dall'app: decifra in un WAV temporaneo, cancellato a fine ascolto.
- Ascolto su PC: Impostazioni → Registrazione → "Mostra chiave", poi
  `cargo run --release --bin dialer-decrypt -- <chiave-hex> file.rdrec uscita.<wav|mp3|aac|opus|amr>`.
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

## Aggiornamenti senza store (Obtainium)

Ogni compilazione sul ramo `main` pubblica APK e modulo Magisk nella pagina
Releases, con un numero di versione crescente.

1. Installa [Obtainium](https://github.com/ImranR98/Obtainium) (open source, anche su F-Droid).
2. In Obtainium: Aggiungi app → `https://github.com/alessandrodpelle-maker/dialer-privato`.
3. Installa da Obtainium (non aprendo l'APK dal browser): così Android 13+ non
   blocca l'attivazione del connettore di registrazione ("impostazioni con limitazioni").

Obtainium controlla le Releases e aggiorna l'app; il dialer non ha bisogno di
Internet. Anche installata come app di sistema (modulo Magisk) l'aggiornamento
funziona, perché la firma è la stessa.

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

I dati delle attività commerciali sono © contributori di OpenStreetMap e sono
disponibili con licenza Open Database License (ODbL):
<https://www.openstreetmap.org/copyright>.

## Prossimi passi possibili

- Conferenze (unisci chiamate) e dettagli della chiamata.
- Registrazione automatica solo per alcuni contatti.
