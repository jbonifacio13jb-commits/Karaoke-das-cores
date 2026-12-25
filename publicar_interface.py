"""Publica a interface REAL do palco sem recompilar o APK.
O catálogo raiz nunca é usado como interface do palco.
"""
from pathlib import Path
import hashlib, json, re, datetime, subprocess, shutil

ROOT = Path(__file__).resolve().parent
source = ROOT / "interface" / "palco.html"
data_source = ROOT / "catalogo" / "musicas.json"
pdf_source = ROOT / "catalogo" / "CATALOGO_KARAOKE_OFICIAL.pdf"

if not source.is_file():
    raise SystemExit("Interface do palco ausente: interface/palco.html")
raw = source.read_bytes()
if not 0 < len(raw) <= 300 * 1024:
    raise SystemExit(f"Interface precisa ter até 300 KiB; tamanho atual: {len(raw)} bytes.")
html = raw.decode("utf-8")
if not re.search(r"<head\b", html, re.I) or "<title>VIDEOKE SHOW</title>" not in html or "vsk-native-ready-v6" not in html:
    raise SystemExit("Arquivo indicado não parece ser a interface completa do palco 6.0.")
if re.search(r"<(?:iframe|frame|object|embed)\b|<script\b[^>]*\bsrc\s*=|<base\b", html, re.I):
    raise SystemExit("Interface não pode carregar frames, objetos, base ou scripts externos.")
scripts = re.findall(r"<script(?:\s[^>]*)?>([\s\S]*?)</script>", html, re.I)
if not scripts:
    raise SystemExit("Nenhum script encontrado.")
for script in scripts:
    subprocess.run(["node", "--check", "-"], input=script, text=True, check=True)

if not data_source.is_file():
    raise SystemExit("Arquivo ausente: catalogo/musicas.json")
songs = json.loads(data_source.read_text(encoding="utf-8"))
if not isinstance(songs, list) or not songs:
    raise SystemExit("catalogo/musicas.json não contém lista válida de músicas.")
if not pdf_source.is_file() or not pdf_source.read_bytes().startswith(b"%PDF"):
    raise SystemExit("PDF oficial ausente ou inválido.")

assets = ROOT / "interface" / "assets"
assets.mkdir(parents=True, exist_ok=True)
shutil.copy2(data_source, assets / "musicas.json")
shutil.copy2(pdf_source, assets / "CATALOGO_KARAOKE_OFICIAL.pdf")

digest = hashlib.sha256(raw).hexdigest()
releases = ROOT / "interface" / "releases"
releases.mkdir(parents=True, exist_ok=True)
release = releases / (digest + ".html")
if release.exists() and release.read_bytes() != raw:
    raise SystemExit("Conflito: release existente com mesmo hash e conteúdo diferente.")
release.write_bytes(raw)

manifest_path = ROOT / "interface" / "manifest.json"
version = "6.1 PALCO " + datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%d %H:%M UTC")
manifest_path.write_text(json.dumps({
    "nativeApi": 1,
    "version": version,
    "size": len(raw),
    "sha256": digest,
    "catalogPath": "assets/musicas.json",
    "catalogCount": len(songs),
    "pdfPath": "assets/CATALOGO_KARAOKE_OFICIAL.pdf"
}, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
print(f"PALCO publicado: {digest} ({len(raw)} bytes); músicas: {len(songs)}")
