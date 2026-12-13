#!/usr/bin/env python3
"""Controllo mensile delle delibere AGCOM CIR (Piano di numerazione).

Legge in liste/italia-sovrapprezzo.txt la riga
    # Delibere AGCOM CIR controllate fino a: 21/26/CIR
e cerca sul sito AGCOM le delibere CIR uscite dopo. Quelle che parlano di
sovrapprezzo o di numerazioni 89x / 12xy vanno controllate a mano: lo script le
scrive in $GITHUB_OUTPUT (e su stdout) e il workflow apre una segnalazione.
Non cambia mai la lista da solo: un errore di lettura di un PDF non deve
far bloccare o lasciar passare numeri sbagliati.

Dopo aver controllato, aggiorna a mano la riga "controllate fino a".
"""
import os, re, subprocess, sys, time, urllib.request, urllib.error

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
LIST = os.path.join(ROOT, "liste", "italia-sovrapprezzo.txt")
BASE = "https://www.agcom.it/sites/default/files/provvedimenti/delibera/{year}/"
NAMES = ("Delibera%20{n}-{yy}-CIR.pdf", "{n}-{yy}-CIR.pdf", "Delibera%20{n}-{yy}-CIR%20.pdf")
MISSES = 8  # numeri consecutivi non trovati prima di fermarsi (alcuni numeri mancano)
KEYWORDS = re.compile(r"sovrapprezz|\b89[2-9]\b|\b12\s?xy\b|\b12[4-9][0-9]\b|informazioni? (sugli |agli )?abbonati|8/15/CIR", re.I)
UA = "Mozilla/5.0 (compatible; controllo-numerazioni)"


def last_checked():
    m = re.search(r"controllate fino a:\s*(\d+)/(\d{2})/CIR", open(LIST, encoding="utf-8").read())
    if not m:
        sys.exit("riga 'controllate fino a: N/AA/CIR' assente in liste/italia-sovrapprezzo.txt")
    return int(m.group(1)), int(m.group(2))


def fetch(url):
    req = urllib.request.Request(url, headers={"User-Agent": UA})
    try:
        with urllib.request.urlopen(req, timeout=30) as r:
            data = r.read()
            return data if data[:4] == b"%PDF" else None
    except urllib.error.HTTPError as e:
        if e.code in (403, 404, 410):
            return None
        raise


def find(n, yy):
    for name in NAMES:
        url = BASE.format(year=2000 + yy) + name.format(n=n, yy=f"{yy:02d}")
        data = fetch(url)
        if data:
            return url, data
        time.sleep(0.5)
    return None, None


def text_of(pdf):
    r = subprocess.run(["pdftotext", "-q", "-", "-"], input=pdf, capture_output=True, timeout=120)
    return r.stdout.decode("utf-8", "replace")


def main():
    n0, yy0 = last_checked()
    yy_now = time.gmtime().tm_year % 100
    # raggiungibilità: la delibera dell'ultima riga controllata deve esistere
    try:
        url, _ = find(n0, yy0)
    except (urllib.error.URLError, TimeoutError, OSError) as e:
        sys.exit(f"sito AGCOM non raggiungibile: {e}")
    if not url:
        sys.exit(f"delibera {n0}/{yy0:02d}/CIR non trovata: forse AGCOM ha cambiato gli indirizzi dei PDF")
    print(f"ultima controllata: {n0}/{yy0:02d}/CIR ({url})")
    found, relevant = [], []
    for yy in range(yy0, yy_now + 1):
        n, misses = (n0 + 1 if yy == yy0 else 1), 0
        while misses < MISSES and n < 400:
            url, pdf = find(n, yy)
            if url:
                misses = 0
                ref = f"{n}/{yy:02d}/CIR"
                found.append(ref)
                text = text_of(pdf)
                hits = sorted({m.group(0).lower() for m in KEYWORDS.finditer(text)})
                if len(text.strip()) < 500:
                    hits = ["testo non leggibile (PDF scansionato?)"]  # nel dubbio, da guardare a mano
                print(f"{ref}: {url} [{len(text)} caratteri] {'-> DA CONTROLLARE: ' + ', '.join(hits) if hits else '(non riguarda i sovrapprezzo)'}")
                if hits:
                    relevant.append((ref, url, hits))
            else:
                misses += 1
            n += 1
    print(f"nuove delibere CIR: {len(found)}, da controllare: {len(relevant)}")
    out = os.environ.get("GITHUB_OUTPUT")
    if out and relevant:
        body = "\n".join(f"- [{r}]({u}): {', '.join(h)}" for r, u, h in relevant)
        with open(out, "a", encoding="utf-8") as f:
            f.write(f"latest={relevant[-1][0]}\n")
            f.write("body<<FINE_ELENCO\n" + body + "\nFINE_ELENCO\n")


main()
