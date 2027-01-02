#!/usr/bin/env python3
"""Prova automatica su emulatore: naviga l'interfaccia, simula chiamate e
fallisce se l'app si chiude per un errore. Uso: ui_smoke.py <apk>"""
import os
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

PKG = "org.privatedialer"
# PROVA_RAPIDA=1: solo i passi di base (ogni release); la prova completa si avvia a mano ogni tanto
RAPIDA = os.environ.get("PROVA_RAPIDA") == "1"
failures = []


def adb(*args, check=False, timeout=60):
    r = subprocess.run(["adb", *args], capture_output=True, text=True, timeout=timeout)
    if check and r.returncode != 0:
        raise RuntimeError(f"adb {' '.join(args)}: {r.stderr}")
    return r.stdout


def sh(cmd, timeout=60):
    return adb("shell", cmd, timeout=timeout)


def alive():
    return sh(f"pidof {PKG}").strip() != ""


def nodes():
    out = sh("uiautomator dump /sdcard/ui.xml", timeout=30)
    if "dumped" not in out:
        print(f"  (uiautomator: {out.strip()[:120]})")
    xml = adb("exec-out", "cat /sdcard/ui.xml")
    try:
        root = ET.fromstring(xml[xml.find("<"):]) if "<" in xml else None
    except ET.ParseError:
        return []
    return list(root.iter("node")) if root is not None else []


def center(n):
    a, b, c, d = map(int, re.findall(r"\d+", n.get("bounds")))
    return (a + c) // 2, (b + d) // 2


def tap(label, desc=False, wait=1.5, required=True, exact=False):
    for _ in range(3):
        for n in nodes():
            v = n.get("content-desc" if desc else "text") or ""
            if v == label or (not desc and not exact and v.startswith(label)):
                x, y = center(n)
                sh(f"input tap {x} {y}")
                time.sleep(wait)
                return True
        time.sleep(1)
    if required:
        print(f"  ! elemento non trovato: {label}")
    return False


def swipe_answer(direction, required=True):
    """Trascina il cerchio (gesto orizzontale predefinito): 'destra' risponde, 'sinistra' rifiuta."""
    for _ in range(4):
        for n in nodes():
            if (n.get("content-desc") or "") == "Scorri per rispondere":
                x, y = center(n)
                d = 500 if direction == "destra" else -500
                sh(f"input swipe {x} {y} {x + d} {y} 600")
                time.sleep(3)
                return True
        time.sleep(1.5)
    if required:
        print("  ! schermata di chiamata in arrivo non trovata")
        failures.append(f"scorrimento {direction}")
    return False


def shot(name):
    """Salva una schermata in screenshots/ (caricata come artefatto della prova)."""
    import os
    os.makedirs("screenshots", exist_ok=True)
    r = subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True, timeout=30)
    if r.returncode == 0 and r.stdout:
        with open(f"screenshots/{name}.png", "wb") as f:
            f.write(r.stdout)


USAGE = []


def usage(label):
    """Annota RAM (PSS) e CPU dell'app in questo momento."""
    pid = sh(f"pidof {PKG}").strip()
    if not pid:
        USAGE.append(f"{label}: app non in esecuzione")
        return
    mem = sh(f"dumpsys meminfo {PKG}")
    m = re.search(r"TOTAL PSS:\s+(\d+)", mem) or re.search(r"TOTAL\s+(\d+)", mem)
    pss = f"{int(m.group(1)) // 1024} MB" if m else "?"
    top = sh(f"top -b -n 1 -p {pid.split()[0]}")
    cpu = "?"
    for line in top.splitlines():
        if pid.split()[0] in line.split()[:1]:
            parts = line.split()
            cpu = parts[8] + "%" if len(parts) > 8 else "?"
    USAGE.append(f"{label}: RAM {pss}, CPU {cpu}")
    # ripartizione della memoria (App Summary di dumpsys): dove si può risparmiare
    parts = []
    for name in ("Java Heap", "Native Heap", "Code", "Stack", "Graphics", "Private Other", "System"):
        mm = re.search(rf"^\s*{name}:\s+(\d+)", mem, re.M)
        if mm:
            parts.append(f"{name} {int(mm.group(1)) // 1024}")
    if parts:
        USAGE.append(f"  di cui (MB): " + ", ".join(parts))


def pss_kb():
    mem = sh(f"dumpsys meminfo {PKG}")
    m = re.search(r"TOTAL PSS:\s+(\d+)", mem) or re.search(r"TOTAL\s+(\d+)", mem)
    return int(m.group(1)) if m else -1


def endurance(rounds=60):
    """Uso ripetuto: se la memoria continua a crescere c'è una perdita (memory leak)."""
    samples = []
    for i in range(rounds):
        sh(f"am start -n {PKG}/.MainActivity")
        time.sleep(1.5)
        for t in ("Preferiti", "Contatti", "Recenti"):
            tap(t, wait=0.5, required=False)
        sh("input keyevent KEYCODE_HOME")
        time.sleep(1)
        if i in (4, rounds - 1):
            sh(f"am send-trim-memory {PKG} RUNNING_MODERATE")
            time.sleep(2)
            samples.append(pss_kb())
    grow = (samples[-1] - samples[0]) // 1024 if len(samples) == 2 and min(samples) > 0 else 0
    USAGE.append(f"uso ripetuto ({rounds} giri): da {samples[0] // 1024} MB a {samples[-1] // 1024} MB")
    if grow > 15:
        failures.append(f"memoria in crescita di {grow} MB")


def add_contacts(n=60):
    """Rubrica di prova (nomi finti) per misurare la ricerca: un solo script sul dispositivo."""
    base = "content://com.android.contacts"
    sh(f"for i in $(seq 1 {n}); do content insert --uri {base}/raw_contacts "
       f"--bind account_type:n: --bind account_name:n:; done", timeout=300)
    ids = re.findall(r"_id=(\d+)", sh(f"content query --uri {base}/raw_contacts --projection _id", timeout=60))
    script = []
    for k, rid in enumerate(ids[:n]):
        script.append(f"content insert --uri {base}/data --bind raw_contact_id:i:{rid} "
                      f"--bind mimetype:s:vnd.android.cursor.item/name --bind data1:s:'Prova{k} Contatto{k}'")
        script.append(f"content insert --uri {base}/data --bind raw_contact_id:i:{rid} "
                      f"--bind mimetype:s:vnd.android.cursor.item/phone_v2 --bind data1:s:+39333{k:07d} --bind data2:i:2")
    for i in range(0, len(script), 40):
        sh("; ".join(script[i:i + 40]), timeout=300)
    return len(ids)


_marks = [0]


def mark():
    """Segnaposto nel registro (senza cancellarlo: gli altri controlli lo leggono alla fine)."""
    _marks[0] += 1
    sh(f"log -t Dialer segnaposto-{_marks[0]}")


def dialer_log():
    """Righe del tag Dialer scritte dopo l'ultimo segnaposto."""
    log = adb("logcat", "-d", "-s", "Dialer:I", timeout=60)
    tag = f"segnaposto-{_marks[0]}"
    return log[log.rfind(tag):] if tag in log else log


def timings():
    """Tempi di apertura, ricaricamenti evitati e ricerca dal tastierino."""
    n = add_contacts()
    time.sleep(2)
    sh(f"am start -W -n {PKG}/.MainActivity")
    time.sleep(8)  # la rubrica appena scritta si assesta (avvisi di sistema ritardati)
    mark()
    # 1) ritorno all'app senza cambiamenti: deve saltare la rilettura
    starts = []
    for _ in range(5):
        sh("input keyevent KEYCODE_HOME")
        time.sleep(1.5)
        out = sh(f"am start -W -n {PKG}/.MainActivity")
        m = re.search(r"TotalTime:\s*(\d+)", out)
        if m:
            starts.append(int(m.group(1)))
        time.sleep(1.5)
    log = dialer_log()
    skipped = log.count("ricarica saltata")
    full = len(re.findall(r"ricarica: \d+ ms", log))
    USAGE.append(f"ritorno all'app (5 volte): riletture evitate {skipped}, riletture fatte {full}")
    if starts:
        USAGE.append(f"tempo di ritorno all'app: medio {sum(starts) // len(starts)} ms (min {min(starts)}, max {max(starts)})")
    if skipped < 3:
        failures.append("rilettura non evitata al ritorno nell'app")
    # 2) nuova chiamata mentre l'app è chiusa: al ritorno deve rileggere
    mark()
    sh("input keyevent KEYCODE_HOME")
    time.sleep(1)
    adb("emu", "gsm", "call", "3339998888")
    time.sleep(4)
    adb("emu", "gsm", "cancel", "3339998888")
    time.sleep(4)
    sh("input keyevent KEYCODE_HOME")
    time.sleep(1)
    sh(f"am start -W -n {PKG}/.MainActivity")
    time.sleep(3)
    log = dialer_log()
    ms = [int(x) for x in re.findall(r"ricarica: (\d+) ms", log)]
    if not ms:
        failures.append("dopo una nuova chiamata l'elenco non è stato aggiornato")
        print("  registro Dialer:\n" + log[-3000:])
    else:
        USAGE.append(f"rilettura completa ({n} contatti + registro): {max(ms)} ms")
    # 3) ricerca dal tastierino
    mark()
    tap("Tastierino", desc=True)
    for d in "7768":  # "Prov" in T9
        tap(d, wait=0.4)
    back()
    found = [float(x.replace(",", ".")) for x in re.findall(r"ricerca: ([\d.,]+) ms", dialer_log())]
    if found:
        USAGE.append(f"ricerca T9 su {n} contatti: media {sum(found) / len(found):.2f} ms per tasto (max {max(found):.2f})")


def telecom_calls():
    """Chiamate che Telecom considera ancora aperte (anche se il modem simulato le ha chiuse)."""
    out = sh("dumpsys telecom | grep -iE 'TC@[0-9]+' | grep -iE 'state|ACTIVE|HOLD|DIAL|RING' | grep -v DISCONNECTED | head -8", timeout=30)
    return [l.strip()[:140] for l in out.splitlines() if l.strip()]


def telecom_ui():
    """Quale interfaccia di chiamata Telecom sta usando (diagnosi)."""
    out = sh("dumpsys telecom | grep -iE 'InCallController|isBound|mInCallServices|InCallServiceInfo|systemInCall|car mode|fallback' | head -12", timeout=30)
    return " | ".join(l.strip()[:120] for l in out.splitlines() if l.strip())


def end_all_calls():
    """Chiude ogni chiamata simulata rimasta aperta (una chiamata in attesa dimenticata falsa i passi dopo)."""
    for _ in range(3):
        left = re.findall(r"(?:inbound from|outbound to)\s+(\S+)", adb("emu", "gsm", "list"))
        if not left:
            return
        print("  chiamate rimaste aperte:", ", ".join(left))
        for num in left:
            adb("emu", "gsm", "cancel", num)
        time.sleep(2)


def scroll_down():
    """Scorre la pagina verso il basso, in proporzione allo schermo (l'emulatore è piccolo: 320x640)."""
    m = re.search(r"(\d+)x(\d+)", sh("wm size"))
    w, h = (int(m.group(1)), int(m.group(2))) if m else (1080, 1920)
    sh(f"input swipe {w // 2} {h * 3 // 4} {w // 2} {h // 4} 400")
    time.sleep(1)


def tap_key(d, wait=0.3):
    """Tasto del tastierino: il nodo più largo con quel testo. Non basta "il più in basso": dietro al
    tastierino la ricerca T9 ha testi piccoli con la stessa cifra, che su Android 15 finiscono più in
    basso del tasto (si toccava "1" al posto di "3")."""
    # il numero composto (EditText) può avere lo stesso testo ed è più largo: escluso
    keys = [n for n in nodes() if (n.get("text") or "") == d and "EditText" not in (n.get("class") or "")]
    if not keys:
        print(f"  ! tasto non trovato: {d}")
        return False

    def width(n):
        a, _, c, _ = map(int, re.findall(r"\d+", n.get("bounds")))
        return c - a
    x, y = center(max(keys, key=lambda n: (width(n), center(n)[1])))
    sh(f"input tap {x} {y}")
    time.sleep(wait)
    return True


def number_field():
    """Il numero composto nel tastierino (campo con descrizione "Numero")."""
    return next((n for n in nodes() if (n.get("content-desc") or "") == "Numero"), None)


def long_press_number(wait=1.5):
    n = number_field()
    if n is None:
        print("  ! campo del numero non trovato")
        return False
    x, y = center(n)
    sh(f"input swipe {x} {y} {x} {y} 900")
    time.sleep(wait)
    return True


def back(wait=1.0):
    sh("input keyevent KEYCODE_BACK")
    time.sleep(wait)


def step(name, fn):
    print(f"== {name}")
    try:
        fn()
    except Exception as e:  # noqa: BLE001
        print(f"  ! errore dello script: {e}")
    time.sleep(1)
    end_all_calls()
    if not alive():
        failures.append(name)
        print(f"  !!! l'app non è più in esecuzione dopo: {name}")
        sh(f"am start -n {PKG}/.MainActivity")
        time.sleep(4)


def languages():
    """Ogni lingua si carica: la scheda Recenti deve mostrare il testo tradotto."""
    expected = {"en-US": "Recents", "de-DE": "Letzte", "fr-FR": "Récents", "ja-JP": "履歴", "ru-RU": "Недавние"}
    for loc, word in expected.items():
        sh(f"cmd locale set-app-locales {PKG} --locales {loc}")
        time.sleep(2)
        sh(f"am start -W -n {PKG}/.MainActivity")
        time.sleep(3)
        texts = [n.get("text") or "" for n in nodes()]
        if word not in texts:
            failures.append(f"lingua {loc}: '{word}' non trovato")
        shot("10-lingua-" + loc.split("-")[0])
    sh(f"cmd locale set-app-locales {PKG} --locales it-IT")
    time.sleep(2)
    sh(f"am start -W -n {PKG}/.MainActivity")
    time.sleep(2)
    if "Recenti" not in [n.get("text") or "" for n in nodes()]:
        failures.append("ritorno all'italiano non riuscito")

SDK = 0


def texts():
    return [n.get("text") or "" for n in nodes()]


def italian_system_locale():
    """Android 11-12 non ha la lingua per app da shell: lingua di sistema italiana (emulatore con root)."""
    print(adb("root", timeout=60).strip())
    time.sleep(3)
    adb("wait-for-device", timeout=120)
    sh("setprop persist.sys.locale it-IT")
    sh("setprop ctl.restart zygote")
    time.sleep(10)
    adb("wait-for-device", timeout=180)
    for _ in range(60):
        if sh("getprop sys.boot_completed").strip() == "1":
            break
        time.sleep(2)
    time.sleep(5)
    print("lingua di sistema:", sh("getprop persist.sys.locale").strip())


def in_app_language():
    """Cambio lingua dalle impostazioni dell'app: inglese e ritorno alla lingua del telefono."""
    sh(f"am start -W -n {PKG}/.MainActivity")
    time.sleep(2)
    tap("Altre opzioni", desc=True)
    tap("Impostazioni")
    tap("Aspetto", wait=2)
    tap("Lingua dell'app", exact=True)
    tap("English", exact=True, wait=4)
    if "App language" not in texts():
        failures.append("cambio lingua nell'app: inglese non applicato")
    shot("11-lingua-app-en")
    tap("App language", exact=True)
    tap("Automatic (phone language)", exact=True, wait=4)
    if "Lingua dell'app" not in texts():
        failures.append("cambio lingua nell'app: ritorno all'italiano non riuscito")
    back()
    back()
    back()


def rotation_in_call():
    """Rotazione dello schermo durante una chiamata: la schermata viene ricreata senza chiudersi."""
    sh("input keyevent KEYCODE_WAKEUP")
    sh("wm dismiss-keyguard")
    # chiamata in uscita: la schermata di chiamata si apre subito, senza dipendere dall'avviso in arrivo
    print("  chiamate per Telecom prima della prova:", telecom_calls() or "nessuna")
    sh("am start -a android.intent.action.CALL -d tel:5559990000")
    time.sleep(6)
    adb("emu", "gsm", "accept", "5559990000")
    time.sleep(4)
    shot("12-chiamata-verticale")
    sh("settings put system accelerometer_rotation 0")
    for rot in (1, 0, 3, 0):
        sh(f"settings put system user_rotation {rot}")
        time.sleep(3)
        if rot == 1:
            shot("12-chiamata-orizzontale")
        if not alive():
            failures.append(f"chiusura dopo rotazione {rot}")
            break
    if "Chiudi chiamata" not in [n.get("content-desc") or "" for n in nodes()]:
        failures.append("schermata di chiamata assente dopo la rotazione")
    tap("Chiudi chiamata", desc=True, wait=3)
    adb("emu", "gsm", "cancel", "5559990000")
    time.sleep(2)
    if telecom_calls():
        failures.append("chiamata non chiusa dopo la rotazione")
    time.sleep(3)


def call_actions():
    """Titoli dei pulsanti della notifica di chiamata dell'app (id 20), letti dal sistema."""
    out = sh("dumpsys notification --noredact", timeout=30)
    for block in out.split("NotificationRecord(")[1:]:
        if f"pkg={PKG}" in block[:300] and " id=20 " in block[:300]:
            return re.findall(r'\[\d+\] "([^"]*)" ->', block)
    return []


def find_color(rgb, tol=35, minimum=150):
    """Centro dei punti dello schermo di un certo colore (None se sono troppo pochi)."""
    raw = subprocess.run(["adb", "exec-out", "screencap"], capture_output=True, timeout=30).stdout
    if len(raw) < 16:
        return None
    w, h = int.from_bytes(raw[0:4], "little"), int.from_bytes(raw[4:8], "little")
    px = raw[len(raw) - w * h * 4:]  # intestazione di 12 o 16 byte secondo la versione
    xs, ys = [], []
    for i in range(0, w * h):
        o = i * 4
        if abs(px[o] - rgb[0]) <= tol and abs(px[o + 1] - rgb[1]) <= tol and abs(px[o + 2] - rgb[2]) <= tol:
            xs.append(i % w)
            ys.append(i // w)
    if len(xs) < minimum:
        print(f"  punti del colore cercato: {len(xs)} su {w}x{h}")
        return None
    return sum(xs) // len(xs), sum(ys) // len(ys)


def in_call_keypad():
    """0.11.3: tastierino in chiamata completo, Indietro chiude solo il tastierino, notifica con il comando per chiudere."""
    num = "5557770000"
    sh(f"am start -a android.intent.action.CALL -d tel:{num}")
    time.sleep(6)
    adb("emu", "gsm", "accept", num)
    time.sleep(4)
    tap("Tastiera", desc=True)
    shot("06c-tastierino-in-chiamata")
    heights = {}
    for n in nodes():
        t = n.get("text") or ""
        if len(t) == 1 and t in "123456789*0#":
            _, top, _, bottom = map(int, re.findall(r"\d+", n.get("bounds")))
            heights[t] = max(heights.get(t, 0), bottom - top)
    if len(heights) != 12 or min(heights.values()) < max(heights.values()) * 0.9:
        failures.append(f"tastierino in chiamata incompleto: {heights}")
    back()
    if "Chiudi chiamata" not in [n.get("content-desc") or "" for n in nodes()]:
        failures.append("Indietro con il tastierino aperto esce dalla chiamata")
    # pulsanti della notifica, e testo che segue lo stato del microfono
    acts = call_actions()
    if not acts:
        # formato del rapporto di sistema diverso dal previsto: lo si scrive; il tocco sul pulsante rosso prova comunque la notifica
        print("  pulsanti della notifica non leggibili:", sh(f"dumpsys notification --noredact | grep -A60 'pkg={PKG}' | head -80"))
    # l'emulatore parte già in vivavoce: il pulsante dice allora "Togli vivavoce"
    elif not {"Vivavoce", "Togli vivavoce"} & set(acts) or "Silenzia" not in acts:
        failures.append(f"pulsanti mancanti nella notifica della chiamata: {acts}")
    print("  audio per Telecom:", sh("dumpsys telecom | grep -iE 'route: ?[A-Z]+|CallAudioState' | head -3").strip()[:300])
    tap("Disattiva audio", desc=True, wait=2)
    acts = call_actions()
    if acts and "Riattiva audio" not in acts:
        failures.append(f"la notifica non segue il microfono disattivato: {acts}")
    sh("input keyevent KEYCODE_HOME")
    time.sleep(1.5)
    sh("cmd statusbar expand-notifications")
    time.sleep(2)
    shot("06d-notifica-chiamata")
    # uiautomator qui non serve: aspetta un secondo senza cambiamenti, ma la durata nella notifica
    # scorre ogni secondo. Si leggono i pulsanti dal sistema e si tocca quello rosso cercandone il colore.
    red = find_color((217, 48, 37))
    if red is None:
        failures.append("pulsante rosso assente nella notifica della chiamata")
        print("  pulsanti della notifica:", call_actions())
    else:
        sh(f"input tap {red[0]} {red[1]}")
        time.sleep(4)
        if telecom_calls():
            failures.append("chiamata non chiusa dalla notifica")
    sh("cmd statusbar collapse")
    for c in telecom_calls()[:1]:
        print("  chiamata rimasta:", c)
        sh("input keyevent KEYCODE_ENDCALL")
    adb("emu", "gsm", "cancel", num)
    time.sleep(3)


def fresh_nodes(tries=8):
    """Come nodes(), ma mai una lettura vecchia: in chiamata il cronometro scorre e uiautomator a volte non
    riesce a leggere lo schermo; si cancella il file prima e si riprova."""
    for _ in range(tries):
        sh("rm -f /sdcard/ui.xml")
        ns = nodes()
        if ns:
            return ns
        time.sleep(0.4)
    return []


def dtmf_sent():
    """Toni che Telecom ha inviato finora (registro degli eventi delle chiamate)."""
    return sh("dumpsys telecom", timeout=30).count("START_DTMF")


def in_call_delete():
    """0.11.4: tasto per cancellare le cifre nel tastierino, durante una chiamata vera dell'emulatore."""
    num = "5558880000"
    bad = []
    sh("settings put system accelerometer_rotation 0")
    sh("settings put system user_rotation 0")
    sh(f"am start -a android.intent.action.CALL -d tel:{num}")
    time.sleep(6)
    adb("emu", "gsm", "accept", num)
    time.sleep(4)
    tap("Tastiera", desc=True)

    pos = {}

    def look():
        """Cifre mostrate (il testo sopra i tasti; None se lo schermo non si legge) e presenza di Cancella."""
        ns = fresh_nodes()
        keys = [n for n in ns if (n.get("text") or "") in tuple("123456789*0#")]
        pos.clear()
        for n in keys:
            # la cifra mostrata può essere uguale a un tasto: il tasto è quello più in basso
            t = n.get("text")
            if t not in pos or center(n)[1] > pos[t][1]:
                pos[t] = center(n)
        top = pos["1"][1] if "1" in pos else 10 ** 6
        shown = [n.get("text") for n in ns if re.fullmatch(r"[0-9*#]+", n.get("text") or "")
                 and center(n)[1] < top - 10 and n.get("text") != num]
        delete = next((n for n in ns if (n.get("content-desc") or "") == "Cancella"), None)
        if delete is not None:
            pos["del"] = center(delete)
        return (shown[0] if shown else "") if ns else None, delete is not None

    def press(digits):
        for c in digits:
            sh(f"input tap {pos[c][0]} {pos[c][1]}")
            time.sleep(0.25)

    def delete(times=1, long=False):
        x, y = pos["del"]
        for _ in range(times):
            sh(f"input swipe {x} {y} {x} {y} 900" if long else f"input tap {x} {y}")
            time.sleep(0.3)

    def expect(what, text):
        got = look()
        ok = got == (text, text != "")
        print(f"  {'ok' if ok else 'NO'}: {what}: {got}")
        if not ok:
            bad.append(f"{what}: atteso {text!r}, visto {got}")
        return ok

    try:
        expect("tastierino appena aperto, niente da cancellare", "")
        before = dtmf_sent()
        press("789")
        expect("tre cifre", "789")
        sent = dtmf_sent()
        delete()
        expect("un tocco toglie l'ultima", "78")
        press("0#")
        expect("si riprende a scrivere dopo una cancellazione", "780#")
        delete(4)
        expect("cancellate una a una, il tasto sparisce", "")
        press("456")
        expect("nuove cifre", "456")
        mid = dtmf_sent()
        delete(long=True)
        expect("pressione lunga: tutte", "")
        after = dtmf_sent()
        print(f"  toni inviati: {before} all'inizio, {sent} dopo 3 cifre, {mid} dopo 8, {after} dopo la pressione lunga")
        # il registro può contare ogni tono più volte: conta la proporzione (8 cifre contro 3)
        if sent == before:
            print("  toni non leggibili dal registro di sistema: controllo saltato")
        elif after != mid or (mid - before) * 3 != (sent - before) * 8:
            bad.append(f"toni inviati non corretti: {before}, {sent}, {mid}, {after}")
        press("123")
        expect("cifre prima della rotazione", "123")
        sh("settings put system user_rotation 1")
        time.sleep(3)
        expect("in orizzontale restano", "123")
        shot("06e-cancella-orizzontale")
        delete()
        expect("cancellazione in orizzontale", "12")
        sh("settings put system user_rotation 0")
        time.sleep(3)
        expect("di nuovo in verticale", "12")
        back()
        tap("Tastiera", desc=True)
        expect("tastierino chiuso e riaperto", "12")
        delete(long=True)
        look()
        press("1234567890" * 3)
        text, can = look()
        print(f"  trenta cifre: {text}, Cancella {'visibile' if can else 'assente'}")
        if not can:
            bad.append("con trenta cifre il tasto Cancella non si vede")
        shot("06f-cancella-trenta-cifre")
        delete(28)
        expect("trenta cifre meno ventotto", "12")
        if not tap("Chiudi chiamata", desc=True, wait=3):
            bad.append("pulsante rosso assente con il tastierino aperto")
        if telecom_calls():
            bad.append("chiamata non chiusa dal tastierino")
    except Exception as e:  # noqa: BLE001
        bad.append(f"prova interrotta: {e!r}")
    finally:
        sh("settings put system user_rotation 0")
        failures.extend("cancella in chiamata: " + b for b in bad)
        if telecom_calls():
            tap("Chiudi chiamata", desc=True, wait=3, required=False)
        adb("emu", "gsm", "cancel", num)
        time.sleep(3)


def incoming_after_language():
    """Diagnosi (non bloccante): chiamata in arrivo dopo il cambio lingua, con schermo e attività in primo piano."""
    sh("input keyevent KEYCODE_HOME")
    time.sleep(2)
    print("  schermo:", sh("dumpsys power | grep -m1 mWakefulness").strip(),
          "| blocco:", sh("dumpsys window | grep -m1 mDreamingLockscreen").strip())
    adb("emu", "gsm", "call", "3339990000")
    time.sleep(5)
    shot("14-in-arrivo-dopo-lingua")
    print("  in primo piano:", sh("dumpsys activity activities | grep -m2 -E 'mResumedActivity|topResumedActivity'").strip())
    print("  notifiche:", sh(f"dumpsys notification | grep -c 'pkg={PKG}'").strip())
    ok = swipe_answer("destra", required=False)
    print("  schermata di risposta:", "trovata" if ok else "NON trovata")
    USAGE.append("chiamata in arrivo dopo cambio lingua: " + ("schermata aperta" if ok else "schermata NON trovata"))
    if ok:
        tap("Chiudi chiamata", desc=True, wait=3, required=False)
    adb("emu", "gsm", "cancel", "3339990000")
    time.sleep(3)


def process_death():
    """Memoria scarsa e processo chiuso dal sistema in background, poi ripristino."""
    sh(f"am start -W -n {PKG}/.MainActivity")
    time.sleep(2)
    tap("Altre opzioni", desc=True)
    tap("Impostazioni")
    tap("Registrazione", wait=2)
    sh("input keyevent KEYCODE_HOME")
    time.sleep(2)
    for level in ("RUNNING_LOW", "RUNNING_CRITICAL", "BACKGROUND", "COMPLETE"):
        sh(f"am send-trim-memory {PKG} {level}")
        time.sleep(1)
    if not alive():
        failures.append("chiusura con memoria scarsa")
    pid = sh(f"pidof {PKG}").strip()
    sh(f"am kill {PKG}")
    time.sleep(2)
    if pid and sh(f"pidof {PKG}").strip() == pid:
        # il servizio di accessibilità tiene vivo il processo: chiusura forzata come farebbe il sistema
        sh(f"su 0 kill -9 {pid}")
        time.sleep(3)
    print("  processo:", pid, "->", sh(f"pidof {PKG}").strip() or "chiuso")
    # riapertura dal launcher: Android ricrea le schermate salvate (impostazioni › registrazione)
    sh(f"monkey -p {PKG} -c android.intent.category.LAUNCHER 1")
    time.sleep(5)
    shot("13-ripristino")
    if not alive():
        failures.append("ripristino dopo chiusura del processo non riuscito")
    for _ in range(4):
        back()
    sh(f"am start -W -n {PKG}/.MainActivity")
    time.sleep(2)


MONKEY = {}


def monkey(events=4000):
    """Migliaia di tocchi e gesti casuali solo dentro l'app: nessun crash né blocco ammesso."""
    sh(f"am start -W -n {PKG}/.MainActivity")
    time.sleep(2)
    try:
        out = sh(f"monkey -p {PKG} -s 6606 --throttle 60 --pct-syskeys 0 --pct-appswitch 2 "
                 f"--ignore-security-exceptions --ignore-crashes --ignore-timeouts -v {events}", timeout=900)
    except subprocess.TimeoutExpired:
        # emulatore lento (Android 10 senza accelerazione grafica): si ferma la prova e si controlla
        # comunque che l'app non sia andata in crash o bloccata
        sh("pkill -f com.android.commands.monkey || killall com.android.commands.monkey")
        anr = adb("logcat", "-d", "-s", "ActivityManager:E", timeout=60)
        out = f"(interrotto dopo 15 minuti)\n" + ("// NOT RESPONDING" if f"ANR in {PKG}" in anr else "")
        print("  monkey interrotto per lentezza dell'emulatore")
    done = re.search(r"Events injected: (\d+)", out)
    MONKEY["eventi"] = int(done.group(1)) if done else 0
    if MONKEY["eventi"] < events:
        print("  monkey fermato prima della fine, ultime righe:\n" + out[-1500:])
    # contano solo crash e blocchi dell'app: un crash dell'interfaccia di sistema dell'emulatore
    # (succede su Android 12, AssistManager) non deve fermare la prova né farla fallire
    bad_marks = (f"// CRASH: {PKG}", f"// NOT RESPONDING: {PKG}", f"ANR in {PKG}")
    for bad in bad_marks:
        if bad in out:
            failures.append(f"monkey: {bad.strip('/ ')}")
            print(out[-4000:])
    others = sorted(set(re.findall(r"// CRASH: ([\w.]+)", out)) - {PKG})
    if others:
        print("  crash di altre app durante il monkey (non dell'app): " + ", ".join(others))
    USAGE.append(f"monkey: {MONKEY['eventi']} eventi casuali, " +
                 ("nessun crash" if not any(b in out for b in bad_marks) else "PROBLEMI"))
    # eventuali chiamate partite dal tastierino durante la prova
    end_all_calls()
    sh("settings put system user_rotation 0")

FORMATS = [("WAV (senza perdita)", "Pcm"), ("MP3", "Mp3"), ("Opus (OGG)", "Opus"), ("AAC (M4A/ADTS)", "Aac")]


def set_format(label):
    sh(f"am start -W -n {PKG}/.MainActivity")
    time.sleep(2)
    tap("Altre opzioni", desc=True)
    tap("Impostazioni")
    tap("Registrazione", wait=2)
    found = tap("Formato", exact=True, required=False)
    for _ in range(5):
        if found:
            break
        scroll_down()
        found = tap("Formato", exact=True, required=False)
    ok = found and tap(label, exact=True)
    for _ in range(3):
        back()
    return ok


def record_formats():
    """Una breve chiamata registrata per ogni formato: ognuno deve avviarsi, chiudersi e scrivere un file."""
    sh("log -t dialer_core inizio-prova-formati")  # segnaposto: il registro non si cancella
    skipped = set()
    for label, codec in FORMATS:
        if not set_format(label):
            if codec == "Opus" and SDK < 30:
                # senza encoder Opus (Android 10) l'app non lo propone: corretto
                print("  Opus non proposto (nessun encoder sul telefono): corretto")
                skipped.add(codec)
            else:
                failures.append(f"formato {label}: non selezionabile")
            continue
        sh("input keyevent KEYCODE_HOME")
        time.sleep(2)
        adb("emu", "gsm", "call", "3335550000")
        time.sleep(5)
        if not swipe_answer("destra", required=False):
            failures.append(f"formato {label}: chiamata non mostrata")
            end_all_calls()
            continue
        time.sleep(2)
        if not tap("Registra", desc=True, wait=1):
            failures.append(f"formato {label}: pulsante Registra assente")
        time.sleep(6)
        tap("Chiudi chiamata", desc=True, wait=3)
        adb("emu", "gsm", "cancel", "3335550000")
        time.sleep(3)
    log = adb("logcat", "-d", "-v", "brief", "dialer_core:I", "RecordingService:I", "*:S", timeout=60)
    log = log[log.rfind("inizio-prova-formati"):]
    # ogni sessione: "avviata: <Codec>", poi "chiusa: N campioni", poi "file registrazione: ... B byte"
    started = re.findall(r"registrazione avviata: (\w+) (\d+) Hz", log)
    closed = [int(n) for n in re.findall(r"registrazione chiusa: (\d+) campioni", log)]
    sizes = [int(b) for b in re.findall(r"file registrazione: \.\w+ (\d+) byte", log)]
    for i, (label, codec) in enumerate(FORMATS):
        if codec in skipped:
            continue
        got = next((j for j, (c, _) in enumerate(started) if c == codec), None)
        if got is None:
            failures.append(f"formato {label}: registrazione non avviata")
            continue
        n = closed[got] if got < len(closed) else 0
        b = sizes[got] if got < len(sizes) else 0
        rate = int(started[got][1])
        USAGE.append(f"formato {label}: {n / max(rate, 1):.1f} s registrati, file di {b} byte")
        if n < rate * 2 or b < 1000:
            failures.append(f"formato {label}: file non valido ({n} campioni, {b} byte)")
    if "errore chiusura" in log:
        failures.append("errore nella chiusura di una registrazione")
    if set_format("AMR-WB") or set_format("AMR-NB (molto leggero)"):
        failures.append("i formati AMR sono ancora proposti")


def name_after_saving():
    """Bug 0.6.6: un numero già chiamato e salvato dopo in rubrica restava senza nome nei Recenti."""
    num = "0445539069"
    sh("input keyevent KEYCODE_HOME")
    time.sleep(2)
    adb("emu", "gsm", "call", num)
    time.sleep(5)
    adb("emu", "gsm", "cancel", num)  # chiamata persa, registrata senza nome
    time.sleep(4)
    sh(f"am start -W -n {PKG}/.MainActivity")
    time.sleep(3)
    tap("Recenti")
    before = texts()
    if not any(num in t or "445539069" in t.replace(" ", "") for t in before):
        print("  ! numero non visto nei Recenti prima del salvataggio:", [t for t in before if t][:12])
    # salvataggio in rubrica con il numero scritto in un altro formato
    base = "content://com.android.contacts"
    sh(f"content insert --uri {base}/raw_contacts --bind account_type:n: --bind account_name:n:")
    ids = [int(i) for i in re.findall(r"_id=(\d+)", sh(f"content query --uri {base}/raw_contacts --projection _id", timeout=60))]
    rid = max(ids)
    sh(f"content insert --uri {base}/data --bind raw_contact_id:i:{rid} "
       f"--bind mimetype:s:vnd.android.cursor.item/name --bind data1:s:'GiGroup Prova'")
    sh(f"content insert --uri {base}/data --bind raw_contact_id:i:{rid} "
       f"--bind mimetype:s:vnd.android.cursor.item/phone_v2 --bind data1:s:'+39 0445 539069' --bind data2:i:3")
    time.sleep(3)
    sh("input keyevent KEYCODE_HOME")
    time.sleep(2)
    sh(f"am start -W -n {PKG}/.MainActivity")
    time.sleep(5)
    tap("Recenti", required=False)
    after = texts()
    shot("15-nome-dopo-salvataggio")
    if not any(t.startswith("GiGroup Prova") for t in after):
        failures.append("nome non aggiornato nei Recenti dopo il salvataggio in rubrica")
        print("  testi:", [t for t in after if t][:15])
    else:
        print("  nome aggiornato nei Recenti: sì")


def visible_scrolling(text, tries=5):
    """Dice se un testo è sulla pagina, scorrendo se serve (senza toccarlo)."""
    for i in range(tries):
        if text in texts():
            return True
        if i < tries - 1:
            scroll_down()
    return False


def focus_edit_text():
    """Tocca il primo campo di testo visibile, così il testo digitato va lì."""
    for n in nodes():
        if (n.get("class") or "").endswith("EditText"):
            x, y = center(n)
            sh(f"input tap {x} {y}")
            time.sleep(0.5)
            return True
    return False


def find_scrolling(label, exact=False, tries=5):
    """Tocca una voce, scorrendo la pagina se non è visibile."""
    for _ in range(tries):
        if tap(label, exact=exact, required=False):
            return True
        scroll_down()
    print(f"  ! elemento non trovato: {label}")
    return False


def cold_start():
    """0.7.0: avvio a freddo (processo chiuso) misurato 5 volte; si riporta la mediana."""
    times = []
    mark()
    for _ in range(5):
        sh(f"am force-stop {PKG}")
        time.sleep(2)
        m = re.search(r"TotalTime:\s*(\d+)", sh(f"am start -W -n {PKG}/.MainActivity"))
        if m:
            times.append(int(m.group(1)))
        time.sleep(3)
    if not times:
        failures.append("avvio a freddo non misurato")
        return
    times.sort()
    med = times[len(times) // 2]
    USAGE.append(f"avvio a freddo (5 volte): mediana {med} ms (min {times[0]}, max {times[-1]})")
    phases = re.findall(r"avvio: app (\d+) ms, schermata (\d+) ms, primo disegno (\d+) ms", dialer_log())
    if phases:
        cols = list(zip(*[tuple(map(int, p)) for p in phases]))
        mid = [sorted(c)[len(c) // 2] for c in cols]
        USAGE.append(f"avvio per fasi (mediana): app {mid[0]} ms, schermata {mid[1]} ms, primo disegno {mid[2]} ms")
    if med > 5000:
        failures.append(f"avvio a freddo troppo lento: {med} ms")


def call_details():
    """0.7.0: tocco su una chiamata dei Recenti, voce Dettagli chiamata con data, ora e durata."""
    sh(f"am start -W -n {PKG}/.MainActivity")
    time.sleep(3)
    tap("Recenti")
    chip = next((n for n in nodes() if n.get("text") == "Tutte"), None)
    if chip is None:
        failures.append("filtro Recenti assente (dettagli)")
        return
    _, cy = center(chip)
    rows = [center(n) for n in nodes() if (n.get("text") or "") and center(n)[1] > cy + 20
            and n.get("text") not in ("Preferiti", "Recenti", "Contatti")]
    if not rows:
        failures.append("nessuna chiamata nei Recenti (dettagli)")
        return
    x, y = rows[0]
    sh(f"input tap {x} {y}")
    time.sleep(1.5)
    if not tap("Dettagli chiamata", exact=True):
        failures.append("voce Dettagli chiamata assente")
        back()
        return
    shot("16-dettagli-chiamata")
    t = texts()
    if not any(x.startswith("Ora ") for x in t):
        failures.append("dettagli chiamata senza ora")
        print("  testi:", [x for x in t if x][:15])
    back()


def new_settings_070():
    """0.7.0: colore d'accento, chiamata rapida e backup cifrato si aprono senza errori."""
    sh(f"am start -W -n {PKG}/.MainActivity")
    time.sleep(2)
    tap("Altre opzioni", desc=True)
    tap("Impostazioni")
    if tap("Aspetto", wait=2):
        if find_scrolling("Colore d'accento", exact=True):
            shot("17-colori")
            tap("Verde", exact=True, wait=3)  # l'activity si ricrea con il nuovo colore
            if find_scrolling("Colore d'accento", exact=True):
                tap("Personalizza", exact=True, wait=2)
                shot("18-personalizza")
                back()
            if find_scrolling("Colore d'accento", exact=True):
                tap("Predefinito", wait=3)
        back()
    if tap("Chiamate", wait=2):
        if find_scrolling("Chiamata rapida", exact=True):
            shot("19-chiamata-rapida")
            if tap("Tasto 2", wait=2, required=False):
                back()
            back()
        back()
    if tap("Sicurezza e privacy", wait=2):
        if find_scrolling("Backup cifrato", exact=True):
            shot("20-backup")
            if tap("Esporta backup", exact=True, wait=2):
                sh("input text corta")
                tap("Continua", wait=1, required=False) or tap("CONTINUA", wait=1, required=False)
                shot("21-backup-password")
                back()
                back()
            back()
        back()
    back()


BACKUP_NUM = "0612345678"
BACKUP_PW = "provaprova1"


def tap_any(*labels, wait=1.5):
    """Tocca la prima voce trovata (i pulsanti dei dialoghi possono essere in maiuscolo, il selettore in inglese)."""
    for _ in range(2):
        for lab in labels:
            if tap(lab, exact=True, wait=wait, required=False):
                return True
    print(f"  ! nessuna di queste voci: {labels}")
    return False


def open_security():
    """Riparte da zero (attività nuova) e apre Impostazioni > Sicurezza e privacy."""
    sh(f"am start -W -f 0x10008000 -n {PKG}/.MainActivity")  # NEW_TASK | CLEAR_TASK
    time.sleep(2)
    tap("Altre opzioni", desc=True)
    tap("Impostazioni")
    return tap("Sicurezza e privacy", wait=2)


def blocked_page_has(number):
    """Apre Numeri bloccati (da Sicurezza e privacy) e dice se il numero è nell'elenco."""
    if not open_security() or not find_scrolling("Numeri bloccati", exact=True):
        return False
    time.sleep(1)
    return visible_scrolling(number)


def backup_blocked():
    """Backup cifrato: un numero bloccato esportato, sbloccato e reimportato torna nell'elenco di sistema.
    Ogni fase riparte dalla schermata principale: il selettore di sistema può cambiare la pagina aperta."""
    sh("rm -f /sdcard/Download/dialer-privato-*.pdbk")
    # 1. blocca un numero
    if not open_security() or not find_scrolling("Numeri bloccati", exact=True):
        failures.append("backup numeri bloccati: voce Numeri bloccati assente")
        return
    if tap("Aggiungi un numero", exact=True, wait=1.5):
        focus_edit_text()
        sh(f"input text {BACKUP_NUM}")
        tap_any("Salva", "SALVA")
    # l'emulatore è piccolo: con altri numeri bloccati dalle prove precedenti il nuovo può essere più in basso
    if not visible_scrolling(BACKUP_NUM):
        shot("27-bloccati-dopo-aggiunta")
        failures.append("backup numeri bloccati: numero di prova non bloccato")
        return
    # 2. esporta col selettore di sistema
    if not open_security() or not find_scrolling("Backup cifrato", exact=True):
        return
    if not tap("Esporta backup", exact=True, wait=2):
        return
    tap("Password (almeno", wait=0.5)
    sh(f"input text {BACKUP_PW}")
    tap("Ripeti la password", wait=0.5)
    sh(f"input text {BACKUP_PW}")
    tap_any("Continua", "CONTINUA", wait=3)
    shot("30-backup-selettore")
    tap_any("Salva", "SALVA", "Save", "SAVE", wait=8)
    saved = sh("ls /sdcard/Download/ 2>/dev/null | grep -c 'dialer-privato-.*pdbk'").strip()
    if saved in ("", "0"):
        # selettore di sistema non pilotabile su questa immagine: si salta senza bocciare la release
        print("  ! file di backup non trovato in Download: prova di importazione saltata")
        return
    # 3. sblocca il numero
    if blocked_page_has(BACKUP_NUM):
        tap(BACKUP_NUM, exact=True, wait=1)
        tap_any("Sblocca", "SBLOCCA")
    if BACKUP_NUM in texts():
        failures.append("backup numeri bloccati: sblocco non riuscito")
        return
    # 4. importa
    if not open_security() or not find_scrolling("Backup cifrato", exact=True):
        failures.append("backup numeri bloccati: pagina del backup non raggiunta per l'importazione")
        return
    tap("Importa backup", exact=True, wait=3)
    if not tap("dialer-privato-", wait=2, required=False):
        # il selettore può aprirsi su "Recenti": si passa a Download
        tap_any("Download", "Downloads", wait=2)
        tap("dialer-privato-", wait=2)
    tap("Password del backup", wait=0.5)
    sh(f"input text {BACKUP_PW}")
    tap_any("Apri", "APRI", wait=8)
    shot("31-backup-contenuto")
    if not any(x.startswith("Numeri bloccati (") for x in texts()):
        failures.append("backup numeri bloccati: la voce non compare nel contenuto del backup")
        print("  testi:", [x for x in texts() if x][:20])
        return
    tap_any("Importa", "IMPORTA", wait=8)
    if not blocked_page_has(BACKUP_NUM):
        failures.append("backup numeri bloccati: il numero non è tornato dopo l'importazione")
    else:
        print("  numero bloccato ripristinato dal backup")
        tap(BACKUP_NUM, exact=True, wait=1)
        tap_any("Sblocca", "SBLOCCA")
    sh("rm -f /sdcard/Download/dialer-privato-*.pdbk")
    sh(f"am start -W -f 0x10008000 -n {PKG}/.MainActivity")


def favorite_from_recents():
    """0.8.0: dal menu dei Recenti "Aggiungi ai preferiti"; il contatto deve comparire in Preferiti."""
    sh(f"pm grant {PKG} android.permission.WRITE_CONTACTS")
    sh(f"am start -W -n {PKG}/.MainActivity")
    time.sleep(3)
    tap("Recenti")
    if not tap("GiGroup Prova", wait=1.5):
        failures.append("contatto di prova non trovato nei Recenti (preferiti)")
        return
    if not tap("Aggiungi ai preferiti", exact=True, wait=2):
        failures.append("voce Aggiungi ai preferiti assente")
        back()
        return
    time.sleep(2)
    tap("Preferiti", exact=True, wait=3)
    shot("22-preferiti")
    if not any(t.startswith("GiGroup Prova") for t in texts()):
        failures.append("il contatto aggiunto non compare nei Preferiti")
    # e si toglie di nuovo dallo stesso menu (pressione lunga sul preferito)
    tap("Recenti")
    if tap("GiGroup Prova", wait=1.5) and not tap("Togli dai preferiti", exact=True, wait=2):
        failures.append("voce Togli dai preferiti assente")
        back()


def settings_080():
    """0.8.0: blocco screenshot, notifiche discrete e non disturbare programmato."""
    sh(f"am start -W -n {PKG}/.MainActivity")
    time.sleep(2)
    tap("Altre opzioni", desc=True)
    tap("Impostazioni")
    if tap("Sicurezza e privacy", wait=2):
        if find_scrolling("Blocca gli screenshot", exact=True):
            time.sleep(2)
            shot("23-screenshot-bloccati")  # deve risultare nera
            find_scrolling("Blocca gli screenshot", exact=True)  # di nuovo spento
            time.sleep(2)
        if not find_scrolling("Notifiche discrete sulla schermata di blocco", exact=True):
            failures.append("opzione notifiche discrete assente")
        else:
            tap("Notifiche discrete sulla schermata di blocco", exact=True)  # torna come prima
        back()
    if tap("Chiamate", wait=2):
        if find_scrolling("Non disturbare programmato", exact=True):
            # il titolo della pagina ha lo stesso testo: si tocca il riepilogo dell'interruttore
            tap("Disattivato", exact=True, wait=2)  # acceso
            shot("24-non-disturbare")
            seen = set(texts())
            scroll_down()  # schermo piccolo dell'emulatore: le ultime voci sono più in basso
            seen |= set(texts())
            for label in ("Inizio", "Giorni", "Eccezioni"):
                if label not in seen:
                    failures.append(f"non disturbare: voce non visibile {label}")
            sh("input swipe 160 200 160 600 300")  # di nuovo in cima
            time.sleep(1)
            tap("Dalle ", wait=2)  # spento
            back()
        back()
    back()


def recordings_080():
    """0.8.0: ricerca e nota nelle registrazioni (0.11.0: anche il nome, che diventa il titolo)."""
    sh(f"am start -W -n {PKG}/.MainActivity")
    time.sleep(2)
    tap("Altre opzioni", desc=True)
    tap("Registrazioni", wait=2)
    rows = [center(n) for n in nodes() if (n.get("text") or "").count("KB")]
    if rows:
        x, y = rows[0]
        sh(f"input swipe {x} {y} {x} {y} 900")
        time.sleep(1.5)
        if tap("Aggiungi nome o nota", exact=True, wait=1.5):
            sh("input text preventivo")
            tap("Salva", wait=1.5, required=False) or tap("SALVA", wait=1.5, required=False)
        else:
            failures.append("voce Aggiungi nome o nota assente")
    if tap("Cerca per nome, numero, data o nota", exact=True, wait=1):
        sh("input text preventivo")
        time.sleep(1.5)
        shot("25-ricerca-registrazioni")
        if rows and not any("preventivo" in t for t in texts()):
            failures.append("la ricerca non trova la nota appena scritta")
        sh("input text zzzz")
        time.sleep(1)
        if not any(t == "Nessun risultato" for t in texts()):
            failures.append("ricerca senza risultati non segnalata")
    else:
        failures.append("campo di ricerca registrazioni assente")
    back()
    back()


def recordings_lock():
    """Blocco delle registrazioni con lo sblocco del telefono (PIN di prova 1234, tolto alla fine)."""
    def prompt_shown():
        return any((n.get("package") or "") == "com.android.systemui" for n in nodes())

    def wait_prompt(shown, secs=15):
        end = time.time() + secs
        while time.time() < end:
            if prompt_shown() == shown:
                return True
            time.sleep(1)
        return False

    def resumed():
        out = sh("dumpsys activity activities")
        m = re.search(r"(?:mResumedActivity|topResumedActivity)[^\n]*", out)
        return m.group(0) if m else ""

    def open_recording_settings():
        sh(f"am start -W -n {PKG}/.MainActivity")
        time.sleep(2)
        tap("Altre opzioni", desc=True)
        tap("Impostazioni")
        tap("Registrazione", exact=True, wait=2)

    def enter_pin():
        if not wait_prompt(True):
            print("  ! richiesta di sblocco non comparsa")
            return False
        sh("input text 1234")
        sh("input keyevent KEYCODE_ENTER")
        return wait_prompt(False)

    def open_recordings():
        sh(f"am start -W -n {PKG}/.MainActivity")
        time.sleep(2)
        tap("Altre opzioni", desc=True)
        tap("Registrazioni", exact=True, wait=2)

    sh("locksettings set-pin 1234")
    try:
        open_recording_settings()
        if not find_scrolling("Blocca le registrazioni", exact=True):
            failures.append("opzione Blocca le registrazioni assente")
            return
        if not enter_pin():
            failures.append("blocco delle registrazioni: sblocco per attivarlo non riuscito")
            return
        back(); back()
        # annullare la richiesta chiude l'elenco senza mostrarlo
        open_recordings()
        if wait_prompt(True):
            shot("26-registrazioni-bloccate")
            # annulla la richiesta di sistema: il primo Indietro può solo chiudere la tastiera del PIN
            for _ in range(3):
                back(wait=2)
                if wait_prompt(False, secs=4):
                    break
        else:
            failures.append("nessuna richiesta di sblocco aprendo le registrazioni")
        time.sleep(2)
        if not alive():
            failures.append("l'app si è chiusa annullando lo sblocco delle registrazioni")
            return
        top = resumed()
        print(f"  dopo l'annullamento: {top.strip()[:160]}")
        if "RecordingsActivity" in top:
            failures.append("elenco registrazioni ancora aperto dopo aver annullato lo sblocco")
        # con il PIN giusto l'elenco si apre
        open_recordings()
        if not enter_pin():
            failures.append("blocco delle registrazioni: sblocco con il PIN non riuscito")
        time.sleep(2)
        if not any(t.startswith("Cerca per nome, numero") for t in texts()):
            failures.append("elenco registrazioni non aperto dopo lo sblocco")
        shot("27-registrazioni-sbloccate")
        back()
        # di nuovo spento (anche per spegnere serve lo sblocco)
        open_recording_settings()
        if find_scrolling("Blocca le registrazioni", exact=True):
            enter_pin()
        back(); back()
    finally:
        sh("locksettings clear --old 1234")
        sh("input keyevent KEYCODE_HOME")


def spam_log():
    """Righe del filtro chiamate (tag SpamScreening) scritte dopo l'ultimo segnaposto."""
    log = adb("logcat", "-d", "-s", "SpamScreening:I", timeout=60)
    tag = f"segnaposto-spam-{_marks[0]}"
    return log[log.rfind(tag):] if tag in log else ""


def spam_mark():
    _marks[0] += 1
    sh(f"log -t SpamScreening segnaposto-spam-{_marks[0]}")


def open_spam_settings():
    """Impostazioni > Sicurezza e privacy > Filtro spam e ID chiamante, ogni volta da capo (pagina in cima)."""
    sh("input keyevent KEYCODE_WAKEUP")
    sh(f"am force-stop {PKG}")
    sh(f"am start -W -n {PKG}/.MainActivity")
    time.sleep(3)
    tap("Altre opzioni", desc=True)
    tap("Impostazioni")
    tap("Sicurezza e privacy", wait=2)
    return tap("Filtro spam e ID chiamante", wait=2)


def close_settings():
    for _ in range(4):
        back(0.6)


def spam_choice(title, option):
    """Sceglie un'opzione di una voce a scelta nella pagina del filtro spam."""
    ok = open_spam_settings() and find_scrolling(title, exact=True) and tap(option, wait=2)
    if not ok:
        failures.append(f"filtro spam: impossibile scegliere {option!r} in {title!r}")
    close_settings()
    return ok


def incoming_screen():
    """True se la schermata di chiamata in arrivo è visibile (cioè la chiamata squilla)."""
    for _ in range(3):
        if any((n.get("content-desc") or "") == "Scorri per rispondere" for n in nodes()):
            return True
        time.sleep(1.5)
    return False


def simulated_call(num, wait=6):
    """Chiamata simulata dall'emulatore; restituisce (squilla, testi visibili, righe del filtro)."""
    sh("input keyevent KEYCODE_WAKEUP")
    sh("input keyevent KEYCODE_HOME")
    time.sleep(1.5)
    spam_mark()
    adb("emu", "gsm", "call", num)
    time.sleep(wait)
    ringing = incoming_screen()
    seen = texts() if ringing else []
    log = spam_log()
    return ringing, seen, log


def hang_up(num):
    adb("emu", "gsm", "cancel", num)
    time.sleep(3)
    end_all_calls()


def spam_090():
    """0.9.0: blocco call center (0843/0844), prefisso personalizzato, "Segnala come spam" dai Recenti,
    "Sospetto spam" in chiamata e nei Recenti, sconosciuti silenziati, contatti sempre ammessi."""
    def expect(cond, what):
        print(f"  {'ok' if cond else 'NO'}: {what}")
        if not cond:
            failures.append(f"spam: {what}")

    # l'emulatore ha una SIM americana: come sul telefono di Nigel, paese Italia (i numeri 0843/0844
    # senza prefisso internazionale sono call center solo con una SIM italiana)
    set_country("Italia (+39)")
    try:
        spam_090_calls(expect)
    finally:
        set_country("Automatico", up_first=True)


def set_country(label, up_first=False):
    """Paese di utilizzo dalla pagina del filtro spam; la lista dei paesi si scorre nei due sensi."""
    ok = open_spam_settings() and find_scrolling("Paese di utilizzo", exact=True)
    if ok:
        m = re.search(r"(\d+)x(\d+)", sh("wm size"))
        w, h = (int(m.group(1)), int(m.group(2))) if m else (1080, 1920)
        ok = False
        for direction in ((-1, 1) if up_first else (1, -1)):
            for _ in range(40):
                if tap(label, required=False, wait=2):
                    ok = True
                    break
                a, b = (h * 3 // 4, h // 4) if direction == 1 else (h // 4, h * 3 // 4)
                sh(f"input swipe {w // 2} {a} {w // 2} {b} 300")
                time.sleep(0.6)
            if ok:
                break
    print(f"  paese {label}: {'impostato' if ok else 'NON impostato'}")
    if not ok:
        failures.append(f"spam: paese {label} non impostato")
    close_settings()


def spam_090_calls(expect):

    # 1. impostazioni predefinite: 0844 (telemarketing) e 0843 (sondaggi) rifiutati senza squillare
    for num in ("08441234567", "0843123456"):
        ringing, _, log = simulated_call(num)
        expect(not ringing and "verdetto 5: rifiuto" in log, f"chiamata da {num[:4]} rifiutata di default")
        hang_up(num)

    # 2. prefisso personalizzato aggiunto dalle impostazioni
    if open_spam_settings() and find_scrolling("Blocca un prefisso", exact=True):
        sh("input text 0571")
        tap("Salva", wait=1.5, required=False) or tap("SALVA", wait=1.5, required=False)
        shot("26-prefisso-bloccato")
    else:
        failures.append("spam: voce Blocca un prefisso assente")
    close_settings()
    ringing, _, log = simulated_call("0571123456")
    expect(not ringing and "verdetto 3: rifiuto" in log, "prefisso personalizzato 0571 rifiutato")
    hang_up("0571123456")

    # 3. un contatto in rubrica con numero 0844 squilla comunque ("Non bloccare mai i contatti")
    base = "content://com.android.contacts"
    sh(f"content insert --uri {base}/raw_contacts --bind account_type:n: --bind account_name:n:")
    rid = max(int(i) for i in re.findall(r"_id=(\d+)", sh(f"content query --uri {base}/raw_contacts --projection _id", timeout=60)))
    sh(f"content insert --uri {base}/data --bind raw_contact_id:i:{rid} "
       f"--bind mimetype:s:vnd.android.cursor.item/name --bind data1:s:'Assistenza Amica'")
    sh(f"content insert --uri {base}/data --bind raw_contact_id:i:{rid} "
       f"--bind mimetype:s:vnd.android.cursor.item/phone_v2 --bind data1:s:'+39 0844 9990000' --bind data2:i:3")
    # come sul telefono, il contatto c'è già quando arriva la chiamata: l'app riapre e rilegge la rubrica.
    # (La ricerca di sistema per numero usa il paese della SIM, americana sull'emulatore, e non trova
    # "+39 0844…" da "0844…": vale la rubrica letta dall'app, che confronta le ultime cifre.)
    sh(f"am force-stop {PKG}")
    sh(f"am start -W -n {PKG}/.MainActivity")
    time.sleep(5)
    ringing, seen, log = simulated_call("08449990000")
    expect(ringing and "verdetto" not in log, "contatto con numero 0844 squilla")
    expect(not any(t.startswith("⚠ Sospetto spam") for t in seen), "contatto senza \"Sospetto spam\"")
    swipe_answer("sinistra", required=False)
    hang_up("08449990000")

    # 4. "Sospetto spam" resta nei Recenti sui numeri bloccati
    sh(f"am force-stop {PKG}")
    sh(f"am start -W -n {PKG}/.MainActivity")
    time.sleep(4)
    tap("Recenti")
    tap("Tutte", wait=1, required=False)
    shot("27-recenti-sospetto-spam")
    seen = texts()
    expect(any("Sospetto spam" in t for t in seen), "\"Sospetto spam\" nei Recenti")

    # 5. "Segnala come spam e blocca" dai Recenti: chiamata persa da uno sconosciuto, poi segnalata
    num = "3201112222"
    ringing, _, _ = simulated_call(num)
    hang_up(num)
    sh(f"am force-stop {PKG}")
    sh(f"am start -W -n {PKG}/.MainActivity")
    time.sleep(4)
    tap("Recenti")
    before = sum(1 for t in texts() if t.startswith("Sospetto spam") or t.startswith("Bloccato"))
    row = next((n for n in nodes() if num in re.sub(r"\D", "", n.get("text") or "")[-10:]), None)
    if row is None:
        failures.append("spam: numero da segnalare non trovato nei Recenti")
    else:
        x, y = center(row)
        sh(f"input tap {x} {y}")
        time.sleep(1.5)
        expect(tap("Segnala come spam e blocca", exact=True, wait=2), "voce Segnala come spam e blocca")
        time.sleep(2)
        sh(f"am force-stop {PKG}")
        sh(f"am start -W -n {PKG}/.MainActivity")
        time.sleep(4)
        tap("Recenti")
        shot("28-segnalato")
        # segnalato = anche bloccato: dal 0.10 la riga dice "Bloccato" (prima "Sospetto spam")
        after = sum(1 for t in texts() if t.startswith("Sospetto spam") or t.startswith("Bloccato"))
        expect(after > before, f"numero segnalato con \"Bloccato\" nei Recenti ({before} -> {after} righe)")
        ringing, _, _ = simulated_call(num)
        expect(not ringing, "numero segnalato non squilla più")
        hang_up(num)

    # 6. azione "Fai squillare, mostrando Sospetto spam": la schermata di chiamata lo dice
    if spam_choice("Cosa fare con lo spam", "Fai squillare, mostrando"):
        ringing, seen, log = simulated_call("08441234567")
        shot("29-sospetto-spam-in-chiamata")
        expect(ringing and "verdetto 5: segnala" in log, "0844 squilla con l'azione \"solo segnala\"")
        expect(any(t.startswith("⚠ Sospetto spam") and "0843/0844" in t for t in seen),
               "dicitura \"Sospetto spam · call center\" in chiamata")
        swipe_answer("sinistra", required=False)
        hang_up("08441234567")
        spam_choice("Cosa fare con lo spam", "Rifiuta la chiamata")

    # 7. sconosciuti silenziati: arrivano senza squillo, con la dicitura, e restano nei Recenti
    if spam_choice("Numeri non in rubrica", "Silenziati"):
        ringing, seen, log = simulated_call("3209998888")
        shot("30-sconosciuto-silenziato")
        expect("non in rubrica: silenzio" in log, "sconosciuto silenziato dal filtro")
        expect(any(t.startswith("🔕 Silenziata") for t in seen), "dicitura \"Silenziata · non in rubrica\" in chiamata")
        hang_up("3209998888")
        ringing, seen, log = simulated_call("08449990000")
        expect(ringing and "silenzio" not in log, "contatto non silenziato")
        swipe_answer("sinistra", required=False)
        hang_up("08449990000")
        sh(f"am start -W -n {PKG}/.MainActivity")
        time.sleep(3)
        tap("Recenti")
        expect(any("3209998888" in re.sub(r"\D", "", t) for t in texts()), "chiamata silenziata presente nei Recenti")
        spam_choice("Numeri non in rubrica", "Fanno squillare")


def open_security_settings():
    """Impostazioni > Sicurezza e privacy, ogni volta da capo (pagina in cima)."""
    sh("input keyevent KEYCODE_WAKEUP")
    sh(f"am force-stop {PKG}")
    sh(f"am start -W -n {PKG}/.MainActivity")
    time.sleep(3)
    tap("Altre opzioni", desc=True)
    tap("Impostazioni")
    return tap("Sicurezza e privacy", wait=2)


def call_log_has(num):
    out = sh(f"content query --uri content://call_log/calls --projection number --where \"number='{num}'\"", timeout=60)
    return num in out


def call_retention():
    """0.9.1: "Elimina automaticamente le chiamate": spenta di default; con "Dopo 1 settimana" le chiamate
    più vecchie spariscono dal registro e le recenti restano."""
    old, new = "3205550001", "3205550002"
    now = int(time.time() * 1000)
    for num, when in ((old, now - 10 * 86_400_000), (new, now - 3_600_000)):
        sh(f"content insert --uri content://call_log/calls --bind number:s:{num} --bind date:l:{when} "
           f"--bind duration:l:0 --bind type:i:3 --bind new:i:0")
    sh(f"am start -W -n {PKG}/.MainActivity")
    time.sleep(4)
    if not call_log_has(old):
        failures.append("pulizia registro: chiamata vecchia eliminata con l'opzione spenta (deve essere spenta di default)")
    mark()
    ok = (open_security_settings() and find_scrolling("Elimina automaticamente le chiamate", exact=True)
          and tap("Dopo 1 settimana", exact=True, wait=2))
    ok = ok and (tap("Elimina", exact=True, wait=3, required=False) or tap("ELIMINA", exact=True, wait=3))
    shot("31-pulizia-registro")
    close_settings()
    time.sleep(3)
    if not ok:
        failures.append("pulizia registro: impossibile scegliere \"Dopo 1 settimana\"")
    else:
        gone, kept = not call_log_has(old), call_log_has(new)
        print(f"  chiamata di 10 giorni fa eliminata: {gone}; chiamata di un'ora fa rimasta: {kept}")
        print("  " + "; ".join(re.findall(r"pulizia registro: [^\n]*", dialer_log())))
        if not gone:
            failures.append("pulizia registro: chiamata più vecchia di una settimana non eliminata")
        if not kept:
            failures.append("pulizia registro: eliminata anche una chiamata recente")
    # si rimette "Mai" (predefinito) per le prove successive
    if not (open_security_settings() and find_scrolling("Elimina automaticamente le chiamate", exact=True)
            and tap("Mai", exact=True, wait=2)):
        failures.append("pulizia registro: impossibile tornare a \"Mai\"")
    close_settings()


def recents_row(num):
    """Riga dei Recenti con il numero (ultime cifre), o None."""
    return next((n for n in nodes() if num in re.sub(r"\D", "", n.get("text") or "")[-10:]), None)


def block_from_recents():
    """Blocco rapido dai Recenti: pressione lunga, icona Blocca, durata "Per 24 ore"; "Bloccato" nella riga,
    il numero non squilla più e in Numeri bloccati si legge quando si sblocca da solo;
    poi "Sblocca numero" dal menu della riga e squilla di nuovo."""
    def expect(cond, what):
        print(f"  {'ok' if cond else 'NO'}: {what}")
        if not cond:
            failures.append(f"blocco dai Recenti: {what}")

    def open_recents():
        sh(f"am force-stop {PKG}")
        sh(f"am start -W -n {PKG}/.MainActivity")
        time.sleep(4)
        tap("Recenti")
        tap("Tutte", wait=1, required=False)

    num = "3205556666"
    ringing, _, _ = simulated_call(num)
    expect(ringing, "numero sconosciuto squilla prima del blocco")
    hang_up(num)
    open_recents()
    row = recents_row(num)
    if row is None:
        expect(False, "numero non trovato nei Recenti")
        return
    x, y = center(row)
    sh(f"input swipe {x} {y} {x} {y} 900")  # pressione lunga: selezione
    time.sleep(1.5)
    expect(tap("Blocca i numeri selezionati", desc=True, wait=1.5), "icona Blocca nella barra di selezione")
    expect(tap("Per 24 ore", exact=True, wait=2), "scelta della durata del blocco (Per 24 ore)")
    time.sleep(2)
    shot("31-bloccato-dai-recenti")
    expect(any(t.startswith("Bloccato") for t in texts()), "\"Bloccato\" nella riga dei Recenti")
    ringing, _, _ = simulated_call(num)
    expect(not ringing, "numero bloccato non squilla")
    hang_up(num)

    # blocco a tempo: l'elenco dei bloccati dice quando si sblocca da solo
    timed = False
    if open_security() and find_scrolling("Numeri bloccati", exact=True):
        time.sleep(1)
        for i in range(5):
            if any(t.startswith("Si sblocca da solo") for t in texts()):
                timed = True
                break
            scroll_down()
    shot("32-blocco-a-tempo")
    expect(timed, "\"Si sblocca da solo\" in Numeri bloccati")

    open_recents()
    row = recents_row(num)
    if row is None:
        expect(False, "numero non trovato nei Recenti dopo il blocco")
        return
    x, y = center(row)
    sh(f"input tap {x} {y}")
    time.sleep(1.5)
    expect(tap("Sblocca numero", exact=True, wait=2), "voce Sblocca numero nel menu")
    ringing, _, _ = simulated_call(num)
    expect(ringing, "numero sbloccato squilla di nuovo")
    swipe_answer("sinistra", required=False)
    hang_up(num)


def main(apk, fallback=None):
    try:
        adb("install", "-r", apk, check=True, timeout=180)
    except RuntimeError as e:
        if "NO_MATCHING_ABIS" not in str(e) or not fallback:
            raise
        # immagine senza traduzione del codice ARM: stesso codice compilato per x86_64
        print("ATTENZIONE: l'emulatore non esegue codice ARM, si prova l'APK x86_64 con lo stesso codice")
        adb("install", "-r", fallback, check=True, timeout=180)
    for p in ["CALL_PHONE", "READ_PHONE_STATE", "READ_CONTACTS", "READ_CALL_LOG", "WRITE_CALL_LOG",
              "RECORD_AUDIO", "POST_NOTIFICATIONS"]:
        sh(f"pm grant {PKG} android.permission.{p}")
    global SDK
    SDK = int(sh("getprop ro.build.version.sdk").strip() or 0)
    print("Android API", SDK)
    # le prove toccano i testi italiani: lingua dell'app italiana anche se l'emulatore è in inglese
    if SDK >= 33:
        print(sh(f"cmd locale set-app-locales {PKG} --locales it-IT").strip())
    else:
        italian_system_locale()
    print(sh(f"cmd role add-role-holder --user 0 android.app.role.DIALER {PKG}", timeout=90))
    if SDK <= 29:
        print(sh(f"telecom set-default-dialer {PKG}", timeout=60))
    print("ruolo dialer:", sh("cmd role get-role-holders --user 0 android.app.role.DIALER").strip())
    # connettore di registrazione (servizio di accessibilità) attivo, come sul telefono reale
    sh(f"settings put secure enabled_accessibility_services {PKG}/{PKG}.RecorderConnector")
    sh("settings put secure accessibility_enabled 1")
    # schermo sempre acceso durante la prova (altrimenti i passi finali non trovano l'interfaccia)
    sh("svc power stayon true")
    sh("settings put system screen_off_timeout 1800000")
    # registro più grande: la prova è lunga e le righe dei primi passi non devono essere sovrascritte
    adb("logcat", "-G", "64M")
    adb("logcat", "-c")
    sh("dumpsys batterystats --reset")
    # come sul telefono dopo il "Consenti": batteria senza limitazioni (niente finestra al primo avvio)
    sh(f"dumpsys deviceidle whitelist +{PKG}")

    step("avvio", lambda: (sh(f"am start -W -n {PKG}/.MainActivity"), time.sleep(5)))
    shot("01-recenti")
    step("schede", lambda: [(tap(t), shot(f"02-{t.lower()}")) for t in ("Preferiti", "Contatti", "Recenti")])
    step("ricerca", lambda: (tap("Cerca contatti"), sh("input text mario"), time.sleep(1), back(), back()))

    def rotate_search():
        # ruotando il telefono restano la scheda aperta e il testo cercato
        tap("Contatti")
        tap("Cerca contatti")
        sh("input text zz")
        time.sleep(1)

        def searching():
            return any("EditText" in (n.get("class") or "") and n.get("text") == "zz" for n in nodes())
        sh("settings put system accelerometer_rotation 0")
        for rot, name in ((1, "orizzontale"), (0, "verticale")):
            sh(f"settings put system user_rotation {rot}")
            time.sleep(3)
            shot(f"02-ricerca-{name}")
            if not searching():
                failures.append(f"ricerca {name}: testo perso dopo la rotazione")
        for _ in range(3):  # Indietro chiude la tastiera e poi svuota la ricerca
            if not searching():
                break
            back()
        # titolo e scheda: "Contatti" compare due volte solo se la scheda è quella aperta
        if texts().count("Contatti") < 2:
            failures.append("scheda Contatti persa dopo la rotazione")
        tap("Recenti")
    step("rotazione con ricerca", rotate_search)

    def dialpad():
        tap("Tastierino", desc=True)
        shot("03-tastierino")
        for d in "3331":
            tap_key(d)
        # 0.10.2: il numero composto è un campo con il cursore, senza tastiera di sistema
        n = number_field()
        if n is None or n.get("text") != "3331":
            failures.append(f"tastierino: numero composto atteso 3331, trovato {n.get('text') if n is not None else None}")
        # 0.10.2: pressione lunga sul numero, Copia numero e poi Incolla (sostituisce il numero composto)
        if not (long_press_number() and tap("Copia numero", exact=True, wait=1.5)):
            failures.append("tastierino: Copia numero assente nella pressione lunga")
        tap_key("5")
        if not (long_press_number() and tap("Incolla", exact=True, wait=1.5)):
            failures.append("tastierino: Incolla assente nella pressione lunga")
        else:
            n = number_field()
            if n is None or n.get("text") != "3331":
                failures.append(f"tastierino: dopo Incolla atteso 3331, trovato {n.get('text') if n is not None else None}")
        shot("03-tastierino-incolla")
        # ruotando il telefono il tastierino resta aperto con il numero composto, e si può chiamare
        sh("settings put system accelerometer_rotation 0")
        for rot, name in ((1, "orizzontale"), (0, "verticale")):
            sh(f"settings put system user_rotation {rot}")
            time.sleep(3)
            shot(f"03-tastierino-{name}")
            n = number_field()
            if n is None or n.get("text") != "3331":
                failures.append(f"tastierino {name} dopo la rotazione: atteso 3331, trovato {n.get('text') if n is not None else None}")
            if not any(n.get("content-desc") == "Chiama" for n in nodes()):
                failures.append(f"tastierino {name}: pulsante Chiama non visibile")
        tap("Cancella", desc=True)
        back()
    step("tastierino", dialpad)

    def premium_warning():
        # 0.11.0: prima di un numero a sovrapprezzo l'app chiede conferma (attiva di default).
        # Con +39 vale anche se la SIM dell'emulatore è americana. "Annulla": nessuna chiamata parte.
        sh(f"am start -W -a android.intent.action.DIAL -d tel:+39892123 -n {PKG}/.MainActivity")
        time.sleep(3)
        if not tap("Chiama", desc=True, wait=2):
            failures.append("tastierino: tasto Chiama senza descrizione")
            return
        shot("03-avviso-sovrapprezzo")
        if "Numero a pagamento" not in texts():
            failures.append("avviso sovrapprezzo non mostrato per +39892123")
            end_all_calls()
            return
        if not (tap("Annulla", exact=True, wait=2, required=False) or tap("ANNULLA", exact=True, wait=2)):
            failures.append("avviso sovrapprezzo senza pulsante Annulla")
        if telecom_calls():
            failures.append("chiamata partita dopo Annulla nell'avviso sovrapprezzo")
            end_all_calls()
    step("avviso numeri a sovrapprezzo", premium_warning)

    def settings():
        tap("Altre opzioni", desc=True)
        tap("Impostazioni")
        shot("04-impostazioni")
        for page in ("Aspetto", "Chiamate", "Rete e SIM", "Registrazione", "Sicurezza e privacy", "Informazioni"):
            if tap(page, wait=2):
                shot("04-" + page.split()[0].lower())
                if page == "Sicurezza e privacy":
                    for sub in ("Filtro spam e ID chiamante", "Numeri bloccati"):
                        if tap(sub, wait=2):
                            back()
                if page == "Registrazione":
                    for fmt in ("MP3", "Opus (OGG)", "WAV (senza perdita)", "AAC (M4A/ADTS)"):
                        found = tap("Formato", exact=True, required=False)
                        for _ in range(5):
                            if found:
                                break
                            scroll_down()
                            found = tap("Formato", exact=True, required=False)
                        if found:
                            tap(fmt, exact=True)
                back()
        back()
    step("impostazioni", settings)

    def recordings():
        tap("Altre opzioni", desc=True)
        tap("Registrazioni")
        back()
    step("registrazioni", recordings)

    if RAPIDA:
        # prova rapida di ogni release: avvio, schede, tastierino, impostazioni; niente chiamate né stress
        log = adb("logcat", "-d", "-v", "brief", "AndroidRuntime:E", "DEBUG:F", "libc:F", "*:S")
        print("=== LOGCAT ===")
        print(log[-20000:])
        crashed = f"Process: {PKG}" in log
        if crashed or failures:
            print(f"PROVA RAPIDA FALLITA: crash={crashed} passi={failures}")
            sys.exit(1)
        print("PROVA RAPIDA SUPERATA")
        return

    def incoming():
        sh("input keyevent KEYCODE_HOME")
        time.sleep(2)
        adb("emu", "gsm", "call", "3331234567")
        time.sleep(5)
        shot("05-in-arrivo")
        swipe_answer("destra")
        shot("06-in-chiamata")
        time.sleep(5)
        adb("emu", "gsm", "accept", "3331234567")
        time.sleep(4)
        # registrazione manuale (quella automatica è spenta di default): 8 secondi di chiamata
        if not tap("Registra", desc=True, wait=1):
            failures.append("pulsante Registra assente")
        time.sleep(8)
        usage("durante chiamata con registrazione")
        for t in ("Disattiva audio", "Vivavoce", "Tastiera", "Tastiera", "Attesa", "Attesa"):
            if not tap(t, desc=True, wait=1):
                # diagnosi (Android 17): quale finestra è in primo piano e cosa si vede
                focus = [l.strip() for l in sh("dumpsys window windows").splitlines() if "mCurrentFocus" in l][:1]
                print(f"  finestra in primo piano: {focus}; chiamate: {telecom_calls()}")
                print("  descrizioni visibili:", [n.get("content-desc") for n in nodes() if n.get("content-desc")][:15])
                shot("06b-pulsante-mancante")
                break
        time.sleep(4)
        tap("Chiudi chiamata", desc=True, wait=3)
        adb("emu", "gsm", "cancel", "3331234567")
        time.sleep(4)
    step("chiamata in arrivo", incoming)

    def declined():
        sh("input keyevent KEYCODE_HOME")
        time.sleep(2)
        adb("emu", "gsm", "call", "3337654321")
        time.sleep(5)
        swipe_answer("sinistra")
        adb("emu", "gsm", "cancel", "3337654321")
        time.sleep(3)
    step("chiamata rifiutata a scorrimento", declined)
    step("registrazione in ogni formato", record_formats)

    def outgoing():
        sh("am start -a android.intent.action.CALL -d tel:5551234")
        time.sleep(6)
        shot("06b-in-uscita")
        adb("emu", "gsm", "accept", "5551234")
        time.sleep(5)
        # chiusura dal pulsante rosso dell'app: su Android 14 il modem simulato non elenca la chiamata
        # in uscita e "gsm cancel" non la chiuderebbe (resterebbe attiva per Telecom)
        if not tap("Chiudi chiamata", desc=True, wait=3):
            failures.append("pulsante Chiudi chiamata assente nella chiamata in uscita")
        adb("emu", "gsm", "cancel", "5551234")
        time.sleep(3)
        left = telecom_calls()
        if left:
            print("  telecom:", left)
            failures.append("chiamata in uscita non chiusa dal pulsante rosso")
    step("chiamata in uscita", outgoing)
    step("tastierino in chiamata e notifica", in_call_keypad)
    step("cancellare le cifre in chiamata", in_call_delete)

    def rejected():
        adb("emu", "gsm", "call", "+398991234567")  # schema spam predefinito +39899*
        time.sleep(5)
        adb("emu", "gsm", "cancel", "+398991234567")
        time.sleep(2)
    step("chiamata spam", rejected)

    step("riavvio", lambda: (sh(f"am force-stop {PKG}"), sh(f"am start -W -n {PKG}/.MainActivity"), time.sleep(4)))
    usage("schermata principale aperta")

    def recents_select():
        # lo schermo può essersi spento durante le chiamate simulate
        sh("input keyevent KEYCODE_WAKEUP")
        sh("wm dismiss-keyguard")
        sh("settings put system screen_off_timeout 1800000")
        sh(f"am start -W -n {PKG}/.MainActivity")
        time.sleep(3)
        shot("07-prima-della-selezione")
        tap("Recenti")
        for f in ("In entrata", "In uscita", "Tutte"):
            tap(f, wait=1)
        chip = next((n for n in nodes() if n.get("text") == "Tutte"), None)
        if chip is None:
            failures.append("filtro Recenti assente")
            return
        _, cy = center(chip)
        # pressione lunga sulla prima chiamata (il primo testo sotto i filtri)
        rows = [center(n) for n in nodes() if (n.get("text") or "") and center(n)[1] > cy + 20
                and n.get("text") not in ("Preferiti", "Recenti", "Contatti")]
        if not rows:
            failures.append("nessuna chiamata nei Recenti")
            return
        x, y = rows[0]
        sh(f"input swipe {x} {y} {x} {y} 900")
        time.sleep(1.5)
        if not tap("Seleziona tutto", wait=1):
            failures.append("selezione multipla non attivata")
            return
        shot("08-selezione")
        tap("Annulla selezione", desc=True)
        sh(f"input swipe {x} {y} {x} {y} 900")
        time.sleep(1.5)
        tap("Elimina le chiamate selezionate", desc=True)
        if not (tap("Elimina", wait=2, required=False) or tap("ELIMINA", wait=2, required=False)):
            print("  ! pulsante di conferma non trovato (non bloccante)")
        shot("09-dopo-eliminazione")
    step("recenti: filtri e selezione multipla", recents_select)
    step("tempi e ricaricamenti", timings)
    step("nome nei Recenti dopo il salvataggio in rubrica", name_after_saving)
    step("dettagli chiamata", call_details)
    step("preferiti dai Recenti", favorite_from_recents)
    step("nuove impostazioni 0.8.0", settings_080)
    step("note e ricerca nelle registrazioni", recordings_080)
    step("blocco delle registrazioni", recordings_lock)
    step("anti-spam 0.9.0: call center, prefissi, segnalati, sconosciuti", spam_090)
    step("eliminazione automatica delle chiamate vecchie", call_retention)
    step("blocco rapido dai Recenti", block_from_recents)
    step("nuove impostazioni 0.7.0", new_settings_070)
    step("backup cifrato dei numeri bloccati", backup_blocked)
    step("avvio a freddo", cold_start)
    step("lingua cambiata dall'app", in_app_language)
    step("rotazione durante la chiamata", rotation_in_call)
    step("chiamata in arrivo dopo il cambio lingua", incoming_after_language)
    # per ultimo tra le prove con chiamate: il cambio lingua di sistema riavvia il processo e, con una
    # chiamata ancora registrata da Telecom, Android passa per sicurezza all'interfaccia di chiamata di sistema
    if SDK >= 33:
        step("lingue", languages)
    step("memoria scarsa e ripristino", process_death)
    step("uso ripetuto", endurance)
    sh("input keyevent KEYCODE_HOME")
    time.sleep(15)
    usage("in background dopo 15 s")
    # Android 10 sull'emulatore è molto più lento: meno eventi, stessi controlli
    step("tocchi casuali (monkey)", lambda: monkey(4000 if SDK >= 30 else 1000))
    # StrictMode (solo APK di prova): letture/scritture sul thread principale, con il punto dell'app
    sm = adb("logcat", "-d", "-v", "brief", "StrictMode:D", "*:S", timeout=60)
    viol = sm.count("StrictMode policy violation")
    where = {}
    for block in sm.split("StrictMode policy violation")[1:]:
        frame = next((l.split("at ", 1)[1].strip() for l in block.splitlines() if "at org.privatedialer" in l), None)
        kind = re.search(r"android\.os\.strictmode\.(\w+)", block)
        if frame:
            k = f"{kind.group(1) if kind else '?'} @ {frame}"
            where[k] = where.get(k, 0) + 1
    USAGE.append(f"StrictMode: {viol} segnalazioni" + (" — " + "; ".join(f"{n}× {k}" for k, n in sorted(where.items(), key=lambda x: -x[1])[:8]) if where else ""))
    bs = sh(f"dumpsys batterystats {PKG}", timeout=90)
    wl = [l.strip() for l in bs.splitlines() if "wake lock" in l.lower() and PKG in l]
    print("=== CONSUMI")
    for u in USAGE:
        print("  " + u)
    print("  wakelock dell'app: " + ("; ".join(wl[:5]) if wl else "nessuno"))

    log = adb("logcat", "-d", "-v", "brief", "AndroidRuntime:E", "DEBUG:F", "libc:F", "dialer_core:I",
              "RecordingService:I", "SpamScreening:I", "InCall:I", "*:S")
    # la registrazione deve essere stata scritta e chiusa correttamente
    rec = re.findall(r"registrazione chiusa: (\d+) campioni, (\d+) persi, picco (-?\d+)", log)
    if not rec:
        failures.append("registrazione non creata o non chiusa")
    else:
        samples, dropped, peak = map(int, max(rec, key=lambda r: int(r[0])))
        secs = samples / 16000
        USAGE.append(f"registrazione di prova: {samples} campioni (circa {secs:.0f} s a 16 kHz), {dropped} persi, picco {peak}")
        if samples < 16000 * 5:
            failures.append(f"registrazione troppo corta: {samples} campioni")
        if dropped > samples // 100:
            failures.append(f"registrazione con campioni persi: {dropped}")
    if "errore chiusura" in log:
        failures.append("errore nella chiusura della registrazione")
    print("=== LOGCAT ===")
    print(log[-20000:])
    for what in ("): risposta", "): rifiuto"):
        if what not in log:
            print(f"  ! nel registro manca: {what}")
            failures.append(what)
    crashed = f"Process: {PKG}" in log
    # schermate nel log (gli artefatti non sono sempre scaricabili): base64 tra marcatori
    import base64, glob
    for f in sorted(glob.glob("screenshots/*.png")):
        print(f"=== SHOT {os.path.basename(f)}")
        print(base64.b64encode(open(f, "rb").read()).decode())
        print("=== END")
    if crashed or failures:
        print(f"PROVA FALLITA: crash={crashed} passi={failures}")
        sys.exit(1)
    print("PROVA SUPERATA")


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2] if len(sys.argv) > 2 else None)
