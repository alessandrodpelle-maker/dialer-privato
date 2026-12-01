//! Funzioni JNI esposte alla classe `org.privatedialer.NativeCore`.
//! Ogni ingresso intercetta i panic, così un errore in Rust non chiude il dialer
//! durante una chiamata.

use crate::crypto::{decrypt_to_wav, AudioFormat};
use crate::recorder::Session;
use crate::{phone, t9};
use jni::objects::{JByteArray, JClass, JShortArray, JString};
use jni::sys::{jboolean, jint, jlong, jstring, JNI_FALSE, JNI_TRUE};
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

/// Avvia la registrazione. `useAaudio = true` → modalità stock (microfono da Rust);
/// `false` → modalità root, i campioni arrivano con `pushPcm`.
/// Restituisce `null` se va tutto bene, altrimenti il messaggio d'errore.
#[no_mangle]
pub extern "system" fn Java_org_privatedialer_NativeCore_startRecording<'l>(
    mut env: JNIEnv<'l>,
    _c: JClass<'l>,
    path: JString<'l>,
    key: JByteArray<'l>,
    sample_rate: jint,
    channels: jint,
    use_aaudio: jboolean,
    preset: jint,
) -> jstring {
    let res: Result<(), String> = guard(Err("panic".into()), || {
        let path = PathBuf::from(jstr(&mut env, &path));
        let key = key_bytes(&mut env, &key);
        let fmt = AudioFormat { sample_rate: sample_rate as u32, channels: channels as u8 };
        let mut slot = SESSION.lock().map_err(|_| "lock")?;
        if slot.is_some() {
            return Err("registrazione già in corso".into());
        }
        let mut s = Session::start(&path, &key, fmt).map_err(|e| e.to_string())?;
        if use_aaudio == JNI_TRUE {
            if let Err(e) = s.attach_aaudio(fmt, preset) {
                let _ = s.stop();
                let _ = std::fs::remove_file(&path);
                return Err(format!("AAudio: {e}"));
            }
        }
        *slot = Some(s);
        log("registrazione avviata");
        Ok(())
    });
    match res {
        Ok(()) => std::ptr::null_mut(),
        Err(e) => out_str(&mut env, &e),
    }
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
                log(&format!("registrazione chiusa: {} campioni, {} persi", st.samples, st.dropped));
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

#[no_mangle]
pub extern "system" fn Java_org_privatedialer_NativeCore_isRecording<'l>(
    _env: JNIEnv<'l>,
    _c: JClass<'l>,
) -> jboolean {
    let on = SESSION.lock().map(|s| s.is_some()).unwrap_or(false);
    if on { JNI_TRUE } else { JNI_FALSE }
}

/// Decifra in un WAV temporaneo (per l'ascolto). `null` = ok.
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
        decrypt_to_wav(std::io::BufReader::new(inp), BufWriter::new(out), &key, true)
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
