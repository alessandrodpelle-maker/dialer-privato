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

/// Rubrica già convertita in cifre T9, preparata una volta sola: a ogni tasto
/// premuto si confrontano solo stringhe di cifre, senza conversioni né allocazioni.
pub struct Index {
    entries: Vec<Entry>,
}

struct Entry {
    words: Vec<String>,
    full: String,
    initials: String,
    digits: String,
}

impl Index {
    pub fn new<'a>(contacts: impl IntoIterator<Item = (&'a str, &'a str)>) -> Self {
        let entries = contacts
            .into_iter()
            .map(|(name, number)| {
                let words: Vec<String> = name
                    .split(|c: char| c.is_whitespace() || c == '-' || c == '.')
                    .filter(|w| !w.is_empty())
                    .map(|w| w.chars().filter_map(letter_digit).collect())
                    .collect();
                Entry {
                    full: words.concat(),
                    initials: words.iter().filter_map(|w| w.chars().next()).collect(),
                    words,
                    digits: number.chars().filter(|c| c.is_ascii_digit()).collect(),
                }
            })
            .collect();
        Index { entries }
    }

    pub fn len(&self) -> usize {
        self.entries.len()
    }

    pub fn is_empty(&self) -> bool {
        self.entries.is_empty()
    }

    /// Punteggi come [`score`] per tutti i contatti, nello stesso ordine (-1 = nessuna corrispondenza).
    pub fn scores(&self, query: &str) -> Vec<i32> {
        let q: String = query.chars().filter(|c| c.is_ascii_digit()).collect();
        if q.is_empty() {
            return vec![-1; self.entries.len()];
        }
        self.entries
            .iter()
            .map(|e| {
                if e.full.starts_with(&q) {
                    3
                } else if e.words.iter().any(|w| w.starts_with(&q)) {
                    2
                } else if q.len() > 1 && e.initials.starts_with(&q) {
                    1
                } else if e.digits.contains(&q) {
                    0
                } else {
                    -1
                }
            })
            .collect()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn input_strani() {
        let strani = ["", "*", "#", "+", "0", "١٢٣", "３３３", "📞", "ß", "İ", "Ǆ", "\u{0}", "a\u{301}"];
        for q in strani {
            for name in strani {
                for num in strani {
                    let _ = score(q, name, num);
                }
            }
        }
        let lungo = "7".repeat(5000);
        let _ = score(&lungo, &"pqrs".repeat(2000), &lungo);
        for k in strani {
            let _ = crate::aziende::key(k, "39");
            let _ = crate::aziende::key(k, "");
        }
    }

    #[test]
    fn indice_uguale_al_calcolo_diretto() {
        let names: Vec<(String, String)> = (0..500)
            .map(|i| (format!("Nome{} Cognome{} Élise", i, i * 7), format!("+39 3{:09}", i * 12345)))
            .collect();
        let idx = Index::new(names.iter().map(|(a, b)| (a.as_str(), b.as_str())));
        for q in ["6", "627", "2", "39", "12345", "35", ""] {
            let fast = idx.scores(q);
            for (i, (n, num)) in names.iter().enumerate() {
                assert_eq!(fast[i], score(q, n, num).map(i32::from).unwrap_or(-1), "query {q} contatto {i}");
            }
        }
    }

    #[test]
    fn indice_veloce_con_5000_contatti() {
        let names: Vec<(String, String)> = (0..5000)
            .map(|i| (format!("Contatto Numero{i} Prova"), format!("+39 333 {:07}", i)))
            .collect();
        let idx = Index::new(names.iter().map(|(a, b)| (a.as_str(), b.as_str())));
        let t = std::time::Instant::now();
        for q in ["2", "26", "266", "2668", "333", "3331"] {
            let _ = idx.scores(q);
        }
        let per_key = t.elapsed().as_secs_f64() * 1000.0 / 6.0;
        let t = std::time::Instant::now();
        for q in ["2", "26", "266", "2668", "333", "3331"] {
            for (n, num) in &names {
                let _ = score(q, n, num);
            }
        }
        let old = t.elapsed().as_secs_f64() * 1000.0 / 6.0;
        println!("T9 su 5000 contatti: {per_key:.2} ms per tasto con indice, {old:.2} ms senza");
        assert!(per_key < old);
    }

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
