//! Encoder AAC / Opus / AMR tramite NDK AMediaCodec (nessuna libreria esterna).

use crate::codec::{adts_header, Codec, CodecError, Encoder, EncoderConfig, OggOpus, AMR_NB_MAGIC, AMR_WB_MAGIC};
use ndk::media::media_codec::{
    DequeuedInputBufferResult, DequeuedOutputBufferInfoResult, MediaCodec, MediaCodecDirection,
};
use ndk::media::media_format::MediaFormat;
use std::time::Duration;

const FLAG_CODEC_CONFIG: u32 = 2;
const FLAG_EOS: u32 = 4;

enum Framer {
    Adts { rate: u32, channels: u8 },
    Ogg(OggOpus),
    Amr,
}

pub struct McEncoder {
    codec: MediaCodec,
    framer: Framer,
    cfg: EncoderConfig,
    samples_in: u64,
}

fn err<E: std::fmt::Debug>(what: &str) -> impl Fn(E) -> CodecError + '_ {
    move |e| CodecError(format!("{what}: {e:?}"))
}

impl McEncoder {
    pub fn new(cfg: &EncoderConfig) -> Result<Self, CodecError> {
        let (mime, framer) = match cfg.codec {
            Codec::Aac => ("audio/mp4a-latm", Framer::Adts { rate: cfg.sample_rate, channels: cfg.channels }),
            Codec::Opus => {
                let mut serial = [0u8; 4];
                let _ = getrandom::getrandom(&mut serial);
                ("audio/opus", Framer::Ogg(OggOpus::new(u32::from_le_bytes(serial))))
            }
            Codec::AmrNb => ("audio/3gpp", Framer::Amr),
            Codec::AmrWb => ("audio/amr-wb", Framer::Amr),
            other => return Err(CodecError(format!("{other:?} non gestito da MediaCodec"))),
        };
        let codec = MediaCodec::from_encoder_type(mime)
            .ok_or_else(|| CodecError(format!("nessun encoder {mime} su questo telefono")))?;
        let mut fmt = MediaFormat::new();
        fmt.set_str("mime", mime);
        fmt.set_i32("sample-rate", cfg.sample_rate as i32);
        fmt.set_i32("channel-count", cfg.channels as i32);
        fmt.set_i32("bitrate", cfg.bitrate as i32);
        fmt.set_i32("max-input-size", 16 * 1024);
        if cfg.codec == Codec::Aac {
            fmt.set_i32("aac-profile", 2); // AAC LC
        }
        codec.configure(&fmt, None, MediaCodecDirection::Encoder).map_err(err("configure"))?;
        codec.start().map_err(err("start"))?;
        Ok(Self { codec, framer, cfg: *cfg, samples_in: 0 })
    }

    fn pts_us(&self) -> u64 {
        self.samples_in * 1_000_000 / (self.cfg.sample_rate as u64 * self.cfg.channels as u64)
    }

    fn drain(&mut self, out: &mut Vec<u8>, wait: Duration) -> Result<bool, CodecError> {
        loop {
            match self.codec.dequeue_output_buffer(wait).map_err(err("dequeue output"))? {
                DequeuedOutputBufferInfoResult::Buffer(b) => {
                    let info = *b.info();
                    let flags = info.flags();
                    if flags & FLAG_CODEC_CONFIG == 0 && info.size() > 0 {
                        let data = b.buffer();
                        let start = info.offset().max(0) as usize;
                        let end = (start + info.size() as usize).min(data.len());
                        let frame = &data[start..end];
                        match &mut self.framer {
                            Framer::Adts { rate, channels } => {
                                out.extend_from_slice(&adts_header(frame.len(), *rate, *channels));
                                out.extend_from_slice(frame);
                            }
                            Framer::Ogg(ogg) => ogg.packet(frame, out),
                            Framer::Amr => out.extend_from_slice(frame),
                        }
                    }
                    self.codec.release_output_buffer(b, false).map_err(err("release"))?;
                    if flags & FLAG_EOS != 0 {
                        return Ok(true);
                    }
                }
                DequeuedOutputBufferInfoResult::TryAgainLater => return Ok(false),
                _ => continue,
            }
        }
    }

    fn queue(&mut self, bytes: &[u8], flags: u32) -> Result<usize, CodecError> {
        match self.codec.dequeue_input_buffer(Duration::from_millis(20)).map_err(err("dequeue input"))? {
            DequeuedInputBufferResult::Buffer(mut buf) => {
                let dst = buf.buffer_mut();
                let n = bytes.len().min(dst.len()) & !1;
                // SAFETY: copia n byte inizializzati in un buffer di almeno n byte.
                unsafe { std::ptr::copy_nonoverlapping(bytes.as_ptr(), dst.as_mut_ptr() as *mut u8, n) };
                let pts = self.pts_us();
                self.codec.queue_input_buffer(buf, 0, n, pts, flags).map_err(err("queue input"))?;
                self.samples_in += (n / 2) as u64;
                Ok(n)
            }
            DequeuedInputBufferResult::TryAgainLater => Ok(0),
        }
    }
}

impl Encoder for McEncoder {
    fn header(&mut self, out: &mut Vec<u8>) -> Result<(), CodecError> {
        match (&mut self.framer, self.cfg.codec) {
            (Framer::Ogg(ogg), _) => ogg.headers(self.cfg.sample_rate, self.cfg.channels, out),
            (Framer::Amr, Codec::AmrNb) => out.extend_from_slice(AMR_NB_MAGIC),
            (Framer::Amr, _) => out.extend_from_slice(AMR_WB_MAGIC),
            _ => {}
        }
        Ok(())
    }

    fn encode(&mut self, pcm: &[i16], out: &mut Vec<u8>) -> Result<(), CodecError> {
        let bytes: Vec<u8> = pcm.iter().flat_map(|s| s.to_le_bytes()).collect();
        let mut off = 0;
        let mut stalls = 0;
        while off < bytes.len() {
            let n = self.queue(&bytes[off..], 0)?;
            off += n;
            if n == 0 {
                stalls += 1;
                if stalls > 100 {
                    return Err(CodecError("encoder bloccato".into()));
                }
            }
            self.drain(out, Duration::ZERO)?;
        }
        Ok(())
    }

    fn finish(&mut self, out: &mut Vec<u8>) -> Result<(), CodecError> {
        // buffer vuoto con flag di fine flusso
        let mut sent = false;
        for _ in 0..50 {
            if let DequeuedInputBufferResult::Buffer(buf) =
                self.codec.dequeue_input_buffer(Duration::from_millis(20)).map_err(err("eos"))?
            {
                let pts = self.pts_us();
                self.codec.queue_input_buffer(buf, 0, 0, pts, FLAG_EOS).map_err(err("eos"))?;
                sent = true;
                break;
            }
            self.drain(out, Duration::ZERO)?;
        }
        if sent {
            for _ in 0..100 {
                if self.drain(out, Duration::from_millis(20))? {
                    break;
                }
            }
        }
        if let Framer::Ogg(ogg) = &mut self.framer {
            ogg.flush(true, out);
        }
        let _ = self.codec.stop();
        Ok(())
    }
}
