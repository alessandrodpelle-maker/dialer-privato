//! Costruisce il database delle attività dall'estratto TSV di OpenStreetMap.
//! Uso: aziende-build <ingresso.tsv> <uscita.bin>   (righe: telefono<TAB>nome)
use dialer_core::aziende::{build, key};
use std::io::{BufRead, BufReader};

fn main() {
    let args: Vec<String> = std::env::args().collect();
    if args.len() != 3 {
        eprintln!("uso: aziende-build <ingresso.tsv> <uscita.bin>");
        std::process::exit(2);
    }
    let f = std::fs::File::open(&args[1]).expect("ingresso");
    let mut entries = Vec::new();
    let mut skipped = 0usize;
    for line in BufReader::new(f).lines().map_while(Result::ok) {
        let Some((phones, name)) = line.split_once('\t') else { continue };
        for p in phones.split([';', ',', '/']) {
            match key(p, "39") {
                // solo numeri italiani: il file resta piccolo
                Some(k) if k.to_string().starts_with("39") => entries.push((k, name.to_string())),
                _ => skipped += 1,
            }
        }
    }
    let n = entries.len();
    let out = build(entries);
    std::fs::write(&args[2], &out).expect("uscita");
    eprintln!("numeri letti: {n}, scartati: {skipped}, file: {} KB", out.len() / 1024);
}
