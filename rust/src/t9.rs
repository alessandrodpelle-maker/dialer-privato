//! Ricerca "smart dial" stile AOSP: le cifre del tastierino trovano contatti
//! per nome (T9) o per numero, tutto in locale.

fn letter_digit(c: char) -> Option<char> {
    let c = deaccent(c.to_ascii_lowercase());
    Some(match c {
        'a'..='c' => '2',
        'd'..='f' => '3',
        'g'..='i' => '4',
        'j'..='l' => '5',
        'm'..='o' => '6',
        'p'..='s' => '7',
        't'..='v' => '8',
        'w'..='z' => '9',
        '0'..='9' => c,
        _ => return None,
    })
}

fn deaccent(c: char) -> char {
    match c {
        'à' | 'á' | 'â' | 'ä' | 'ã' | 'å' | 'À' | 'Á' => 'a',
        'è' | 'é' | 'ê' | 'ë' | 'È' | 'É' => 'e',
        'ì' | 'í' | 'î' | 'ï' | 'Ì' | 'Í' => 'i',
        'ò' | 'ó' | 'ô' | 'ö' | 'õ' | 'Ò' | 'Ó' => 'o',
        'ù' | 'ú' | 'û' | 'ü' | 'Ù' | 'Ú' => 'u',
        'ç' => 'c',
        'ñ' => 'n',
        other => other,
    }
}

/// Punteggio di corrispondenza (più alto = migliore), `None` se non corrisponde.
/// - 3: il nome completo inizia con la query
/// - 2: una parola del nome inizia con la query
/// - 1: le iniziali delle parole iniziano con la query (es. "MR" -> Mario Rossi)
/// - 0: il numero contiene la query
pub fn score(query: &str, name: &str, number: &str) -> Option<u8> {
    let q: String = query.chars().filter(|c| c.is_ascii_digit()).collect();
    if q.is_empty() {
        return None;
    }
    let words: Vec<String> = name
        .split(|c: char| c.is_whitespace() || c == '-' || c == '.')
        .filter(|w| !w.is_empty())
        .map(|w| w.chars().filter_map(letter_digit).collect())
        .collect();
    let full: String = words.concat();
    if full.starts_with(&q) {
        return Some(3);
    }
    if words.iter().any(|w| w.starts_with(&q)) {
        return Some(2);
    }
    let initials: String = words.iter().filter_map(|w| w.chars().next()).collect();
    if q.len() > 1 && initials.starts_with(&q) {
        return Some(1);
    }
    let digits: String = number.chars().filter(|c| c.is_ascii_digit()).collect();
    if digits.contains(&q) {
        return Some(0);
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn t9() {
        assert_eq!(score("627", "Mario Rossi", "333"), Some(3)); // "mar"
        assert_eq!(score("7677", "Mario Rossi", "333"), Some(2)); // "ross"
        assert_eq!(score("67", "Mario Rossi", "333"), Some(1)); // M R
        assert_eq!(score("1234", "Mario Rossi", "+39 331 234 5"), Some(0));
        assert_eq!(score("9", "Mario Rossi", "333"), None);
        assert_eq!(score("3", "Élise", ""), Some(3));
    }
}
