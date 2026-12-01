//! Codifica audio delle registrazioni.
//!  - WAV (PCM) e MP3 (LAME) funzionano ovunque;
//!  - AAC, Opus e AMR usano gli encoder hardware/software di Android (NDK AMediaCodec).
//!
//! I contenitori (ADTS, Ogg, AMR) sono scritti qui, così il file decifrato
//! è direttamente riproducibile da qualunque lettore.

use std::fmt;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(u8)]
pub enum Codec {
    Pcm = 0,
    Mp3 = 1,
    Aac = 2,
    Opus = 3,
    AmrNb = 4,
    AmrWb = 5,
}

impl Codec {
    pub fn from_u8(v: u8) -> Option<Self> {
        Some(match v {
            0 => Self::Pcm,
            1 => Self::Mp3,
            2 => Self::Aac,
            3 => Self::Opus,
            4 => Self::AmrNb,
            5 => Self::AmrWb,
            _ => return None,
        })
    }

    pub fn extension(self) -> &'static str {
        match self {
            Self::Pcm => "wav",
            Self::Mp3 => "mp3",
            Self::Aac => "aac",
            Self::Opus => "opus",
            Self::AmrNb | Self::AmrWb => "amr",
        }
    }

    /// Frequenza effettiva: alcuni codec accettano solo valori precisi.
    pub fn fix_sample_rate(self, wanted: u32) -> u32 {
        let pick = |allowed: &[u32]| {
            *allowed.iter().min_by_key(|r| (**r as i64 - wanted as i64).abs()).unwrap()
        };
        match self {
            Self::AmrNb => 8_000,
            Self::AmrWb => 16_000,
            Self::Opus => pick(&[8_000, 12_000, 16_000, 24_000, 48_000]),
            Self::Mp3 => pick(&[8_000, 11_025, 12_000, 16_000, 22_050, 24_000, 32_000, 44_100, 48_000]),
            Self::Aac => pick(&[8_000, 11_025, 12_000, 16_000, 22_050, 24_000, 32_000, 44_100, 48_000]),
            Self::Pcm => pick(&[8_000, 16_000, 22_050, 32_000, 44_100, 48_000]),
        }
    }
}

#[derive(Debug, Clone, Copy)]
pub struct EncoderConfig {
    pub codec: Codec,
    pub sample_rate: u32,
    pub channels: u8,
    /// bit al secondo (ignorato per PCM)
    pub bitrate: u32,
    /// 0 = migliore … 9 = peggiore (solo MP3)
    pub quality: u8,
}

#[derive(Debug)]
pub struct CodecError(pub String);

impl fmt::Display for CodecError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(&self.0)
    }
}

impl std::error::Error for CodecError {}

pub trait Encoder {
    /// Byte iniziali del contenitore (es. "#!AMR\n" o le pagine Ogg di intestazione).
    fn header(&mut self, _out: &mut Vec<u8>) -> Result<(), CodecError> {
        Ok(())
    }
    fn encode(&mut self, pcm: &[i16], out: &mut Vec<u8>) -> Result<(), CodecError>;
    fn finish(&mut self, out: &mut Vec<u8>) -> Result<(), CodecError>;
}

pub fn create(cfg: &EncoderConfig) -> Result<Box<dyn Encoder>, CodecError> {
    match cfg.codec {
        Codec::Pcm => Ok(Box::new(PcmEncoder)),
        #[cfg(feature = "mp3")]
        Codec::Mp3 => Ok(Box::new(Mp3Encoder::new(cfg)?)),
        #[cfg(not(feature = "mp3"))]
        Codec::Mp3 => Err(CodecError("MP3 non incluso in questa build".into())),
        #[cfg(target_os = "android")]
        _ => Ok(Box::new(crate::mediacodec::McEncoder::new(cfg)?)),
        #[cfg(not(target_os = "android"))]
        other => Err(CodecError(format!("{other:?} disponibile solo su Android"))),
    }
}

pub struct PcmEncoder;

impl Encoder for PcmEncoder {
    fn encode(&mut self, pcm: &[i16], out: &mut Vec<u8>) -> Result<(), CodecError> {
        out.reserve(pcm.len() * 2);
        for s in pcm {
            out.extend_from_slice(&s.to_le_bytes());
        }
        Ok(())
    }
    fn finish(&mut self, _out: &mut Vec<u8>) -> Result<(), CodecError> {
        Ok(())
    }
}

#[cfg(feature = "mp3")]
pub struct Mp3Encoder {
    enc: mp3lame_encoder::Encoder,
}

#[cfg(feature = "mp3")]
impl Mp3Encoder {
    pub fn new(cfg: &EncoderConfig) -> Result<Self, CodecError> {
        use mp3lame_encoder::{Bitrate, Builder, Mode, Quality};
        let e = |x: mp3lame_encoder::BuildError| CodecError(format!("LAME: {x}"));
        let mut b = Builder::new().ok_or_else(|| CodecError("LAME non inizializzato".into()))?;
        b.set_num_channels(cfg.channels).map_err(e)?;
        b.set_sample_rate(cfg.sample_rate).map_err(e)?;
        if cfg.channels == 1 {
            b.set_mode(Mode::Mono).map_err(e)?;
        }
        let kbps = cfg.bitrate / 1000;
        let rates = [
            (8, Bitrate::Kbps8), (16, Bitrate::Kbps16), (24, Bitrate::Kbps24), (32, Bitrate::Kbps32),
            (40, Bitrate::Kbps40), (48, Bitrate::Kbps48), (64, Bitrate::Kbps64), (80, Bitrate::Kbps80),
            (96, Bitrate::Kbps96), (112, Bitrate::Kbps112), (128, Bitrate::Kbps128), (160, Bitrate::Kbps160),
            (192, Bitrate::Kbps192), (224, Bitrate::Kbps224), (256, Bitrate::Kbps256), (320, Bitrate::Kbps320),
        ];
        let br = rates.iter().min_by_key(|(k, _)| (*k as i64 - kbps as i64).abs()).unwrap().1;
        b.set_brate(br).map_err(e)?;
        let q = match cfg.quality {
            0 => Quality::Best, 1 => Quality::SecondBest, 2 => Quality::NearBest, 3 => Quality::VeryNice,
            4 => Quality::Nice, 5 => Quality::Good, 6 => Quality::Decent, 7 => Quality::Ok,
            8 => Quality::SecondWorst, _ => Quality::Worst,
        };
        b.set_quality(q).map_err(e)?;
        b.set_to_write_vbr_tag(false).map_err(e)?;
        Ok(Self { enc: b.build().map_err(e)? })
    }
}

#[cfg(feature = "mp3")]
impl Encoder for Mp3Encoder {
    fn encode(&mut self, pcm: &[i16], out: &mut Vec<u8>) -> Result<(), CodecError> {
        out.reserve(pcm.len() * 5 / 4 + 7200);
        let r = if self.enc.num_channels() == 1 {
            self.enc.encode_to_vec(mp3lame_encoder::MonoPcm(pcm), out)
        } else {
            self.enc.encode_to_vec(mp3lame_encoder::InterleavedPcm(pcm), out)
        };
        r.map(|_| ()).map_err(|e| CodecError(format!("LAME: {e}")))
    }
    fn finish(&mut self, out: &mut Vec<u8>) -> Result<(), CodecError> {
        out.reserve(7200);
        self.enc
            .flush_to_vec::<mp3lame_encoder::FlushNoGap>(out)
            .map(|_| ())
            .map_err(|e| CodecError(format!("LAME: {e}")))
    }
}

// ---------- contenitori ----------

/// Intestazione ADTS (7 byte) per un frame AAC-LC.
pub fn adts_header(frame_len: usize, sample_rate: u32, channels: u8) -> [u8; 7] {
    const RATES: [u32; 13] = [96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350];
    let sf = RATES.iter().position(|r| *r == sample_rate).unwrap_or(4) as u8;
    let len = frame_len + 7;
    let profile = 1u8; // AAC LC (object type 2) - 1
    [
        0xFF,
        0xF1, // MPEG-4, layer 0, senza CRC
        (profile << 6) | (sf << 2) | ((channels >> 2) & 1),
        ((channels & 3) << 6) | ((len >> 11) as u8 & 0x03),
        ((len >> 3) & 0xFF) as u8,
        (((len & 7) as u8) << 5) | 0x1F,
        0xFC,
    ]
}

pub const AMR_NB_MAGIC: &[u8] = b"#!AMR\n";
pub const AMR_WB_MAGIC: &[u8] = b"#!AMR-WB\n";

/// Campioni (a 48 kHz) contenuti in un pacchetto Opus, dal byte TOC (RFC 6716).
pub fn opus_packet_samples(packet: &[u8]) -> u64 {
    let Some(&toc) = packet.first() else { return 0 };
    let config = toc >> 3;
    let frame: u64 = match config {
        0..=11 => [480, 960, 1920, 2880][(config % 4) as usize],
        12..=15 => [480, 960][(config % 2) as usize],
        _ => [120, 240, 480, 960][(config % 4) as usize],
    };
    let frames: u64 = match toc & 3 {
        0 => 1,
        1 | 2 => 2,
        _ => packet.get(1).map(|b| (b & 0x3F) as u64).unwrap_or(0),
    };
    frame * frames
}

fn ogg_crc(data: &[u8]) -> u32 {
    let mut crc = 0u32;
    for &b in data {
        crc ^= (b as u32) << 24;
        for _ in 0..8 {
            crc = if crc & 0x8000_0000 != 0 { (crc << 1) ^ 0x04C1_1DB7 } else { crc << 1 };
        }
    }
    crc
}

/// Scrittore Ogg minimale per Opus (RFC 7845): raggruppa ~1 s di pacchetti per pagina.
pub struct OggOpus {
    serial: u32,
    seq: u32,
    granule: u64,
    pre_skip: u16,
    packets: Vec<Vec<u8>>,
    pending_bytes: usize,
}

impl OggOpus {
    pub fn new(serial: u32) -> Self {
        Self { serial, seq: 0, granule: 0, pre_skip: 312, packets: Vec::new(), pending_bytes: 0 }
    }

    fn page(&mut self, flags: u8, granule: u64, packets: &[Vec<u8>], out: &mut Vec<u8>) {
        let mut lacing = Vec::new();
        for p in packets {
            let mut n = p.len();
            while n >= 255 {
                lacing.push(255u8);
                n -= 255;
            }
            lacing.push(n as u8);
        }
        let start = out.len();
        out.extend_from_slice(b"OggS");
        out.push(0);
        out.push(flags);
        out.extend_from_slice(&granule.to_le_bytes());
        out.extend_from_slice(&self.serial.to_le_bytes());
        out.extend_from_slice(&self.seq.to_le_bytes());
        out.extend_from_slice(&[0, 0, 0, 0]);
        out.push(lacing.len() as u8);
        out.extend_from_slice(&lacing);
        for p in packets {
            out.extend_from_slice(p);
        }
        let crc = ogg_crc(&out[start..]);
        out[start + 22..start + 26].copy_from_slice(&crc.to_le_bytes());
        self.seq += 1;
    }

    pub fn headers(&mut self, input_rate: u32, channels: u8, out: &mut Vec<u8>) {
        let mut head = b"OpusHead".to_vec();
        head.push(1);
        head.push(channels);
        head.extend_from_slice(&self.pre_skip.to_le_bytes());
        head.extend_from_slice(&input_rate.to_le_bytes());
        head.extend_from_slice(&0i16.to_le_bytes());
        head.push(0);
        self.page(0x02, 0, &[head], out);
        let vendor = b"dialer_core";
        let mut tags = b"OpusTags".to_vec();
        tags.extend_from_slice(&(vendor.len() as u32).to_le_bytes());
        tags.extend_from_slice(vendor);
        tags.extend_from_slice(&0u32.to_le_bytes());
        self.page(0, 0, &[tags], out);
    }

    pub fn packet(&mut self, data: &[u8], out: &mut Vec<u8>) {
        if data.is_empty() {
            return;
        }
        self.granule += opus_packet_samples(data);
        self.pending_bytes += data.len();
        self.packets.push(data.to_vec());
        // max 255 segmenti per pagina: stiamo larghi con 50 pacchetti (~1 s a 20 ms)
        if self.packets.len() >= 50 || self.pending_bytes > 32 * 1024 {
            self.flush(false, out);
        }
    }

    pub fn flush(&mut self, last: bool, out: &mut Vec<u8>) {
        if self.packets.is_empty() && !last {
            return;
        }
        let pkts = std::mem::take(&mut self.packets);
        self.pending_bytes = 0;
        let g = self.granule + self.pre_skip as u64;
        self.page(if last { 0x04 } else { 0 }, g, &pkts, out);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn adts() {
        let h = adts_header(100, 16000, 1);
        assert_eq!(h[0], 0xFF);
        assert_eq!(h[1] & 0xF6, 0xF0);
        let len = (((h[3] & 3) as usize) << 11) | ((h[4] as usize) << 3) | ((h[5] >> 5) as usize);
        assert_eq!(len, 107);
        assert_eq!((h[2] >> 2) & 0xF, 8); // indice 16 kHz
    }

    #[test]
    fn opus_toc() {
        assert_eq!(opus_packet_samples(&[0x78]), 960); // CELT FB 20 ms, 1 frame
        assert_eq!(opus_packet_samples(&[0x09]), 1920); // SILK NB 40 ms
        assert_eq!(opus_packet_samples(&[0x7B, 0x03]), 2880);
    }

    #[test]
    fn ogg_crc_e_pagine() {
        // CRC di riferimento: pagina vuota con tutti i campi a zero tranne "OggS"
        let mut w = OggOpus::new(1);
        let mut out = Vec::new();
        w.headers(16000, 1, &mut out);
        for _ in 0..120 {
            w.packet(&[0x78, 1, 2, 3], &mut out);
        }
        w.flush(true, &mut out);
        // 2 pagine di intestazione + 3 pagine audio (50+50+20)
        assert_eq!(out.windows(4).filter(|x| x == b"OggS").count(), 5);
        // verifica CRC della prima pagina
        let first_len = 27 + 1 + 19;
        let mut page = out[..first_len].to_vec();
        let stored = u32::from_le_bytes(page[22..26].try_into().unwrap());
        page[22..26].copy_from_slice(&[0; 4]);
        assert_eq!(ogg_crc(&page), stored);
    }

    #[cfg(feature = "mp3")]
    #[test]
    fn mp3_codifica() {
        let cfg = EncoderConfig { codec: Codec::Mp3, sample_rate: 16000, channels: 1, bitrate: 64000, quality: 5 };
        let mut e = create(&cfg).unwrap();
        let pcm: Vec<i16> = (0..32000).map(|i| ((i as f32 * 0.05).sin() * 8000.0) as i16).collect();
        let mut out = Vec::new();
        e.encode(&pcm, &mut out).unwrap();
        e.finish(&mut out).unwrap();
        assert!(out.len() > 1000);
        let sync = out.windows(2).position(|w| w[0] == 0xFF && w[1] & 0xE0 == 0xE0);
        assert!(sync.is_some(), "frame MP3 non trovato");
    }

    #[test]
    fn frequenze() {
        assert_eq!(Codec::Opus.fix_sample_rate(44_100), 48_000);
        assert_eq!(Codec::AmrNb.fix_sample_rate(48_000), 8_000);
        assert_eq!(Codec::Mp3.fix_sample_rate(44_100), 44_100);
    }
}
