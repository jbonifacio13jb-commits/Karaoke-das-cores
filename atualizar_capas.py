from pathlib import Path
import hashlib
import json
import re
import unicodedata

root = Path(__file__).resolve().parent
if root.name.lower() == 'scripts':
    root = root.parent
catalogo = root / 'catalogo'
pasta_capas = catalogo / 'capas'
if not pasta_capas.is_dir():
    raise SystemExit('ERRO: catalogo/capas não encontrada.')

extensoes = {'.jpg', '.jpeg', '.png', '.webp', '.gif'}
formatos_android = extensoes - {'.gif'}
pastas_validas = {'capa', 'capas', 'cover', 'covers', 'artistas', 'cantores'}
especiais = {'logo', 'qrlista', 'catalogo de musicas', 'capaoficial', 'bgpadrao'}
capas = []
artistas = {}

def chave_artista(nome):
    nome = unicodedata.normalize('NFD', nome)
    nome = re.sub(r'[\u0300-\u036f]', '', nome)
    return re.sub(r'[^A-Z0-9]+', ' ', nome.upper()).strip()

for arquivo in sorted(root.rglob('*')):
    if not arquivo.is_file() or arquivo.suffix.lower() not in extensoes:
        continue
    relativo = arquivo.relative_to(root)
    if any(p.startswith('.') for p in relativo.parts):
        continue
    if arquivo.parent == pasta_capas and re.fullmatch(r'vsk-[0-9a-f]{64}\.(jpg|jpeg|png|webp)', arquivo.name):
        continue
    especial = arquivo.stem.lower() in especiais or arquivo.stem.lower().startswith(('bgoficial', 'bgprincipal'))
    if not set(p.lower() for p in relativo.parts[:-1]) & pastas_validas and not especial:
        continue
    dados = arquivo.read_bytes()
    digest = hashlib.sha256(dados).hexdigest()
    capas.append({'path': relativo.as_posix(), 'version': digest[:16]})
    if arquivo.parent != pasta_capas or arquivo.suffix.lower() not in formatos_android:
        continue
    # Aceita artista.jpg e prefixos com um ou mais códigos: 0012, 0013 - Artista.jpg.
    m = re.fullmatch(r'(?:\d{1,6}(?:\s*[,;_+]\s*\d{1,6})*)\s*[-–—]\s*(.+)', arquivo.stem)
    nome = (m.group(1) if m else arquivo.stem).strip()
    if especial or nome.isdigit():
        continue
    chave = chave_artista(nome)
    if not chave or chave in artistas:
        continue
    alias = 'vsk-' + digest + arquivo.suffix.lower()
    destino = pasta_capas / alias
    if not destino.exists() or destino.read_bytes() != dados:
        destino.write_bytes(dados)
    artistas[chave] = {'name': nome, 'file': alias}

if not artistas:
    raise SystemExit('ERRO: nenhuma capa de artista reconhecida; índice anterior preservado.')

(catalogo / 'capas.json').write_text(json.dumps({'schemaVersion': 1, 'covers': capas, 'artists': [artistas[k] for k in sorted(artistas)]}, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
print(f'SUCESSO: {len(capas)} imagens, {len(artistas)} artistas.')
