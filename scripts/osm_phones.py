#!/usr/bin/env python3
"""Da un export GeoJSONSeq di osmium alle righe "telefoni<TAB>nome" per aziende-build.
Dati © contributori OpenStreetMap, licenza ODbL."""
import json
import sys


def main(path):
    out = sys.stdout
    n = 0
    with open(path, encoding="utf-8") as f:
        for line in f:
            line = line.strip().lstrip("\x1e")
            if not line:
                continue
            try:
                p = json.loads(line).get("properties", {})
            except ValueError:
                continue
            name = p.get("name") or p.get("brand") or p.get("operator")
            phones = ";".join(filter(None, (p.get("phone"), p.get("contact:phone"), p.get("contact:mobile"))))
            if not name or not phones:
                continue
            city = p.get("addr:city")
            label = f"{name} · {city}" if city and city.lower() not in name.lower() else name
            label = " ".join(label.replace("\t", " ").split())
            out.write(f"{phones.replace(chr(9), ' ')}\t{label}\n")
            n += 1
    print(f"attività con telefono: {n}", file=sys.stderr)


if __name__ == "__main__":
    main(sys.argv[1])
