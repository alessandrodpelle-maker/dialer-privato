//! Funzioni JNI esposte alla classe `org.privatedialer.NativeCore`.
//! Ogni ingresso intercetta i panic, così un errore in Rust non chiude il dialer
//! durante una chiamata.

use crate::codec::{Codec, EncoderConfig};
use crate::crypto::{decrypt_to_file, read_format};
use crate::recorder::Session;
use crate::{phone, t9};
use jni::objects::{JByteArray, JClass, JShortArray, JString};
use jni::sys::{jboolean, jint, jintArray, jlong, jstring, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;
use std::cell::RefCell;
use std::ffi::CString;
use std::fs::File;
use std::io::BufWriter;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::path::PathBuf;
use std::sync::Mutex;
use zeroize::Zeroizing;

static SESSION: Mutex<Option<Session>> = Mutex::new(None);
static LAST_PEAK: std::sync::atomic::AtomicI32 = std::sync::atomic::AtomicI32::new(-1);

thread_local! {
    static PCM_BUF: RefCell<Vec<i16>> = const { RefCell::new(Vec::new()) };
}

fn log(msg: &str) {
    let tag = CString::new("dialer_core").unwrap();
    let text = CString::new(msg.replace('\0', "")).unwrap();
    unsafe {
        android_log_sys::__android_log_write(
            android_log_sys::LogPriority::INFO as i32,
            tag.as_ptr(),
            text.as_ptr(),
        );
    }
}

fn guard<T>(default: T, f: impl FnOnce() -> T) -> T {
    catch_unwind(AssertUnwindSafe(f)).unwrap_or_else(|_| {
        log("panic intercettato in dialer_core");
        default
    })
}

fn jstr(env: &mut JNIEnv, s: &JString) -> String {
    env.get_string(s).map(Into::into).unwrap_or_default()
}

fn out_str(env: &mut JNIEnv, s: &str) -> jstring {
    env.new_string(s).map(|j| j.into_raw()).unwrap_or(std::ptr::null_mut())
}

fn key_bytes(env: &mut JNIEnv, key: &JByteArray) -> Zeroizing<Vec<u8>> {
    Zeroizing::new(env.convert_byte_array(key).unwrap_or_default())
}

/// Avvia la registrazione.
/// - `key` null → file in chiaro; altrimenti cifrato con XChaCha20-Poly1305.
/// - `useAaudio = true` → modalità stock (microfono da Rust); `false` → modalità
///   root, i campioni arrivano con `pushPcm`.
/// - `codec`: 0 WAV, 1 MP3, 2 AAC, 3 Opus, 4 AMR-NB, 5 AMR-WB; `bitrate` in bit/s.
///
/// Restituisce `null` se va tutto bene, altrimenti il messaggio d'errore.
#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_org_privatedialer_NativeCore_startRecording<'l>(
    mut env: JNIEnv<'l>,
    _c: JClass<'l>,
    path: JString<'l>,
    key: JByteArray<'l>,
    sample_rate: jint,
    channels: jint,
    use_aaudio: jboolean,
    preset: jint,
    codec: jint,
    bitrate: jint,
    quality: jint,
) -> jstring {
    let res: Result<(), String> = guard(Err("panic".into()), || {
        let path = PathBuf::from(jstr(&mut env, &path));
        let key = if key.is_null() { None } else { Some(key_bytes(&mut env, &key)) };
        let codec = Codec::from_u8(codec as u8).ok_or("formato sconosciuto")?;
        let cfg = EncoderConfig {
            codec,
            sample_rate: codec.fix_sample_rate(sample_rate.max(8000) as u32),
            channels: channels.clamp(1, 2) as u8,
            bitrate: bitrate.max(4750) as u32,
            quality: quality.clamp(0, 9) as u8,
        };
        let mut slot = SESSION.lock().map_err(|_| "lock")?;
        if slot.is_some() {
            return Err("registrazione già in corso".into());
        }
        let mut s = Session::start(&path, key.as_deref().map(|k| &k[..]), cfg).map_err(|e| e.to_string())?;
        if use_aaudio == JNI_TRUE {
            if let Err(e) = s.attach_aaudio(cfg.sample_rate, cfg.channels, preset) {
                let _ = s.stop();
                let _ = std::fs::remove_file(&path);
                return Err(format!("AAudio: {e}"));
            }
        }
        *slot = Some(s);
        log(&format!("registrazione avviata: {:?} {} Hz", cfg.codec, cfg.sample_rate));
        Ok(())
    });
    match res {
        Ok(()) => std::ptr::null_mut(),
        Err(e) => out_str(&mut env, &e),
    }
}

/// Frequenza effettiva usata per un formato (per configurare AudioRecord in modalità root).
#[no_mangle]
pub extern "system" fn Java_org_privatedialer_NativeCore_effectiveSampleRate<'l>(
    _env: JNIEnv<'l>,
    _c: JClass<'l>,
    codec: jint,
    wanted: jint,
) -> jint {
    Codec::from_u8(codec as u8).map(|c| c.fix_sample_rate(wanted.max(8000) as u32) as jint).unwrap_or(16000)
}

/// Codec di un file cifrato (0..5) oppure -1 se non è un file .rdrec valido.
#[no_mangle]
pub extern "system" fn Java_org_privatedialer_NativeCore_recordingCodec<'l>(
    mut env: JNIEnv<'l>,
    _c: JClass<'l>,
    path: JString<'l>,
) -> jint {
    let path = jstr(&mut env, &path);
    guard(-1, || {
        File::open(&path)
            .ok()
            .and_then(|f| read_format(std::io::BufReader::new(f)).ok())
            .map(|f| f.codec as jint)
            .unwrap_or(-1)
    })
}

/// Estensione del file decifrato per un codec ("wav", "mp3", …).
#[no_mangle]
pub extern "system" fn Java_org_privatedialer_NativeCore_codecExtension<'l>(
    mut env: JNIEnv<'l>,
    _c: JClass<'l>,
    codec: jint,
) -> jstring {
    let ext = Codec::from_u8(codec as u8).map(|c| c.extension()).unwrap_or("bin");
    out_str(&mut env, ext)
}

#[no_mangle]
pub extern "system" fn Java_org_privatedialer_NativeCore_pushPcm<'l>(
    env: JNIEnv<'l>,
    _c: JClass<'l>,
    data: JShortArray<'l>,
    len: jint,
) {
    guard((), || {
        let len = len.max(0) as usize;
        PCM_BUF.with(|b| {
            let mut buf = b.borrow_mut();
            buf.resize(len, 0);
            if env.get_short_array_region(&data, 0, &mut buf[..]).is_ok() {
                if let Ok(mut slot) = SESSION.lock() {
                    if let Some(s) = slot.as_mut() {
                        s.push(&buf);
                    }
                }
            }
        });
    })
}

/// Ferma la registrazione; restituisce i campioni scritti o -1 in caso d'errore.
#[no_mangle]
pub extern "system" fn Java_org_privatedialer_NativeCore_stopRecording<'l>(
    _env: JNIEnv<'l>,
    _c: JClass<'l>,
) -> jlong {
    guard(-1, || {
        let session = SESSION.lock().ok().and_then(|mut s| s.take());
        match session.map(Session::stop) {
            Some(Ok(st)) => {
                LAST_PEAK.store(st.peak as i32, std::sync::atomic::Ordering::Relaxed);
                log(&format!("registrazione chiusa: {} campioni, {} persi, picco {}", st.samples, st.dropped, st.peak));
                st.samples as jlong
            }
            Some(Err(e)) => {
                log(&format!("errore chiusura: {e}"));
                -1
            }
            None => -1,
        }
    })
}

/// Picco dell'ultima registrazione chiusa (0..32767), -1 se non disponibile.
#[no_mangle]
pub extern "system" fn Java_org_privatedialer_NativeCore_lastPeak<'l>(
    _env: JNIEnv<'l>,
    _c: JClass<'l>,
) -> jint {
    LAST_PEAK.load(std::sync::atomic::Ordering::Relaxed)
}

#[no_mangle]
pub extern "system" fn Java_org_privatedialer_NativeCore_isRecording<'l>(
    _env: JNIEnv<'l>,
    _c: JClass<'l>,
) -> jboolean {
    let on = SESSION.lock().map(|s| s.is_some()).unwrap_or(false);
    if on { JNI_TRUE } else { JNI_FALSE }
}

/// Decifra in un file audio temporaneo (per l'ascolto). `null` = ok.
#[no_mangle]
pub extern "system" fn Java_org_privatedialer_NativeCore_decryptToWav<'l>(
    mut env: JNIEnv<'l>,
    _c: JClass<'l>,
    input: JString<'l>,
    output: JString<'l>,
    key: JByteArray<'l>,
) -> jstring {
    let res: Result<(), String> = guard(Err("panic".into()), || {
        let input = jstr(&mut env, &input);
        let output = jstr(&mut env, &output);
        let key = key_bytes(&mut env, &key);
        let inp = File::open(&input).map_err(|e| e.to_string())?;
        let out = File::create(&output).map_err(|e| e.to_string())?;
        decrypt_to_file(std::io::BufReader::new(inp), BufWriter::new(out), &key, true)
            .map(|_| ())
            .map_err(|e| e.to_string())
    });
    match res {
        Ok(()) => std::ptr::null_mut(),
        Err(e) => out_str(&mut env, &e),
    }
}

/// Ricifra una registrazione con la chiave di questo telefono (importazione). null = riuscito.
#[no_mangle]
pub extern "system" fn Java_org_privatedialer_NativeCore_rekeyRecording<'l>(
    mut env: JNIEnv<'l>,
    _c: JClass<'l>,
    input: JString<'l>,
    output: JString<'l>,
    old_key: JByteArray<'l>,
    new_key: JByteArray<'l>,
) -> jstring {
    let res: Result<(), String> = guard(Err("panic".into()), || {
        let input = jstr(&mut env, &input);
        let output = jstr(&mut env, &output);
        let old_key = key_bytes(&mut env, &old_key);
        let new_key = key_bytes(&mut env, &new_key);
        let inp = File::open(&input).map_err(|e| e.to_string())?;
        let out = File::create(&output).map_err(|e| e.to_string())?;
        crate::crypto::rekey(std::io::BufReader::new(inp), BufWriter::new(out), &old_key, &new_key)
            .map(|_| ())
            .map_err(|e| e.to_string())
    });
    match res {
        Ok(()) => std::ptr::null_mut(),
        Err(e) => out_str(&mut env, &e),
    }
}

#[no_mangle]
pub extern "system" fn Java_org_privatedialer_NativeCore_normalize<'l>(
    mut env: JNIEnv<'l>,
    _c: JClass<'l>,
    raw: JString<'l>,
) -> jstring {
    let s = jstr(&mut env, &raw);
    let n = guard(String::new(), || phone::normalize(&s));
    out_str(&mut env, &n)
}

#[no_mangle]
pub extern "system" fn Java_org_privatedialer_NativeCore_fromPasted<'l>(
    mut env: JNIEnv<'l>,
    _c: JClass<'l>,
    raw: JString<'l>,
) -> jstring {
    let s = jstr(&mut env, &raw);
    let n = guard(String::new(), || phone::from_pasted(&s));
    out_str(&mut env, &n)
}

#[no_mangle]
pub extern "system" fn Java_org_privatedialer_NativeCore_sameNumber<'l>(
    mut env: JNIEnv<'l>,
    _c: JClass<'l>,
    a: JString<'l>,
    b: JString<'l>,
) -> jboolean {
    let (a, b) = (jstr(&mut env, &a), jstr(&mut env, &b));
    if guard(false, || phone::same_number(&a, &b)) { JNI_TRUE } else { JNI_FALSE }
}

/// Punteggio T9 (0..3) oppure -1 se il contatto non corrisponde.
#[no_mangle]
pub extern "system" fn Java_org_privatedialer_NativeCore_t9Score<'l>(
    mut env: JNIEnv<'l>,
    _c: JClass<'l>,
    query: JString<'l>,
    name: JString<'l>,
    number: JString<'l>,
) -> jint {
    let (q, n, num) = (jstr(&mut env, &query), jstr(&mut env, &name), jstr(&mut env, &number));
    guard(-1, || t9::score(&q, &n, &num).map(i32::from).unwrap_or(-1))
}

#[no_mangle]
pub extern "system" fn Java_org_privatedialer_NativeCore_recordingFileName<'l>(
    mut env: JNIEnv<'l>,
    _c: JClass<'l>,
    number: JString<'l>,
    unix_ms: jlong,
    incoming: jboolean,
) -> jstring {
    let n = jstr(&mut env, &number);
    let name = guard(format!("{unix_ms}.rdrec"), || {
        phone::recording_file_name(&n, unix_ms, incoming == JNI_TRUE)
    });
    out_str(&mut env, &name)
}

/// Filtro spam: 0 consenti, 1 nascosto, 2 sconosciuto, 3 in lista, 4 estero, 5 call center.
#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_org_privatedialer_NativeCore_spamVerdict<'l>(
    mut env: JNIEnv<'l>,
    _c: JClass<'l>,
    number: JString<'l>,
    in_contacts: jboolean,
    hidden: jboolean,
    block_hidden: jboolean,
    block_unknown: jboolean,
    block_foreign: jboolean,
    foreign_allowed: JString<'l>,
    block_telemarketing: jboolean,
    home_cc: JString<'l>,
    block_list: JString<'l>,
    allow_list: JString<'l>,
) -> jint {
    let number = jstr(&mut env, &number);
    let rules = crate::spam::Rules {
        block_hidden: block_hidden == JNI_TRUE,
        block_unknown: block_unknown == JNI_TRUE,
        block_foreign: block_foreign == JNI_TRUE,
        foreign_allowed: jstr(&mut env, &foreign_allowed)
            .split([',', ' ', '\n'])
            .filter(|c| !c.trim().is_empty())
            .map(str::to_string)
            .collect(),
        block_telemarketing: block_telemarketing == JNI_TRUE,
        home_cc: jstr(&mut env, &home_cc),
        block_list: crate::spam::Rules::parse_list(&jstr(&mut env, &block_list)),
        allow_list: crate::spam::Rules::parse_list(&jstr(&mut env, &allow_list)),
    };
    guard(0, || {
        crate::spam::verdict(&number, in_contacts == JNI_TRUE, hidden == JNI_TRUE, &rules) as jint
    })
}

/// "Sospetto spam" nei Recenti: un carattere per numero ('1' sospetto, '0' no), numeri uno per riga.
#[no_mangle]
pub extern "system" fn Java_org_privatedialer_NativeCore_spamSuspects<'l>(
    mut env: JNIEnv<'l>,
    _c: JClass<'l>,
    numbers: JString<'l>,
    block_telemarketing: jboolean,
    home_cc: JString<'l>,
    block_list: JString<'l>,
    allow_list: JString<'l>,
) -> jstring {
    let numbers = jstr(&mut env, &numbers);
    let rules = crate::spam::Rules {
        block_telemarketing: block_telemarketing == JNI_TRUE,
        home_cc: jstr(&mut env, &home_cc),
        block_list: crate::spam::Rules::parse_list(&jstr(&mut env, &block_list)),
        allow_list: crate::spam::Rules::parse_list(&jstr(&mut env, &allow_list)),
        ..Default::default()
    };
    let out = guard(String::new(), || {
        let list: Vec<&str> = numbers.split('\n').collect();
        crate::spam::suspects(&list, &rules).iter().map(|&b| if b { '1' } else { '0' }).collect()
    });
    out_str(&mut env, &out)
}

/// Numero italiano a sovrapprezzo (89x, 12xy): il dialer chiede conferma prima di chiamarlo.
#[no_mangle]
pub extern "system" fn Java_org_privatedialer_NativeCore_premiumRate<'l>(
    mut env: JNIEnv<'l>,
    _c: JClass<'l>,
    number: JString<'l>,
    home_cc: JString<'l>,
) -> jboolean {
    let (n, cc) = (jstr(&mut env, &number), jstr(&mut env, &home_cc));
    if guard(false, || crate::premium::is_premium(&n, &cc)) { JNI_TRUE } else { JNI_FALSE }
}

/// Valida uno schema di blocco (per l'editor delle regole).
#[no_mangle]
pub extern "system" fn Java_org_privatedialer_NativeCore_matchesPattern<'l>(
    mut env: JNIEnv<'l>,
    _c: JClass<'l>,
    pattern: JString<'l>,
    number: JString<'l>,
    home_cc: JString<'l>,
) -> jboolean {
    let (p, n, cc) = (jstr(&mut env, &pattern), jstr(&mut env, &number), jstr(&mut env, &home_cc));
    if guard(false, || crate::spam::matches_cc(&p, &n, &cc)) { JNI_TRUE } else { JNI_FALSE }
}

/// Indice del database delle attività in memoria (si ricarica se cambia il file).
static AZIENDE: Mutex<Option<((i64, i64), crate::aziende::Index)>> = Mutex::new(None);

/// Nome dell'attività per un numero, dal database incluso nell'APK (asset non compresso).
/// `fd`/`offset`/`length` vengono da un AssetFileDescriptor: si legge con pread, senza copie.
#[no_mangle]
pub extern "system" fn Java_org_privatedialer_NativeCore_businessName<'l>(
    mut env: JNIEnv<'l>,
    _c: JClass<'l>,
    fd: jint,
    offset: jlong,
    length: jlong,
    number: JString<'l>,
    cc: JString<'l>,
) -> jstring {
    use std::mem::ManuallyDrop;
    use std::os::unix::fs::FileExt;
    use std::os::unix::io::FromRawFd;
    let (number, cc) = (jstr(&mut env, &number), jstr(&mut env, &cc));
    let found = guard(None, || {
        if fd < 0 || offset < 0 || length <= 0 {
            return None;
        }
        let key = crate::aziende::key(&number, &cc)?;
        // SAFETY: il descrittore resta di proprietà di Kotlin; ManuallyDrop evita di chiuderlo.
        let file = ManuallyDrop::new(unsafe { File::from_raw_fd(fd) });
        let read_at = |off: u64, buf: &mut [u8]| -> std::io::Result<()> {
            if off + buf.len() as u64 > length as u64 {
                return Err(std::io::ErrorKind::UnexpectedEof.into());
            }
            file.read_exact_at(buf, offset as u64 + off)
        };
        let mut slot = AZIENDE.lock().ok()?;
        if slot.as_ref().map(|(id, _)| *id) != Some((offset, length)) {
            *slot = Some(((offset, length), crate::aziende::read_index(&read_at).ok()?));
        }
        let (_, index) = slot.as_ref()?;
        crate::aziende::lookup(index, &read_at, key)
    });
    match found.and_then(|s| env.new_string(s).ok()) {
        Some(s) => s.into_raw(),
        None => std::ptr::null_mut(),
    }
}

/// Rubrica per la ricerca dal tastierino, preparata una volta a ogni caricamento.
static T9_INDEX: Mutex<Option<t9::Index>> = Mutex::new(None);

/// `contacts`: righe "nome\u{1}numero" separate da '\n', nell'ordine dell'elenco Kotlin.
#[no_mangle]
pub extern "system" fn Java_org_privatedialer_NativeCore_t9SetContacts<'l>(
    mut env: JNIEnv<'l>,
    _c: JClass<'l>,
    contacts: JString<'l>,
) {
    let all = jstr(&mut env, &contacts);
    guard((), || {
        let idx = t9::Index::new(all.split('\n').filter(|l| !l.is_empty()).map(|l| l.split_once('\u{1}').unwrap_or((l, ""))));
        if let Ok(mut g) = T9_INDEX.lock() {
            *g = Some(idx);
        }
    })
}

/// Punteggi T9 di tutta la rubrica in una sola chiamata (-1 = nessuna corrispondenza).
#[no_mangle]
pub extern "system" fn Java_org_privatedialer_NativeCore_t9ScoreAll<'l>(
    mut env: JNIEnv<'l>,
    _c: JClass<'l>,
    query: JString<'l>,
) -> jintArray {
    let q = jstr(&mut env, &query);
    let scores = guard(Vec::new(), || {
        T9_INDEX.lock().ok().and_then(|g| g.as_ref().map(|i| i.scores(&q))).unwrap_or_default()
    });
    let Ok(arr) = env.new_int_array(scores.len() as i32) else { return std::ptr::null_mut() };
    if env.set_int_array_region(&arr, 0, &scores).is_err() {
        return std::ptr::null_mut();
    }
    arr.into_raw()
}

/// Non disturbare programmato: fascia attiva? (vedi quiet.rs)
#[no_mangle]
pub extern "system" fn Java_org_privatedialer_NativeCore_quietActive<'l>(
    _env: JNIEnv<'l>,
    _c: JClass<'l>,
    now_min: jint,
    weekday: jint,
    from: jint,
    to: jint,
    days: jint,
) -> jboolean {
    let ok = guard(false, || {
        crate::quiet::active(now_min.max(0) as u32, weekday.max(0) as u32, from.max(0) as u32, to.max(0) as u32, days.max(0) as u32)
    });
    if ok { JNI_TRUE } else { JNI_FALSE }
}
