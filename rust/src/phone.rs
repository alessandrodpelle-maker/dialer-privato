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
    format!("+{cc}{}", strip_trunk(&n, cc))
}

/// Toglie il prefisso nazionale ("trunk") prima di aggiungere quello internazionale:
/// in quasi tutti i paesi lo 0 iniziale sparisce (030… in Germania → +49 30…), ma non in
/// Italia, San Marino e Vaticano (02… → +39 02…). Alcuni paesi usano altre cifre.
pub fn strip_trunk<'a>(n: &'a str, cc: &str) -> &'a str {
    match cc {
        // lo 0 fa parte del numero
        "39" | "378" | "379" => n,
        // Nord America: "1" iniziale prima di 10 cifre
        "1" if n.len() == 11 => n.strip_prefix('1').unwrap_or(n),
        // Russia e Kazakistan: "8" iniziale prima di 10 cifre
        "7" if n.len() == 11 => n.strip_prefix('8').unwrap_or(n),
        // Ungheria: "06"
        "36" => n.strip_prefix("06").unwrap_or(n),
        _ => n.strip_prefix('0').unwrap_or(n),
    }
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
        // prefisso nazionale per paese
        assert_eq!(to_e164("02 1234567", "39"), "+39021234567");
        assert_eq!(to_e164("030 1234567", "49"), "+49301234567");
        assert_eq!(to_e164("01 23 45 67 89", "33"), "+33123456789");
        assert_eq!(to_e164("07700 900123", "44"), "+447700900123");
        assert_eq!(to_e164("1 212 555 0100", "1"), "+12125550100");
        assert_eq!(to_e164("212 555 0100", "1"), "+12125550100");
        assert_eq!(to_e164("8 495 123 4567", "7"), "+74951234567");
        assert_eq!(to_e164("06 1 234 5678", "36"), "+3612345678");
        assert_eq!(to_e164("0549 123456", "378"), "+3780549123456");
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
