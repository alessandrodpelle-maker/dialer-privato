//! Normalizzazione e confronto dei numeri di telefono, senza librerie esterne
//! né database remoti.

/// Tiene solo cifre, `*`, `#` e un `+` iniziale. Converte `00` iniziale in `+`.
pub fn normalize(raw: &str) -> String {
    let mut out = String::with_capacity(raw.len());
    for (i, c) in raw.trim().chars().enumerate() {
        match c {
            '0'..='9' | '*' | '#' => out.push(c),
            '+' if i == 0 => out.push('+'),
            _ => {}
        }
    }
    if let Some(rest) = out.strip_prefix("00") {
        if !rest.is_empty() {
            return format!("+{rest}");
        }
    }
    out
}

/// Aggiunge il prefisso internazionale ai numeri nazionali (es. `+39`).
pub fn to_e164(raw: &str, default_cc: &str) -> String {
    let n = normalize(raw);
    if n.starts_with('+') || n.contains(['*', '#']) || n.len() < 6 {
        return n;
    }
    let cc = default_cc.trim_start_matches('+');
    format!("+{cc}{n}")
}

/// Confronta due numeri ignorando formattazione e prefisso internazionale:
/// coincidono se le ultime `min(len, 9)` cifre sono uguali.
pub fn same_number(a: &str, b: &str) -> bool {
    let da: Vec<char> = normalize(a).chars().filter(char::is_ascii_digit).collect();
    let db: Vec<char> = normalize(b).chars().filter(char::is_ascii_digit).collect();
    if da.is_empty() || db.is_empty() {
        return false;
    }
    let k = da.len().min(db.len()).min(9);
    da[da.len() - k..] == db[db.len() - k..]
}

/// Nome file sicuro per una registrazione: data + numero (solo cifre).
pub fn recording_file_name(number: &str, unix_ms: i64, incoming: bool) -> String {
    let digits: String = normalize(number).chars().filter(|c| c.is_ascii_digit()).collect();
    let dir = if incoming { "in" } else { "out" };
    let who = if digits.is_empty() { "sconosciuto".to_string() } else { digits };
    format!("{unix_ms}_{dir}_{who}.rdrec")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn normalizza() {
        assert_eq!(normalize(" +39 (333) 123-4567 "), "+393331234567");
        assert_eq!(normalize("0039 333 1234567"), "+393331234567");
        assert_eq!(normalize("*#06#"), "*#06#");
        assert_eq!(normalize("12+3"), "123");
    }

    #[test]
    fn e164() {
        assert_eq!(to_e164("333 1234567", "+39"), "+393331234567");
        assert_eq!(to_e164("+41 79 1234567", "39"), "+41791234567");
        assert_eq!(to_e164("112", "39"), "112");
    }

    #[test]
    fn confronto() {
        assert!(same_number("+39 333 1234567", "3331234567"));
        assert!(!same_number("3331234567", "3331234568"));
        assert!(!same_number("", "123"));
    }

    #[test]
    fn nome_file() {
        assert_eq!(recording_file_name("+39 333", 5, true), "5_in_39333.rdrec");
        assert_eq!(recording_file_name("", 5, false), "5_out_sconosciuto.rdrec");
    }
}
