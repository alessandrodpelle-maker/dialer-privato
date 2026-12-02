//! Elenco "numero → nome attività" (da OpenStreetMap), incluso nell'app.
//!
//! Formato compatto a blocchi, letto direttamente dal file senza caricarlo in RAM:
//! ```text
//! "AZD1" | n_voci u32 | n_blocchi u32
//! indice: n_blocchi × (primo_numero u64, offset u32, lunghezza u32)   (little endian)
//! blocchi: deflate di [ varint(delta numero) varint(len nome) nome ]*
//! ```
//! Una ricerca legge l'indice (in cache) e decomprime un solo blocco di pochi KB.

use crate::phone::to_e164;
use std::io;

const MAGIC: &[u8; 4] = b"AZD1";
const PER_BLOCK: usize = 128;
const HEADER: usize = 12;
const INDEX_ENTRY: usize = 16;

/// Chiave numerica di un numero: E.164 senza `+` (es. 390212345678). None se non valido.
pub fn key(raw: &str, default_cc: &str) -> Option<u64> {
    let e = to_e164(raw, default_cc);
    let digits = e.strip_prefix('+')?;
    if !(8..=15).contains(&digits.len()) || !digits.bytes().all(|b| b.is_ascii_digit()) {
        return None;
    }
    digits.parse().ok()
}

fn put_varint(out: &mut Vec<u8>, mut v: u64) {
    while v >= 0x80 {
        out.push((v as u8) | 0x80);
        v >>= 7;
    }
    out.push(v as u8);
}

fn get_varint(data: &[u8], pos: &mut usize) -> Option<u64> {
    let mut v = 0u64;
    let mut shift = 0;
    loop {
        let b = *data.get(*pos)?;
        *pos += 1;
        v |= u64::from(b & 0x7f) << shift;
        if b & 0x80 == 0 {
            return Some(v);
        }
        shift += 7;
        if shift > 63 {
            return None;
        }
    }
}

/// Costruisce il file. Numeri duplicati: resta il nome più corto (di solito il più pulito).
pub fn build(mut entries: Vec<(u64, String)>) -> Vec<u8> {
    entries.retain(|(_, n)| !n.trim().is_empty());
    entries.sort_by(|a, b| a.0.cmp(&b.0).then(a.1.len().cmp(&b.1.len())));
    entries.dedup_by_key(|e| e.0);

    let blocks: Vec<&[(u64, String)]> = entries.chunks(PER_BLOCK).collect();
    let mut index = Vec::with_capacity(blocks.len());
    let mut data = Vec::new();
    let base = HEADER + blocks.len() * INDEX_ENTRY;
    for block in &blocks {
        let mut raw = Vec::with_capacity(block.len() * 24);
        let mut prev = block[0].0;
        for (num, name) in block.iter() {
            put_varint(&mut raw, num - prev);
            prev = *num;
            let name: String = name.trim().chars().take(80).collect();
            put_varint(&mut raw, name.len() as u64);
            raw.extend_from_slice(name.as_bytes());
        }
        let comp = miniz_oxide::deflate::compress_to_vec(&raw, 9);
        index.push((block[0].0, (base + data.len()) as u32, comp.len() as u32));
        data.extend_from_slice(&comp);
    }
    let mut out = Vec::with_capacity(base + data.len());
    out.extend_from_slice(MAGIC);
    out.extend_from_slice(&(entries.len() as u32).to_le_bytes());
    out.extend_from_slice(&(blocks.len() as u32).to_le_bytes());
    for (first, off, len) in index {
        out.extend_from_slice(&first.to_le_bytes());
        out.extend_from_slice(&off.to_le_bytes());
        out.extend_from_slice(&len.to_le_bytes());
    }
    out.extend_from_slice(&data);
    out
}

/// Indice del file in memoria (pochi KB/decine di KB).
pub struct Index {
    pub entries: u32,
    firsts: Vec<u64>,
    spans: Vec<(u32, u32)>,
}

/// Legge l'indice tramite `read_at(offset, buffer)`.
pub fn read_index(read_at: &dyn Fn(u64, &mut [u8]) -> io::Result<()>) -> io::Result<Index> {
    let mut h = [0u8; HEADER];
    read_at(0, &mut h)?;
    if &h[0..4] != MAGIC {
        return Err(io::Error::new(io::ErrorKind::InvalidData, "file aziende non valido"));
    }
    let entries = u32::from_le_bytes(h[4..8].try_into().unwrap());
    let n = u32::from_le_bytes(h[8..12].try_into().unwrap()) as usize;
    if n > 1_000_000 {
        return Err(io::Error::new(io::ErrorKind::InvalidData, "indice troppo grande"));
    }
    let mut buf = vec![0u8; n * INDEX_ENTRY];
    read_at(HEADER as u64, &mut buf)?;
    let mut firsts = Vec::with_capacity(n);
    let mut spans = Vec::with_capacity(n);
    for c in buf.chunks_exact(INDEX_ENTRY) {
        firsts.push(u64::from_le_bytes(c[0..8].try_into().unwrap()));
        spans.push((u32::from_le_bytes(c[8..12].try_into().unwrap()), u32::from_le_bytes(c[12..16].try_into().unwrap())));
    }
    Ok(Index { entries, firsts, spans })
}

/// Cerca un numero: decomprime un solo blocco.
pub fn lookup(index: &Index, read_at: &dyn Fn(u64, &mut [u8]) -> io::Result<()>, key: u64) -> Option<String> {
    let b = match index.firsts.binary_search(&key) {
        Ok(i) => i,
        Err(0) => return None,
        Err(i) => i - 1,
    };
    let (off, len) = index.spans[b];
    if len > 1 << 20 {
        return None;
    }
    let mut comp = vec![0u8; len as usize];
    read_at(u64::from(off), &mut comp).ok()?;
    let raw = miniz_oxide::inflate::decompress_to_vec_with_limit(&comp, 1 << 20).ok()?;
    let mut pos = 0;
    let mut num = index.firsts[b];
    while pos < raw.len() {
        num += get_varint(&raw, &mut pos)?;
        let l = get_varint(&raw, &mut pos)? as usize;
        let name = raw.get(pos..pos + l)?;
        pos += l;
        if num == key {
            return String::from_utf8(name.to_vec()).ok();
        }
        if num > key {
            return None;
        }
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;

    fn reader(data: &[u8]) -> impl Fn(u64, &mut [u8]) -> io::Result<()> + '_ {
        move |off, buf| {
            let s = data.get(off as usize..off as usize + buf.len()).ok_or(io::ErrorKind::UnexpectedEof)?;
            buf.copy_from_slice(s);
            Ok(())
        }
    }

    #[test]
    fn chiavi() {
        assert_eq!(key("02 1234 567", "39"), Some(39021234567));
        assert_eq!(key("+39 333 123 4567", "39"), Some(393331234567));
        assert_eq!(key("0039 06 123456", "39"), Some(3906123456));
        assert_eq!(key("112", "39"), None);
        assert_eq!(key("", "39"), None);
    }

    #[test]
    fn andata_e_ritorno() {
        let mut e: Vec<(u64, String)> = (0..5000u64).map(|i| (390200000000 + i * 37, format!("Attività {i}"))).collect();
        e.push((390200000000, "Nome più lungo duplicato".into()));
        let file = build(e);
        let r = reader(&file);
        let idx = read_index(&r).unwrap();
        assert_eq!(idx.entries, 5000);
        assert_eq!(lookup(&idx, &r, 390200000000).as_deref(), Some("Attività 0"));
        assert_eq!(lookup(&idx, &r, 390200000000 + 4999 * 37).as_deref(), Some("Attività 4999"));
        assert_eq!(lookup(&idx, &r, 390200000000 + 1234 * 37).as_deref(), Some("Attività 1234"));
        assert_eq!(lookup(&idx, &r, 390200000001), None);
        assert_eq!(lookup(&idx, &r, 1), None);
        assert_eq!(lookup(&idx, &r, u64::MAX), None);
        // compatto: ~5000 voci in poche decine di KB
        assert!(file.len() < 60_000, "{}", file.len());
    }

    #[test]
    fn file_non_valido() {
        let r = reader(b"XXXX00000000");
        assert!(read_index(&r).is_err());
    }
}
