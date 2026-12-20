"""Índice de capas por nome normalizado e código inteiro; uma imagem por artista.
Não apaga nem renomeia as originais. Compatível com os leitores 5.2 e 5.3."""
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

extensoes = {'.jpg', '.jpeg', '.png', '.webp'}
especiais = {'logo', 'qrlista', 'catalogo de musicas', 'capaoficial', 'bgpadrao'}
def chave_artista(nome):
    nome = unicodedata.normalize('NFD', nome)
    nome = re.sub(r'[\u0300-\u036f]', '', nome)
    return re.sub(r'[^A-Z0-9]+', ' ', nome.upper()).strip()
def codigo(raw):
    s = str(raw).strip()
    if re.fullmatch(r'\d{6}',s) and 275921 <= int(s) <= 276010:
        return str(2613+int(s)-275921)
    return str(int(s)).zfill(4) if re.fullmatch(r'\d{1,6}', s) and 1 <= int(s) <= 9999 else ''
def partes(stem):
    tokens = r'\d{1,6}(?:\s*[,;+_]\s*\d{1,6})*'
    m = re.fullmatch(r'('+tokens+r')\s*[-–—]\s*(.+)', stem)
    if m:
        return m[2].strip(), [codigo(c) for c in re.findall(r'\d+', m[1]) if codigo(c)]
    m = re.fullmatch(tokens, stem)
    if m:
        return '', [codigo(c) for c in re.findall(r'\d+', stem) if codigo(c)]
    m = re.fullmatch(r'(.+?)\s*[-–—]\s*('+tokens+r')', stem)
    if m:
        return m[1].strip(), [codigo(c) for c in re.findall(r'\d+', m[2]) if codigo(c)]
    return stem.strip(), []

# O catálogo ajuda a herdar uma capa numérica, mas nunca troca um artista
# informado na imagem por um nome diferente da mesma faixa.
songs = {}
try:
    for s in json.loads((catalogo/'musicas.json').read_text(encoding='utf-8'))['songs']:
        c, n = codigo(s['code']), str(s.get('artist','')).strip()
        if c and chave_artista(n) not in {'','ARTISTA DESCONHECIDO','DESCONHECIDO','UNKNOWN'}:
            songs[c]=n
except (OSError, ValueError, KeyError, TypeError):
    pass

capas=[]; grupos={}; numericas={}; owners={}; conflitos=set()
for arquivo in sorted(pasta_capas.rglob('*')):
    if not arquivo.is_file() or arquivo.suffix.lower() not in extensoes: continue
    if any(part.startswith('.') for part in arquivo.relative_to(pasta_capas).parts): continue
    if re.fullmatch(r'vsk-[0-9a-f]{64}\.(jpg|jpeg|png|webp)', arquivo.name, re.I): continue
    if arquivo.stem.lower() in especiais or arquivo.stem.lower().startswith(('bgoficial','bgprincipal')): continue
    nome, codes = partes(arquivo.stem)
    k=chave_artista(nome)
    if not k and codes:
        names={chave_artista(songs[c]):songs[c] for c in codes if c in songs}
        if len(names)==1: k,nome=next(iter(names.items()))
    dados=arquivo.read_bytes()
    if not dados: continue
    digest=hashlib.sha256(dados).hexdigest()
    capas.append({'path': arquivo.relative_to(root).as_posix(), 'version':digest[:16]})
    if k:
        a=grupos.setdefault(k, {'name':nome,'source':arquivo,'codes':set()})
        a['codes'].update(codes)
        for c in codes:
            if c in owners and owners[c]!=k: conflitos.add(c)
            else: owners[c]=k
    else:
        for c in codes: numericas.setdefault(c, arquivo)
# Uma imagem de artista fica disponível por TODOS os códigos conhecidos do grupo.
for c,nome in songs.items():
    k=chave_artista(nome)
    if k in grupos:
        if c in owners and owners[c]!=k: conflitos.add(c)
        else:
            grupos[k]['codes'].add(c); owners[c]=k

def alias(arquivo):
    dados=arquivo.read_bytes()
    name='vsk-'+hashlib.sha256(dados).hexdigest()+arquivo.suffix.lower()
    dest=pasta_capas/name
    if not dest.exists() or dest.read_bytes()!=dados: dest.write_bytes(dados)
    return name
artists=[]
for k,a in sorted(grupos.items()):
    artists.append({'name':a['name'],'file':alias(a['source']),
                    'codes':sorted(a['codes']-conflitos, key=int)})
byCode=[{'code':c,'name':'','file':alias(p)} for c,p in sorted(numericas.items(),key=lambda i:int(i[0])) if c not in owners and c not in conflitos]
if not artists and not byCode: raise SystemExit('ERRO: nenhuma capa reconhecida; índice anterior preservado.')
doc={'schemaVersion':1,'covers':capas,'artists':artists,'byCode':byCode}
temp=catalogo/'capas.json.tmp'
temp.write_text(json.dumps(doc,ensure_ascii=False,separators=(',',':'))+'\n',encoding='utf-8')
temp.replace(catalogo/'capas.json')
print(f'SUCESSO: {len(capas)} imagens; {len(artists)} artistas; {len(byCode)} códigos sem nome; {len(conflitos)} conflitos ignorados.')
