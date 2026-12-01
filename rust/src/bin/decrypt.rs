//! Strumento da PC per ascoltare le registrazioni esportate:
//!   dialer-decrypt <chiave.hex> <file.rdrec> <uscita>
//! Il formato dell'uscita (wav, mp3, aac, opus, amr) dipende da come è stata registrata.
//! La chiave si esporta dall'app (Impostazioni → Esporta chiave), 64 caratteri hex.

use dialer_core::codec::Codec;
use dialer_core::crypto::decrypt_to_file;
use std::fs::File;
use std::io::{BufReader, BufWriter};
use std::process::ExitCode;

fn parse_hex(s: &str) -> Option<Vec<u8>> {
    let s = s.trim();
    if s.len() != 64 {
        return None;
    }
    (0..32).map(|i| u8::from_str_radix(&s[2 * i..2 * i + 2], 16).ok()).collect()
}

fn main() -> ExitCode {
    let args: Vec<String> = std::env::args().collect();
    if args.len() != 4 {
        eprintln!("uso: {} <chiave.hex|file-chiave> <file.rdrec> <uscita>", args[0]);
        return ExitCode::from(2);
    }
    let key_src = std::fs::read_to_string(&args[1]).unwrap_or_else(|_| args[1].clone());
    let Some(key) = parse_hex(&key_src) else {
        eprintln!("chiave non valida: servono 64 caratteri esadecimali");
        return ExitCode::from(2);
    };
    let run = || -> Result<(u64, bool, u8), Box<dyn std::error::Error>> {
        let inp = BufReader::new(File::open(&args[2])?);
        let out = BufWriter::new(File::create(&args[3])?);
        let (n, c, f) = decrypt_to_file(inp, out, &key, true)?;
        Ok((n, c, f.codec))
    };
    match run() {
        Ok((_, complete, codec)) => {
            let ext = Codec::from_u8(codec).map(|c| c.extension()).unwrap_or("?");
            println!("file {ext} scritto{}", if complete { "" } else { " (registrazione troncata)" });
            ExitCode::SUCCESS
        }
        Err(e) => {
            eprintln!("errore: {e}");
            ExitCode::FAILURE
        }
    }
}
