#!/usr/bin/env python3
"""Gera o catálogo HTML interativo com a base musical embutida."""
from pathlib import Path
import json, re, sys

ROOT = Path(__file__).resolve().parent
SOURCE = ROOT / "catalogo" / "musicas.json"
TEMPLATE = ROOT / "catalogo_interativo_template.html"
OUT = ROOT / "site" / "index.html"

if not SOURCE.exists():
    raise SystemExit(f"Base não encontrada: {SOURCE}")
if not TEMPLATE.exists():
    raise SystemExit(f"Modelo não encontrado: {TEMPLATE}")

data = json.loads(SOURCE.read_text(encoding="utf-8-sig"))
songs = data.get("songs", data if isinstance(data, list) else [])
if not isinstance(songs, list):
    raise SystemExit("Formato de músicas.json não reconhecido.")

clean = []
seen = set()
for item in songs:
    if not isinstance(item, dict):
        continue
    code = str(item.get("code", "")).strip()
    if not code:
        continue
    digits = re.sub(r"\\D", "", code)
    if not digits:
        continue
    code = digits.zfill(4)
    key = code
    # Preserva o primeiro registro de cada código para evitar duplicação.
    if key in seen:
        continue
    seen.add(key)
    clean.append({
        "code": code,
        "artist": str(item.get("artist", item.get("singer", "ARTISTA NÃO INFORMADO"))).strip(),
        "title": str(item.get("title", item.get("song", "MÚSICA NÃO INFORMADA"))).strip()
    })
clean.sort(key=lambda x: int(x["code"]))
html = TEMPLATE.read_text(encoding="utf-8")
payload = json.dumps(clean, ensure_ascii=False, separators=(",", ":")).replace("</", "<\\\\/")
if "__CATALOG_DATA__" not in html:
    raise SystemExit("Marcador da base não encontrado no modelo.")
html = html.replace("__CATALOG_DATA__", payload)
OUT.parent.mkdir(parents=True, exist_ok=True)
OUT.write_text(html, encoding="utf-8")
print(f"Catálogo gerado: {len(clean)} músicas; códigos {clean[0]['code']}–{clean[-1]['code']}.")
