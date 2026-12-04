//! Formato file `.rdrec`: audio PCM cifrato a blocchi con XChaCha20-Poly1305.
//!
//! ```text
//! header (32 byte, usato come AAD di ogni blocco)
//!   "RDLR" | versione u8 | sample_rate u32 LE | canali u8 | bit u8 | codec u8 | 0 | nonce_prefix [19]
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
    /// [`crate::codec::Codec`] dei dati cifrati (0 = PCM grezzo, avvolto in WAV alla decifratura)
    pub codec: u8,
}

fn header_bytes(fmt: AudioFormat, prefix: &[u8; PREFIX_LEN]) -> [u8; HEADER_LEN] {
    let mut h = [0u8; HEADER_LEN];
    h[0..4].copy_from_slice(MAGIC);
    h[4] = VERSION;
    h[5..9].copy_from_slice(&fmt.sample_rate.to_le_bytes());
    h[9] = fmt.channels;
    h[10] = 16;
    h[11] = fmt.codec;
    h[12] = 0;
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
        let bytes: Vec<u8> = samples.iter().flat_map(|s| s.to_le_bytes()).collect();
        self.write_bytes(&bytes)
    }

    /// Dati già codificati (MP3, AAC, …) o PCM in byte.
    pub fn write_bytes(&mut self, mut data: &[u8]) -> Result<(), CryptoError> {
        while !data.is_empty() {
            let room = CHUNK_PLAIN - self.buf.len();
            let n = room.min(data.len());
            self.buf.extend_from_slice(&data[..n]);
            data = &data[n..];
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

/// Ricifra un file `.rdrec` con un'altra chiave, blocco per blocco (memoria costante): serve a
/// importare le registrazioni da un altro telefono, che le aveva cifrate con la sua chiave.
/// Un file troncato resta troncato (si ricifrano i blocchi integri); un blocco non autentico
/// (chiave sbagliata o file manomesso) interrompe tutto con errore.
/// Restituisce (blocchi ricifrati, file completo).
pub fn rekey<R: Read, W: Write>(
    mut input: R,
    mut out: W,
    old_key: &[u8],
    new_key: &[u8],
) -> Result<(u32, bool), CryptoError> {
    let old = cipher(old_key)?;
    let new = cipher(new_key)?;
    let mut header = [0u8; HEADER_LEN];
    input.read_exact(&mut header).map_err(|_| CryptoError::BadHeader)?;
    let fmt = parse_header(&header)?;
    let old_prefix: [u8; PREFIX_LEN] = header[13..32].try_into().unwrap();
    let mut new_prefix = [0u8; PREFIX_LEN];
    getrandom::getrandom(&mut new_prefix).map_err(|e| io::Error::other(e.to_string()))?;
    let new_header = header_bytes(fmt, &new_prefix);
    out.write_all(&new_header)?;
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
            break;
        }
        let (pt, last) = if let Ok(pt) = old.decrypt(&nonce(&old_prefix, counter, false), Payload { msg: &ct[..], aad: &header[..] }) {
            (Zeroizing::new(pt), false)
        } else if let Ok(pt) = old.decrypt(&nonce(&old_prefix, counter, true), Payload { msg: &ct[..], aad: &header[..] }) {
            (Zeroizing::new(pt), true)
        } else {
            return Err(CryptoError::Auth);
        };
        let ct2 = new
            .encrypt(&nonce(&new_prefix, counter, last), Payload { msg: &pt[..], aad: &new_header[..] })
            .map_err(|_| CryptoError::Auth)?;
        out.write_all(&(ct2.len() as u32).to_le_bytes())?;
        out.write_all(&ct2)?;
        counter = counter.checked_add(1).ok_or(CryptoError::Truncated)?;
        if last {
            complete = true;
            break;
        }
    }
    out.flush()?;
    Ok((counter, complete))
}

/// Legge solo l'intestazione: formato e codec, senza decifrare.
pub fn read_format<R: Read>(mut input: R) -> Result<AudioFormat, CryptoError> {
    let mut header = [0u8; HEADER_LEN];
    input.read_exact(&mut header).map_err(|_| CryptoError::BadHeader)?;
    parse_header(&header)
}

fn parse_header(header: &[u8; HEADER_LEN]) -> Result<AudioFormat, CryptoError> {
    if &header[0..4] != MAGIC || header[4] != VERSION || header[10] != 16 {
        return Err(CryptoError::BadHeader);
    }
    Ok(AudioFormat {
        sample_rate: u32::from_le_bytes(header[5..9].try_into().unwrap()),
        channels: header[9],
        codec: header[11],
    })
}

/// Compatibilità: decifra e restituisce (byte o campioni scritti, completo).
pub fn decrypt_to_wav<R: Read, W: Write>(
    input: R,
    out: W,
    key: &[u8],
    allow_truncated: bool,
) -> Result<(u64, bool), CryptoError> {
    decrypt_to_file(input, out, key, allow_truncated).map(|(n, c, _)| (n, c))
}

/// Decifra un file `.rdrec` e scrive un file audio riproducibile:
/// WAV per il PCM, altrimenti il flusso già incapsulato (MP3, ADTS, Ogg, AMR).
/// Con `allow_truncated` recupera anche le registrazioni interrotte.
/// Restituisce (campioni PCM oppure byte scritti, file completo, formato).
pub fn decrypt_to_file<R: Read, W: Write>(
    mut input: R,
    mut out: W,
    key: &[u8],
    allow_truncated: bool,
) -> Result<(u64, bool, AudioFormat), CryptoError> {
    let cipher = cipher(key)?;
    let mut header = [0u8; HEADER_LEN];
    input.read_exact(&mut header).map_err(|_| CryptoError::BadHeader)?;
    let fmt = parse_header(&header)?;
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
    if fmt.codec == 0 {
        write_wav(&mut out, fmt, &pcm)?;
        Ok(((pcm.len() / 2) as u64, complete, fmt))
    } else {
        out.write_all(&pcm)?;
        out.flush()?;
        Ok((pcm.len() as u64, complete, fmt))
    }
}

/// Intestazione WAV PCM 16 bit (44 byte).
pub fn wav_header(fmt: AudioFormat, data_len: u32) -> [u8; 44] {
    let block_align = fmt.channels as u16 * 2;
    let mut h = Vec::with_capacity(44);
    h.extend_from_slice(b"RIFF");
    h.extend_from_slice(&(36u32.saturating_add(data_len)).to_le_bytes());
    h.extend_from_slice(b"WAVEfmt ");
    h.extend_from_slice(&16u32.to_le_bytes());
    h.extend_from_slice(&1u16.to_le_bytes()); // PCM
    h.extend_from_slice(&(fmt.channels as u16).to_le_bytes());
    h.extend_from_slice(&fmt.sample_rate.to_le_bytes());
    h.extend_from_slice(&(fmt.sample_rate * block_align as u32).to_le_bytes());
    h.extend_from_slice(&block_align.to_le_bytes());
    h.extend_from_slice(&16u16.to_le_bytes());
    h.extend_from_slice(b"data");
    h.extend_from_slice(&data_len.to_le_bytes());
    h.try_into().unwrap()
}

pub fn write_wav<W: Write>(out: &mut W, fmt: AudioFormat, pcm: &[u8]) -> io::Result<()> {
    out.write_all(&wav_header(fmt, pcm.len() as u32))?;
    out.write_all(pcm)?;
    out.flush()
}

#[cfg(test)]
mod tests {
    use super::*;

    const KEY: [u8; 32] = [7u8; 32];
    const FMT: AudioFormat = AudioFormat { sample_rate: 16000, channels: 1, codec: 0 };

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

    #[test]
    fn dati_codificati_passano_intatti() {
        let fmt = AudioFormat { sample_rate: 16000, channels: 1, codec: 1 };
        let data: Vec<u8> = (0..200_000u32).map(|i| (i % 251) as u8).collect();
        let mut w = EncryptedWriter::new(Vec::new(), &KEY, fmt).unwrap();
        for c in data.chunks(1000) {
            w.write_bytes(c).unwrap();
        }
        let file = w.finish().unwrap();
        assert_eq!(read_format(&file[..]).unwrap(), fmt);
        let mut out = Vec::new();
        let (n, complete, f) = decrypt_to_file(&file[..], &mut out, &KEY, false).unwrap();
        assert!(complete);
        assert_eq!(f.codec, 1);
        assert_eq!(n as usize, data.len());
        assert_eq!(out, data);
    }

    #[test]
    fn ricifratura() {
        let k1 = [7u8; 32];
        let k2 = [9u8; 32];
        let fmt = AudioFormat { sample_rate: 16000, channels: 1, codec: 2 };
        let mut w = EncryptedWriter::new(Vec::new(), &k1, fmt).unwrap();
        let data: Vec<u8> = (0..200_000u32).map(|i| (i % 251) as u8).collect();
        w.write_bytes(&data).unwrap();
        let file = w.finish().unwrap();
        let mut out = Vec::new();
        let (blocks, complete) = rekey(&file[..], &mut out, &k1, &k2).unwrap();
        assert!(complete && blocks == 4);
        let mut plain = Vec::new();
        let (_, ok, f2) = decrypt_to_file(&out[..], &mut plain, &k2, false).unwrap();
        assert!(ok && f2 == fmt && plain == data);
        // la vecchia chiave non apre più il file nuovo; una chiave sbagliata non ricifra nulla
        assert!(decrypt_to_file(&out[..], &mut Vec::new(), &k1, false).is_err());
        assert!(rekey(&file[..], &mut Vec::new(), &k2, &k1).is_err());
        // file troncato: i blocchi integri passano, il file resta segnato come incompleto
        let cut = &file[..file.len() - 100];
        let (_, complete) = rekey(cut, &mut Vec::new(), &k1, &k2).unwrap();
        assert!(!complete);
    }
}
