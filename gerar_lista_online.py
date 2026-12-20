"""Regenera os arquivos públicos de consulta a partir do catálogo canônico."""
from pathlib import Path
import json
import unicodedata
import re
from collections import defaultdict

ROOT = Path(__file__).resolve().parent
CAT = ROOT / "catalogo"
doc = json.loads((CAT / "musicas.json").read_text(encoding="utf-8"))
def code(s):
    value = int(s)
    if not 1 <= value <= 9999:
        raise ValueError("Código fora da faixa")
    return str(value).zfill(4)
def norm(name):
    return re.sub(r'[^A-Z0-9]+', ' ', unicodedata.normalize('NFD',name).encode('ascii','ignore').decode().upper()).strip()
def flat(name):
    return ' '.join(name.split())
songs = sorted(doc["songs"], key=lambda s: int(s["code"]))
seen = set()
artists = {}
for s in songs:
    c = code(s["code"])
    if c in seen:
        raise ValueError("Código duplicado: " + c)
    seen.add(c)
    name = flat(s["artist"])
    k = norm(name)
    if k and k not in {"ARTISTA DESCONHECIDO","VIDEOS","KARAOKE"}:
        a = artists.setdefault(k, {"name":name,"codes":[]})
        a["codes"].append(c)
ordered = [artists[k] for k in sorted(artists)]
(CAT / "lista.txt").write_text("\n".join(f"{code(s['code'])} - {flat(s['artist']) or 'ARTISTA DESCONHECIDO'} - {flat(s['title'])}" for s in songs)+"\n", encoding="utf-8")
(CAT / "cantores-atualizado.txt").write_text("\n".join(a["name"]+" - "+", ".join(a["codes"]) for a in ordered)+"\n", encoding="utf-8")
(CAT / "cantores.json").write_text(json.dumps({"schemaVersion":1,"catalogRevision":doc.get("catalogRevision"),"artists":ordered},ensure_ascii=False,separators=(',',':'))+"\n",encoding="utf-8")
print(f"{len(songs)} músicas; {len(ordered)} artistas; {len(seen)} códigos únicos")
