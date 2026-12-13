//! Numeri italiani a sovrapprezzo (89x, 12xy): prima di chiamarli il dialer chiede conferma.
//! L'elenco è `liste/italia-sovrapprezzo.txt`, incluso nella libreria a ogni build: se AGCOM
//! cambia il Piano di numerazione basta aggiornare quel file e ricompilare.

use crate::phone::normalize;
use crate::spam::Rules;
use std::sync::OnceLock;

const LIST: &str = include_str!("../../liste/italia-sovrapprezzo.txt");

/// Prefissi nazionali (senza +39), es. "892", "124".
fn prefixes() -> &'static [String] {
    static P: OnceLock<Vec<String>> = OnceLock::new();
    P.get_or_init(|| parse(LIST))
}

/// Solo gli schemi "+39<cifre>*" con almeno 3 cifre dopo +39: niente numeri esatti né `?`.
fn parse(text: &str) -> Vec<String> {
    Rules::parse_list(text)
        .iter()
        .filter_map(|e| {
            let e: String = e.chars().filter(|c| !" -()./".contains(*c)).collect();
            let core = e.strip_prefix("+39")?.strip_suffix('*')?;
            (core.len() >= 3 && core.bytes().all(|b| b.is_ascii_digit())).then(|| core.to_string())
        })
        .collect()
}

/// `true` se `number` è un numero italiano a sovrapprezzo. I numeri senza prefisso
/// internazionale contano come italiani solo se il paese di utilizzo è l'Italia (`home_cc` "39").
pub fn is_premium(number: &str, home_cc: &str) -> bool {
    is_premium_in(prefixes(), number, home_cc)
}

fn is_premium_in(list: &[String], number: &str, home_cc: &str) -> bool {
    let n = normalize(number);
    if n.contains(['*', '#']) {
        return false; // codici MMI/USSD, non chiamate
    }
    let national = match n.strip_prefix("+39") {
        Some(rest) => rest,
        None if n.starts_with('+') => return false,
        None if home_cc.trim_start_matches('+') == "39" => n.as_str(),
        None => return false,
    };
    // i numeri a sovrapprezzo hanno almeno 4 cifre (12xy); così "127" da solo non conta
    national.len() >= 4 && list.iter().any(|p| national.starts_with(p.as_str()))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn elenco_incluso() {
        let p = prefixes();
        for c in ["892", "893", "894", "895", "899", "124", "125", "126", "127", "128", "129"] {
            assert!(p.iter().any(|x| x == c), "manca {c}");
        }
        // niente prefissi corti o numeri normali per errore
        assert!(p.iter().all(|x| x.len() >= 3 && !x.starts_with('0') && !x.starts_with('3')));
    }

    #[test]
    fn riconosce_i_sovrapprezzo() {
        for n in ["892123", "899 123 456", "+39 899123456", "0039895123456", "893-1234567", "894000", "1254", "1240", "+391288", "00391299"] {
            assert!(is_premium(n, "39"), "{n} dovrebbe essere a sovrapprezzo");
        }
        // dall'estero con +39 vale lo stesso
        assert!(is_premium("+39892123", "44"));
    }

    #[test]
    fn non_tocca_i_numeri_normali() {
        for n in [
            "0289212345", "+39 02 8921234", "3331234567", "+393899123456", "112", "118", "1500", "127", "1200",
            "800123456", "803116", "*#06#", "*21*892123#", "+44892123456", "+33124567890", "",
        ] {
            assert!(!is_premium(n, "39"), "{n} non è a sovrapprezzo");
        }
        // numeri nazionali con un paese diverso dall'Italia: non sono italiani
        assert!(!is_premium("892123", "44"));
        assert!(!is_premium("1254", "49"));
    }

    #[test]
    fn formato_file() {
        let l = parse("# c\n+39892*  # x\n+39 893*\n+3912*\n+39899123\n+3989?*\n0844*\n+44899*\n");
        assert_eq!(l, vec!["892".to_string(), "893".to_string()]);
    }
}
