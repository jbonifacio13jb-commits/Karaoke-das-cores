from pathlib import Path
import hashlib, json
root = Path(__file__).resolve().parent.parent
folders = {'capa','capas','cover','covers','artistas','cantores'}
extensions = {'.jpg','.jpeg','.png','.webp','.gif'}
covers = []
for p in sorted(root.rglob('*')):
    if not p.is_file() or p.suffix.lower() not in extensions:
        continue
    rel = p.relative_to(root)
    if any(x.startswith('.') for x in rel.parts):
        continue
    special = p.stem.lower() in {'logo','qrlista','catalogo de musicas','capaoficial','bgpadrao'} or p.stem.lower().startswith(('bgoficial','bgprincipal'))
    if not any(x.lower() in folders for x in rel.parts[:-1]) and not special:
        continue
    covers.append({'path':rel.as_posix(),'version':hashlib.sha256(p.read_bytes()).hexdigest()[:16]})
target=root/'catalogo'/'capas.json'
target.parent.mkdir(exist_ok=True)
target.write_text(json.dumps({'schemaVersion':1,'covers':covers},ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
print(f'{len(covers)} imagens indexadas.')
