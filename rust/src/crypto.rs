//! Formato file `.rdrec`: audio PCM cifrato a blocchi con XChaCha20-Poly1305.
//!
//! ```text
//! header (32 byte, usato come AAD di ogni blocco)
//!   "RDLR" | versione u8 | sample_rate u32 LE | canali u8 | bit u8 | nonce_prefix [19]
//! blocchi
//!   len u32 LE | ciphertext(len)       nonce = prefix | contatore u32 BE | ultimo u8
//! ```
//! L'ultimo blocco ha il flag `ultimo = 1`: un file troncato (es. crash a metà
//! chiamata) viene riconosciuto, ma i blocchi integri restano recuperabili.

use chacha20poly1305::aead::{Aead, KeyInit, Payload};
use chacha20poly1305::{XChaCha20Poly1305, XNonce};
use std::io::{self, Read, Write};
use zeroize::Zeroizing;

pub const MAGIC: &[u8; 4] = b"RDLR";
pub const VERSION: u8 = 1;
pub const HEADER_LEN: usize = 32;
pub const CHUNK_PLAIN: usize = 64 * 1024;
const TAG_LEN: usize = 16;
const PREFIX_LEN: usize = 19;

#[derive(Debug, thiserror::Error)]
pub enum CryptoError {
    #[error("I/O: {0}")]
    Io(#[from] io::Error),
    #[error("file non riconosciuto")]
    BadHeader,
    #[error("autenticazione fallita: chiave errata o file manomesso")]
    Auth,
    #[error("file troncato: registrazione interrotta")]
    Truncated,
    #[error("chiave non valida (servono 32 byte)")]
    BadKey,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct AudioFormat {
    pub sample_rate: u32,
    pub channels: u8,
}

fn header_bytes(fmt: AudioFormat, prefix: &[u8; PREFIX_LEN]) -> [u8; HEADER_LEN] {
    let mut h = [0u8; HEADER_LEN];
    h[0..4].copy_from_slice(MAGIC);
    h[4] = VERSION;
    h[5..9].copy_from_slice(&fmt.sample_rate.to_le_bytes());
    h[9] = fmt.channels;
    h[10] = 16;
    h[11..13].copy_from_slice(&[0, 0]);
    h[13..32].copy_from_slice(prefix);
    h
}

fn nonce(prefix: &[u8; PREFIX_LEN], counter: u32, last: bool) -> XNonce {
    let mut n = [0u8; 24];
    n[..PREFIX_LEN].copy_from_slice(prefix);
    n[19..23].copy_from_slice(&counter.to_be_bytes());
    n[23] = last as u8;
    XNonce::from(n)
}

fn cipher(key: &[u8]) -> Result<XChaCha20Poly1305, CryptoError> {
    if key.len() != 32 {
        return Err(CryptoError::BadKey);
    }
    XChaCha20Poly1305::new_from_slice(key).map_err(|_| CryptoError::BadKey)
}

/// Scrittore in streaming: accumula PCM e cifra blocchi da 64 KiB.
pub struct EncryptedWriter<W: Write> {
    out: W,
    cipher: XChaCha20Poly1305,
    prefix: [u8; PREFIX_LEN],
    header: [u8; HEADER_LEN],
    buf: Zeroizing<Vec<u8>>,
    counter: u32,
}

impl<W: Write> EncryptedWriter<W> {
    pub fn new(mut out: W, key: &[u8], fmt: AudioFormat) -> Result<Self, CryptoError> {
        let cipher = cipher(key)?;
        let mut prefix = [0u8; PREFIX_LEN];
        getrandom::getrandom(&mut prefix).map_err(|e| io::Error::other(e.to_string()))?;
        let header = header_bytes(fmt, &prefix);
        out.write_all(&header)?;
        Ok(Self { out, cipher, prefix, header, buf: Zeroizing::new(Vec::with_capacity(CHUNK_PLAIN)), counter: 0 })
    }

    pub fn write_pcm(&mut self, samples: &[i16]) -> Result<(), CryptoError> {
        for s in samples {
            self.buf.extend_from_slice(&s.to_le_bytes());
            if self.buf.len() >= CHUNK_PLAIN {
                self.flush_chunk(false)?;
            }
        }
        Ok(())
    }

    fn flush_chunk(&mut self, last: bool) -> Result<(), CryptoError> {
        let n = nonce(&self.prefix, self.counter, last);
        let ct = self
            .cipher
            .encrypt(&n, Payload { msg: &self.buf, aad: &self.header })
            .map_err(|_| CryptoError::Auth)?;
        self.out.write_all(&(ct.len() as u32).to_le_bytes())?;
        self.out.write_all(&ct)?;
        self.buf.clear();
        self.counter = self.counter.checked_add(1).ok_or(CryptoError::Truncated)?;
        Ok(())
    }

    /// Chiude il file scrivendo il blocco finale. Restituisce lo scrittore interno.
    pub fn finish(mut self) -> Result<W, CryptoError> {
        self.flush_chunk(true)?;
        self.out.flush()?;
        Ok(self.out)
    }
}

/// Decifra un file `.rdrec` e scrive un WAV standard.
/// Con `allow_truncated` recupera anche le registrazioni interrotte.
/// Restituisce il numero di campioni scritti e se il file era completo.
pub fn decrypt_to_wav<R: Read, W: Write>(
    mut input: R,
    mut out: W,
    key: &[u8],
    allow_truncated: bool,
) -> Result<(u64, bool), CryptoError> {
    let cipher = cipher(key)?;
    let mut header = [0u8; HEADER_LEN];
    input.read_exact(&mut header).map_err(|_| CryptoError::BadHeader)?;
    if &header[0..4] != MAGIC || header[4] != VERSION || header[10] != 16 {
        return Err(CryptoError::BadHeader);
    }
    let fmt = AudioFormat {
        sample_rate: u32::from_le_bytes(header[5..9].try_into().unwrap()),
        channels: header[9],
    };
    let prefix: [u8; PREFIX_LEN] = header[13..32].try_into().unwrap();

    let mut pcm = Zeroizing::new(Vec::new());
    let mut counter = 0u32;
    let mut complete = false;
    loop {
        let mut len = [0u8; 4];
        match input.read_exact(&mut len) {
            Ok(()) => {}
            Err(e) if e.kind() == io::ErrorKind::UnexpectedEof => break,
            Err(e) => return Err(e.into()),
        }
        let len = u32::from_le_bytes(len) as usize;
        if len > CHUNK_PLAIN + TAG_LEN + 1024 {
            return Err(CryptoError::Auth);
        }
        let mut ct = vec![0u8; len];
        if input.read_exact(&mut ct).is_err() {
            break; // blocco parziale: trattato come troncamento
        }
        let aad = Payload { msg: &ct[..], aad: &header[..] };
        if let Ok(pt) = cipher.decrypt(&nonce(&prefix, counter, false), aad) {
            pcm.extend_from_slice(&pt);
        } else if let Ok(pt) =
            cipher.decrypt(&nonce(&prefix, counter, true), Payload { msg: &ct[..], aad: &header[..] })
        {
            pcm.extend_from_slice(&pt);
            complete = true;
            break;
        } else {
            return Err(CryptoError::Auth);
        }
        counter += 1;
    }
    if !complete && !allow_truncated {
        return Err(CryptoError::Truncated);
    }
    write_wav(&mut out, fmt, &pcm)?;
    Ok(((pcm.len() / 2) as u64, complete))
}

pub fn write_wav<W: Write>(out: &mut W, fmt: AudioFormat, pcm: &[u8]) -> io::Result<()> {
    let data_len = pcm.len() as u32;
    let block_align = fmt.channels as u16 * 2;
    out.write_all(b"RIFF")?;
    out.write_all(&(36 + data_len).to_le_bytes())?;
    out.write_all(b"WAVEfmt ")?;
    out.write_all(&16u32.to_le_bytes())?;
    out.write_all(&1u16.to_le_bytes())?; // PCM
    out.write_all(&(fmt.channels as u16).to_le_bytes())?;
    out.write_all(&fmt.sample_rate.to_le_bytes())?;
    out.write_all(&(fmt.sample_rate * block_align as u32).to_le_bytes())?;
    out.write_all(&block_align.to_le_bytes())?;
    out.write_all(&16u16.to_le_bytes())?;
    out.write_all(b"data")?;
    out.write_all(&data_len.to_le_bytes())?;
    out.write_all(pcm)?;
    out.flush()
}

#[cfg(test)]
mod tests {
    use super::*;

    const KEY: [u8; 32] = [7u8; 32];
    const FMT: AudioFormat = AudioFormat { sample_rate: 16000, channels: 1 };

    fn sample_pcm(n: usize) -> Vec<i16> {
        (0..n).map(|i| (i as i16).wrapping_mul(31)).collect()
    }

    fn encrypt(pcm: &[i16]) -> Vec<u8> {
        let mut w = EncryptedWriter::new(Vec::new(), &KEY, FMT).unwrap();
        w.write_pcm(pcm).unwrap();
        w.finish().unwrap()
    }

    #[test]
    fn roundtrip_multi_chunk() {
        let pcm = sample_pcm(100_000); // > 3 blocchi
        let file = encrypt(&pcm);
        let mut wav = Vec::new();
        let (n, complete) = decrypt_to_wav(&file[..], &mut wav, &KEY, false).unwrap();
        assert!(complete);
        assert_eq!(n, pcm.len() as u64);
        let body: Vec<i16> =
            wav[44..].chunks(2).map(|c| i16::from_le_bytes([c[0], c[1]])).collect();
        assert_eq!(body, pcm);
    }

    #[test]
    fn wrong_key_fails() {
        let file = encrypt(&sample_pcm(1000));
        let err = decrypt_to_wav(&file[..], Vec::new(), &[1u8; 32], true).unwrap_err();
        assert!(matches!(err, CryptoError::Auth));
    }

    #[test]
    fn tamper_detected() {
        let mut file = encrypt(&sample_pcm(1000));
        let last = file.len() - 5;
        file[last] ^= 1;
        assert!(decrypt_to_wav(&file[..], Vec::new(), &KEY, true).is_err());
    }

    #[test]
    fn truncated_is_recoverable() {
        let pcm = sample_pcm(100_000);
        let mut w = EncryptedWriter::new(Vec::new(), &KEY, FMT).unwrap();
        w.write_pcm(&pcm).unwrap();
        // simula crash: nessun finish(), si prendono solo i blocchi già scritti
        let partial = w.out.clone();
        assert!(matches!(
            decrypt_to_wav(&partial[..], Vec::new(), &KEY, false),
            Err(CryptoError::Truncated)
        ));
        let (n, complete) = decrypt_to_wav(&partial[..], Vec::new(), &KEY, true).unwrap();
        assert!(!complete);
        assert_eq!(n as usize, 3 * CHUNK_PLAIN / 2);
    }
}
