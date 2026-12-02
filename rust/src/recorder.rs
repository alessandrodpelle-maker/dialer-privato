//! Sessione di registrazione: i campioni PCM arrivano in un ring buffer
//! lock-free (dal callback AAudio in modalità "stock", oppure da Kotlin via
//! JNI in modalità "root"); un thread separato li codifica (WAV, MP3, AAC,
//! Opus, AMR) e li scrive su disco, cifrati o in chiaro.
//! Nessun suono viene mai riprodotto: si cattura soltanto.

use crate::codec::{self, Codec, EncoderConfig};
use crate::crypto::{wav_header, AudioFormat, CryptoError, EncryptedWriter};
use rtrb::{Consumer, Producer, RingBuffer};
use std::fs::{File, OpenOptions};
use std::io::{BufWriter, Seek, SeekFrom, Write};
use std::path::Path;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{mpsc, Arc};
use std::thread::JoinHandle;
use std::time::Duration;
use zeroize::Zeroizing;

/// 4 secondi di margine a 48 kHz stereo.
const RING_CAPACITY: usize = 48_000 * 2 * 4;

#[derive(Debug, thiserror::Error)]
pub enum RecError {
    #[error(transparent)]
    Crypto(#[from] CryptoError),
    #[error("I/O: {0}")]
    Io(#[from] std::io::Error),
    #[error("codifica: {0}")]
    Codec(String),
}

pub struct Session {
    producer: Option<Producer<i16>>,
    stop: Arc<AtomicBool>,
    dropped: Arc<AtomicU64>,
    writer: Option<JoinHandle<Result<(u64, u16), RecError>>>,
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
    /// Picco assoluto dei campioni (0..=32767): 0 o quasi = registrazione muta.
    pub peak: u16,
}

enum Sink {
    Encrypted(EncryptedWriter<BufWriter<File>>),
    Plain { out: BufWriter<File>, wav: Option<AudioFormat>, written: u64 },
}

impl Sink {
    fn write(&mut self, data: &[u8]) -> Result<(), RecError> {
        if data.is_empty() {
            return Ok(());
        }
        match self {
            Sink::Encrypted(w) => w.write_bytes(data)?,
            Sink::Plain { out, written, .. } => {
                out.write_all(data)?;
                *written += data.len() as u64;
            }
        }
        Ok(())
    }

    fn finish(self) -> Result<(), RecError> {
        let mut out = match self {
            Sink::Encrypted(w) => w.finish()?,
            Sink::Plain { mut out, wav, written } => {
                if let Some(fmt) = wav {
                    out.seek(SeekFrom::Start(0))?;
                    out.write_all(&wav_header(fmt, written.min(u32::MAX as u64) as u32))?;
                }
                out
            }
        };
        out.flush()?;
        out.get_ref().sync_all()?;
        Ok(())
    }
}

impl Session {
    /// Crea il file e avvia il thread di codifica/scrittura.
    /// `key = None` → file in chiaro, riproducibile direttamente.
    pub fn start(path: &Path, key: Option<&[u8]>, cfg: EncoderConfig) -> Result<Self, RecError> {
        let file = OpenOptions::new().write(true).create_new(true).open(path)?;
        let fmt = AudioFormat { sample_rate: cfg.sample_rate, channels: cfg.channels, codec: cfg.codec as u8 };
        let mut out = BufWriter::new(file);
        let sink = match key {
            Some(k) => Sink::Encrypted(EncryptedWriter::new(out, k, fmt)?),
            None => {
                let wav = (cfg.codec == Codec::Pcm).then_some(fmt);
                if let Some(f) = wav {
                    out.write_all(&wav_header(f, 0))?;
                }
                Sink::Plain { out, wav, written: 0 }
            }
        };
        let (producer, consumer) = RingBuffer::<i16>::new(RING_CAPACITY);
        let stop = Arc::new(AtomicBool::new(false));
        let (ready_tx, ready_rx) = mpsc::channel::<Result<(), String>>();
        let handle = {
            let stop = stop.clone();
            std::thread::Builder::new()
                .name("rec-writer".into())
                .spawn(move || writer_loop(cfg, sink, consumer, stop, ready_tx))?
        };
        // L'encoder (es. MediaCodec) nasce nel thread che lo usa: attendiamo l'esito.
        match ready_rx.recv_timeout(Duration::from_secs(5)) {
            Ok(Ok(())) => {}
            Ok(Err(e)) => {
                let _ = handle.join();
                let _ = std::fs::remove_file(path);
                return Err(RecError::Codec(e));
            }
            Err(_) => {
                stop.store(true, Ordering::Release);
                let _ = std::fs::remove_file(path);
                return Err(RecError::Codec("encoder non risponde".into()));
            }
        }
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
    pub fn attach_aaudio(&mut self, sample_rate: u32, channels: u8, preset: i32) -> Result<(), String> {
        use ndk::audio::*;
        let mut producer = self.producer.take().ok_or("sessione già collegata")?;
        let dropped = self.dropped.clone();
        let ch = channels as usize;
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
            .sample_rate(sample_rate as i32)
            .channel_count(channels as i32)
            .format(AudioFormat::PCM_I16)
            .input_preset(preset)
            .data_callback(Box::new(move |_s, data, frames| {
                let n = frames.max(0) as usize * ch;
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
    pub fn stop(mut self) -> Result<Stats, RecError> {
        #[cfg(target_os = "android")]
        if let Some(s) = self.stream.take() {
            let _ = s.0.request_stop();
            drop(s);
        }
        self.producer = None;
        self.stop.store(true, Ordering::Release);
        let (samples, peak) = match self.writer.take() {
            Some(h) => h.join().map_err(|_| RecError::Codec("thread di scrittura terminato".into()))??,
            None => (0, 0),
        };
        Ok(Stats { samples, dropped: self.dropped.load(Ordering::Relaxed), peak })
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
    cfg: EncoderConfig,
    mut sink: Sink,
    mut consumer: Consumer<i16>,
    stop: Arc<AtomicBool>,
    ready: mpsc::Sender<Result<(), String>>,
) -> Result<(u64, u16), RecError> {
    let mut encoded = Zeroizing::new(Vec::<u8>::with_capacity(64 * 1024));
    let mut encoder = match codec::create(&cfg) {
        Ok(mut e) => {
            if let Err(err) = e.header(&mut encoded) {
                let _ = ready.send(Err(err.0));
                return Ok((0, 0));
            }
            let _ = ready.send(Ok(()));
            e
        }
        Err(err) => {
            let _ = ready.send(Err(err.0));
            return Ok((0, 0));
        }
    };
    sink.write(&encoded)?;
    encoded.clear();

    let mut total = 0u64;
    let mut peak = 0u16;
    let mut scratch: Vec<i16> = Vec::with_capacity(16384);
    loop {
        let finishing = stop.load(Ordering::Acquire);
        let avail = consumer.slots();
        if avail > 0 {
            if let Ok(chunk) = consumer.read_chunk(avail.min(16384)) {
                let (a, b) = chunk.as_slices();
                scratch.clear();
                scratch.extend_from_slice(a);
                scratch.extend_from_slice(b);
                chunk.commit_all();
                peak = scratch.iter().fold(peak, |m, s| m.max(s.unsigned_abs()));
                encoder.encode(&scratch, &mut encoded).map_err(|e| RecError::Codec(e.0))?;
                sink.write(&encoded)?;
                encoded.clear();
                total += scratch.len() as u64;
                continue;
            }
        }
        if finishing {
            break;
        }
        // 100 ms: 10 risvegli al secondo bastano (il buffer ne contiene diversi secondi)
        std::thread::sleep(Duration::from_millis(100));
    }
    encoder.finish(&mut encoded).map_err(|e| RecError::Codec(e.0))?;
    sink.write(&encoded)?;
    sink.finish()?;
    Ok((total, peak))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::crypto::decrypt_to_file;

    fn tmp(name: &str) -> std::path::PathBuf {
        let dir = std::env::temp_dir().join(format!("rd-test-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let p = dir.join(name);
        let _ = std::fs::remove_file(&p);
        p
    }

    fn cfg(codec: Codec) -> EncoderConfig {
        EncoderConfig { codec, sample_rate: 16000, channels: 1, bitrate: 64000, quality: 5 }
    }

    fn feed(s: &mut Session, n: usize) {
        let pcm: Vec<i16> = (0..n).map(|i| ((i as f32 * 0.03).sin() * 6000.0) as i16).collect();
        for c in pcm.chunks(160) {
            s.push(c);
        }
    }

    #[test]
    fn pcm_cifrato() {
        let path = tmp("a.rdrec");
        let key = [9u8; 32];
        let mut s = Session::start(&path, Some(&key), cfg(Codec::Pcm)).unwrap();
        feed(&mut s, 50_000);
        let st = s.stop().unwrap();
        assert_eq!(st.samples, 50_000);
        assert!(st.peak > 5000, "picco {}", st.peak);
        let mut out = Vec::new();
        let (n, complete, fmt) = decrypt_to_file(File::open(&path).unwrap(), &mut out, &key, false).unwrap();
        assert!(complete);
        assert_eq!(n, 50_000);
        assert_eq!(fmt.codec, 0);
        assert_eq!(&out[..4], b"RIFF");
    }

    #[test]
    fn wav_in_chiaro_ha_dimensioni_giuste() {
        let path = tmp("b.wav");
        let mut s = Session::start(&path, None, cfg(Codec::Pcm)).unwrap();
        feed(&mut s, 16_000);
        s.stop().unwrap();
        let data = std::fs::read(&path).unwrap();
        assert_eq!(data.len(), 44 + 32_000);
        assert_eq!(u32::from_le_bytes(data[40..44].try_into().unwrap()), 32_000);
    }

    #[test]
    fn mp3_cifrato() {
        let path = tmp("c.rdrec");
        let key = [3u8; 32];
        let mut s = Session::start(&path, Some(&key), cfg(Codec::Mp3)).unwrap();
        feed(&mut s, 48_000);
        s.stop().unwrap();
        let mut out = Vec::new();
        let (_, complete, fmt) = decrypt_to_file(File::open(&path).unwrap(), &mut out, &key, false).unwrap();
        assert!(complete);
        assert_eq!(fmt.codec, Codec::Mp3 as u8);
        assert!(out.windows(2).any(|w| w[0] == 0xFF && w[1] & 0xE0 == 0xE0));
    }

    #[test]
    fn silenzio_rilevato() {
        let path = tmp("e.wav");
        let mut s = Session::start(&path, None, cfg(Codec::Pcm)).unwrap();
        s.push(&[0i16; 16000]);
        assert_eq!(s.stop().unwrap().peak, 0);
    }

    /// L'MP3 prodotto deve contenere davvero il segnale (decodifica con symphonia).
    #[test]
    fn mp3_decodificato_non_e_muto() {
        use symphonia::core::audio::SampleBuffer;
        use symphonia::core::codecs::DecoderOptions;
        use symphonia::core::formats::FormatOptions;
        use symphonia::core::io::MediaSourceStream;
        use symphonia::core::meta::MetadataOptions;
        use symphonia::core::probe::Hint;

        let path = tmp("f.mp3");
        let mut c = cfg(Codec::Mp3);
        c.bitrate = 128_000;
        let mut s = Session::start(&path, None, c).unwrap();
        // 3 s di tono a 440 Hz
        let pcm: Vec<i16> = (0..48_000).map(|i| ((i as f32 * 440.0 * std::f32::consts::TAU / 16000.0).sin() * 10000.0) as i16).collect();
        for ch in pcm.chunks(320) {
            s.push(ch);
        }
        s.stop().unwrap();

        let mss = MediaSourceStream::new(Box::new(File::open(&path).unwrap()), Default::default());
        let mut hint = Hint::new();
        hint.with_extension("mp3");
        let probed = symphonia::default::get_probe()
            .format(&hint, mss, &FormatOptions::default(), &MetadataOptions::default())
            .unwrap();
        let mut format = probed.format;
        let track = format.default_track().unwrap();
        let mut dec = symphonia::default::get_codecs().make(&track.codec_params, &DecoderOptions::default()).unwrap();
        let (mut n, mut sum_sq) = (0usize, 0f64);
        while let Ok(packet) = format.next_packet() {
            let decoded = dec.decode(&packet).unwrap();
            let mut buf = SampleBuffer::<f32>::new(decoded.capacity() as u64, *decoded.spec());
            buf.copy_interleaved_ref(decoded);
            for v in buf.samples() {
                sum_sq += (*v as f64) * (*v as f64);
                n += 1;
            }
        }
        let rms = (sum_sq / n as f64).sqrt();
        assert!(n > 40_000, "campioni decodificati: {n}");
        assert!(rms > 0.1, "MP3 muto: rms {rms}");
    }

    #[test]
    fn codec_non_disponibile_segnala_errore() {
        let path = tmp("d.rdrec");
        let r = Session::start(&path, None, cfg(Codec::Aac));
        assert!(r.is_err());
        assert!(!path.exists());
    }
}
