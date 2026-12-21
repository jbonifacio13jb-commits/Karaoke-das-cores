"""Gera a publicação imutável da interface 6.x; não gera um APK."""
from pathlib import Path
import hashlib, json, re, datetime, subprocess, tempfile

ROOT = Path(__file__).resolve().parent
source = ROOT / 'index.html'
raw = source.read_bytes()
if not 0 < len(raw) <= 300 * 1024:
    raise SystemExit('Interface precisa ter até 300 KiB; mantenha imagens e mídias fora do HTML.')
html = raw.decode('utf-8')
if not re.search(r'<head\s*>', html, re.I) or 'vsk-native-ready-v6' not in html:
    raise SystemExit('Interface sem o contrato de inicialização 6.0.')
if re.search(r'<(?:iframe|frame|object|embed)\b|<script\b[^>]*\bsrc\s*=|<base\b', html, re.I):
    raise SystemExit('Interface não pode carregar frames, objetos, base ou scripts externos.')
scripts = re.findall(r'<script(?:\s[^>]*)?>([\s\S]*?)</script>', html, re.I)
if not scripts:
    raise SystemExit('Nenhum script encontrado.')
for script in scripts:
    subprocess.run(['node','--check','-'],input=script,text=True,check=True)
digest = hashlib.sha256(raw).hexdigest()
folder = ROOT / 'interface'
releases = folder / 'releases'
releases.mkdir(parents=True,exist_ok=True)
release = releases / (digest+'.html')
if release.exists() and release.read_bytes()!=raw:
    raise SystemExit('A publicação existente está corrompida; confira o histórico.')
release.write_bytes(raw)
manifest = folder/'manifest.json'
try:
    old = json.loads(manifest.read_text(encoding='utf-8'))
except (OSError, ValueError):
    old = {}
if old.get('sha256')==digest and old.get('nativeApi')==1 and old.get('size')==len(raw):
    print('Interface já publicada:',digest)
else:
    version = '6.0 UI '+datetime.datetime.now(datetime.timezone.utc).strftime('%Y-%m-%d %H:%M UTC')
    tmp=manifest.with_suffix('.tmp')
    tmp.write_text(json.dumps({'nativeApi':1,'version':version,'size':len(raw),'sha256':digest},indent=2)+'\n',encoding='utf-8')
    tmp.replace(manifest)
    print('Interface publicada:',digest)
