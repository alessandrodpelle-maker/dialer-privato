//! Non disturbare programmato: la fascia oraria è attiva in questo momento?
//! Logica pura (nessun accesso al telefono), così è provata con i test.

/// `now_min`: minuti dalla mezzanotte; `weekday`: 0 = lunedì … 6 = domenica;
/// `from`/`to`: minuti dalla mezzanotte; `days`: bit 0 = lunedì … bit 6 = domenica.
/// Una fascia che passa la mezzanotte (22:00-07:00) conta per il giorno in cui inizia.
pub fn active(now_min: u32, weekday: u32, from: u32, to: u32, days: u32) -> bool {
    if from == to || from >= 1440 || to >= 1440 || now_min >= 1440 || weekday > 6 {
        return false;
    }
    let (inside, start_day) = if from < to {
        (now_min >= from && now_min < to, weekday)
    } else if now_min >= from {
        (true, weekday)
    } else if now_min < to {
        (true, (weekday + 6) % 7)
    } else {
        (false, weekday)
    };
    inside && days & (1 << start_day) != 0
}

#[cfg(test)]
mod tests {
    use super::active;
    const ALL: u32 = 0b111_1111;
    const WEEKDAYS: u32 = 0b001_1111;
    fn hm(h: u32, m: u32) -> u32 { h * 60 + m }

    #[test]
    fn fascia_nello_stesso_giorno() {
        assert!(active(hm(13, 0), 0, hm(12, 0), hm(14, 0), ALL));
        assert!(active(hm(12, 0), 0, hm(12, 0), hm(14, 0), ALL)); // inizio incluso
        assert!(!active(hm(14, 0), 0, hm(12, 0), hm(14, 0), ALL)); // fine esclusa
        assert!(!active(hm(11, 59), 0, hm(12, 0), hm(14, 0), ALL));
    }

    #[test]
    fn fascia_notturna() {
        let (f, t) = (hm(22, 0), hm(7, 0));
        assert!(active(hm(23, 30), 2, f, t, ALL));
        assert!(active(hm(0, 0), 3, f, t, ALL));
        assert!(active(hm(6, 59), 3, f, t, ALL));
        assert!(!active(hm(7, 0), 3, f, t, ALL));
        assert!(!active(hm(21, 59), 3, f, t, ALL));
    }

    #[test]
    fn conta_il_giorno_di_inizio() {
        let (f, t) = (hm(22, 0), hm(7, 0));
        // solo dal lunedì al venerdì: venerdì notte sì (anche sabato alle 3), sabato notte no
        assert!(active(hm(23, 0), 4, f, t, WEEKDAYS));
        assert!(active(hm(3, 0), 5, f, t, WEEKDAYS));
        assert!(!active(hm(23, 0), 5, f, t, WEEKDAYS));
        assert!(!active(hm(3, 0), 6, f, t, WEEKDAYS));
        // domenica notte no, ma lunedì all'una (iniziata domenica) no; lunedì notte sì
        assert!(!active(hm(1, 0), 0, f, t, WEEKDAYS));
        assert!(active(hm(1, 0), 1, f, t, WEEKDAYS));
    }

    #[test]
    fn valori_non_validi() {
        assert!(!active(hm(10, 0), 0, hm(10, 0), hm(10, 0), ALL)); // fascia vuota
        assert!(!active(hm(10, 0), 0, hm(9, 0), hm(11, 0), 0)); // nessun giorno
        assert!(!active(2000, 0, hm(9, 0), hm(11, 0), ALL));
        assert!(!active(hm(10, 0), 9, hm(9, 0), hm(11, 0), ALL));
    }
}
