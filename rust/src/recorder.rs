//! Sessione di registrazione: i campioni PCM arrivano in un ring buffer
//! lock-free (dal callback AAudio in modalità "stock", oppure da Kotlin via
//! JNI in modalità "root") e un thread separato li cifra su disco.
//! Nessun suono viene mai riprodotto: si cattura soltanto.

use crate::crypto::{AudioFormat, CryptoError, EncryptedWriter};
use rtrb::{Consumer, Producer, RingBuffer};
use std::fs::{File, OpenOptions};
use std::io::BufWriter;
use std::path::Path;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::Arc;
use std::thread::JoinHandle;
use std::time::Duration;

/// 4 secondi di margine a 48 kHz.
const RING_CAPACITY: usize = 48_000 * 4;

pub struct Session {
    producer: Option<Producer<i16>>,
    stop: Arc<AtomicBool>,
    dropped: Arc<AtomicU64>,
    writer: Option<JoinHandle<Result<u64, CryptoError>>>,
    #[cfg(target_os = "android")]
    stream: Option<SendStream>,
}

/// AAudio consente start/stop/close da qualsiasi thread diverso dal callback,
/// quindi il handle può stare dietro il Mutex globale.
#[cfg(target_os = "android")]
struct SendStream(ndk::audio::AudioStream);
#[cfg(target_os = "android")]
unsafe impl Send for SendStream {}

pub struct Stats {
    pub samples: u64,
    pub dropped: u64,
}

impl Session {
    /// Crea il file cifrato e avvia il thread di scrittura.
    /// I campioni vanno poi forniti con [`Session::push`] o da AAudio.
    pub fn start(path: &Path, key: &[u8], fmt: AudioFormat) -> Result<Self, CryptoError> {
        let file = OpenOptions::new().write(true).create_new(true).open(path)?;
        let writer = EncryptedWriter::new(BufWriter::new(file), key, fmt)?;
        let (producer, consumer) = RingBuffer::<i16>::new(RING_CAPACITY);
        let stop = Arc::new(AtomicBool::new(false));
        let handle = {
            let stop = stop.clone();
            std::thread::Builder::new()
                .name("rec-writer".into())
                .spawn(move || writer_loop(writer, consumer, stop))?
        };
        Ok(Self {
            producer: Some(producer),
            stop,
            dropped: Arc::new(AtomicU64::new(0)),
            writer: Some(handle),
            #[cfg(target_os = "android")]
            stream: None,
        })
    }

    /// Accoda campioni (modalità root: AudioRecord VOICE_CALL in Kotlin).
    pub fn push(&mut self, samples: &[i16]) {
        if let Some(p) = self.producer.as_mut() {
            push_into(p, samples, &self.dropped);
        }
    }

    /// Modalità stock: cattura il microfono direttamente da Rust con AAudio.
    #[cfg(target_os = "android")]
    pub fn attach_aaudio(&mut self, fmt: AudioFormat, preset: i32) -> Result<(), String> {
        use ndk::audio::*;
        let mut producer = self.producer.take().ok_or("sessione già collegata")?;
        let dropped = self.dropped.clone();
        let channels = fmt.channels as usize;
        let preset = match preset {
            1 => AudioInputPreset::VoiceCommunication,
            2 => AudioInputPreset::Unprocessed,
            3 => AudioInputPreset::Generic,
            _ => AudioInputPreset::VoiceRecognition,
        };
        let stream = AudioStreamBuilder::new()
            .map_err(|e| e.to_string())?
            .direction(AudioDirection::Input)
            .sharing_mode(AudioSharingMode::Shared)
            .sample_rate(fmt.sample_rate as i32)
            .channel_count(fmt.channels as i32)
            .format(AudioFormat::PCM_I16)
            .input_preset(preset)
            .data_callback(Box::new(move |_s, data, frames| {
                let n = frames.max(0) as usize * channels;
                // SAFETY: AAudio garantisce `frames * canali` campioni i16 validi in `data`.
                let samples = unsafe { std::slice::from_raw_parts(data as *const i16, n) };
                push_into(&mut producer, samples, &dropped);
                AudioCallbackResult::Continue
            }))
            .open_stream()
            .map_err(|e| e.to_string())?;
        stream.request_start().map_err(|e| e.to_string())?;
        self.stream = Some(SendStream(stream));
        Ok(())
    }

    /// Ferma la cattura, svuota il buffer e chiude il file.
    pub fn stop(mut self) -> Result<Stats, CryptoError> {
        #[cfg(target_os = "android")]
        if let Some(s) = self.stream.take() {
            let _ = s.0.request_stop();
            drop(s);
        }
        self.producer = None;
        self.stop.store(true, Ordering::Release);
        let samples = match self.writer.take() {
            Some(h) => h.join().map_err(|_| CryptoError::Truncated)??,
            None => 0,
        };
        Ok(Stats { samples, dropped: self.dropped.load(Ordering::Relaxed) })
    }
}

fn push_into(p: &mut Producer<i16>, samples: &[i16], dropped: &AtomicU64) {
    let n = samples.len().min(p.slots());
    if let Ok(mut chunk) = p.write_chunk_uninit(n) {
        let (a, b) = chunk.as_mut_slices();
        let split = a.len();
        for (dst, src) in a.iter_mut().zip(&samples[..split]) {
            dst.write(*src);
        }
        for (dst, src) in b.iter_mut().zip(&samples[split..n]) {
            dst.write(*src);
        }
        // SAFETY: tutti gli `n` slot sono stati inizializzati qui sopra.
        unsafe { chunk.commit_all() };
    }
    if n < samples.len() {
        dropped.fetch_add((samples.len() - n) as u64, Ordering::Relaxed);
    }
}

fn writer_loop(
    mut writer: EncryptedWriter<BufWriter<File>>,
    mut consumer: Consumer<i16>,
    stop: Arc<AtomicBool>,
) -> Result<u64, CryptoError> {
    let mut total = 0u64;
    let mut scratch: Vec<i16> = Vec::with_capacity(8192);
    loop {
        let finishing = stop.load(Ordering::Acquire);
        let avail = consumer.slots();
        if avail > 0 {
            if let Ok(chunk) = consumer.read_chunk(avail.min(8192)) {
                let (a, b) = chunk.as_slices();
                scratch.clear();
                scratch.extend_from_slice(a);
                scratch.extend_from_slice(b);
                chunk.commit_all();
                writer.write_pcm(&scratch)?;
                total += scratch.len() as u64;
                continue;
            }
        }
        if finishing {
            break;
        }
        std::thread::sleep(Duration::from_millis(20));
    }
    let mut file = writer.finish()?;
    use std::io::Write;
    file.flush()?;
    file.get_ref().sync_all()?;
    Ok(total)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::crypto::decrypt_to_wav;

    #[test]
    fn sessione_push_e_decifra() {
        let dir = std::env::temp_dir().join(format!("rd-test-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let path = dir.join("a.rdrec");
        let _ = std::fs::remove_file(&path);
        let key = [9u8; 32];
        let fmt = AudioFormat { sample_rate: 16000, channels: 1 };
        let mut s = Session::start(&path, &key, fmt).unwrap();
        let pcm: Vec<i16> = (0..50_000).map(|i| i as i16).collect();
        for c in pcm.chunks(160) {
            s.push(c);
        }
        let stats = s.stop().unwrap();
        assert_eq!(stats.samples, 50_000);
        let (n, complete) =
            decrypt_to_wav(File::open(&path).unwrap(), Vec::new(), &key, false).unwrap();
        assert!(complete);
        assert_eq!(n, 50_000);
        std::fs::remove_dir_all(&dir).unwrap();
    }
}
