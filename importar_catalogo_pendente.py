"""Importação manual aditiva do JSON exportado pelo APK, sem trocar códigos."""
from pathlib import Path
import json,re,unicodedata
from datetime import datetime, timezone

ROOT=Path(__file__).resolve().parent
CAT=ROOT/'catalogo'; canonical=CAT/'musicas.json'; entry=CAT/'entrada/catalogo_pendente.json'
UNKNOWN={'','ARTISTA DESCONHECIDO','DESCONHECIDO','UNKNOWN','SEM ARTISTA','VIDEOS','VIDEO','KARAOKE','MUSICAS'}
REVISION='4digitos-2026-12-20'
def norm(s):
    return re.sub(r'[^A-Z0-9]+',' ', ''.join(c for c in unicodedata.normalize('NFD',s.upper()) if unicodedata.category(c)!='Mn')).strip()
def pathkey(s):
    if not isinstance(s,str) or not s.strip() or s.startswith(('/', '\\')) or re.match(r'^[A-Za-z][A-Za-z0-9+.-]*:',s):
        raise ValueError('Caminho precisa ser relativo à pasta KARAOKÊ.')
    parts=[x for x in s.replace('\\','/').split('/') if x]
    if any(x in ('.','..') or '\x00' in x for x in parts):raise ValueError('Caminho inválido.')
    parts=[''.join(c for c in unicodedata.normalize('NFD',x.upper()) if unicodedata.category(c)!='Mn') for x in parts]
    if 'KARAOKE' in parts: parts=parts[parts.index('KARAOKE')+1:]
    result='/'.join(parts)
    if not result.endswith('.MP4'):raise ValueError('Arquivo não é MP4: '+s)
    return result
def code(s):
    if not re.fullmatch(r'[0-9]{1,4}',str(s)) or not 1<=int(s)<=9999:raise ValueError('Código inválido: '+str(s))
    return str(int(s)).zfill(4)
def validate(d):
    if d.get('schemaVersion')!=1 or d.get('catalogRevision')!=REVISION or not isinstance(d.get('songs'),list):raise ValueError('Catálogo incompatível com a versão 5.4/5.5.')
    codes=set();paths=set()
    for a in d['songs']:
        c,p=code(a['code']),pathkey(a['filePath'])
        if c in codes or p in paths:raise ValueError('Código/caminho duplicado: '+c)
        if not isinstance(a.get('artist'),str) or not isinstance(a.get('title'),str):raise ValueError('Metadados inválidos: '+c)
        codes.add(c);paths.add(p)
def basekey(p):
    return norm(re.sub(r'^\d{1,6}\s*[-–—]\s*','',re.sub(r'\.MP4$','',p.split('/')[-1],flags=re.I)))
def merge(old, new):
    validate(old);validate(new)
    songs=[dict(x) for x in old['songs']]
    bycode={code(x['code']):x for x in songs}; bypath={pathkey(x['filePath']):x for x in songs}
    changes=0
    for raw in new['songs']:
        x=dict(raw); c=code(x['code']); x['code']=c;p=pathkey(x['filePath'])
        other=bypath.get(p);existing=bycode.get(c)
        if other is not None and code(other['code'])!=c:raise ValueError(f'Conflito: caminho já pertence ao código {other["code"]}, não {c}.')
        if existing:
            op=pathkey(existing['filePath'])
            if op!=p:
                if not existing.get('legacy'):raise ValueError(f'Conflito de código {c}. Não foi renumerado.')
                if op.split('/')[-1]!=p.split('/')[-1] and basekey(op)!=basekey(p) and not re.fullmatch(r'0*'+str(int(c))+r'\.MP4',p.split('/')[-1]):
                    raise ValueError(f'Conflito de código legado {c}. Confira os dois nomes.')
            if existing.get('legacy'):
                bypath.pop(op,None);existing['filePath']=x['filePath'];existing.pop('legacy',None)
                if norm(existing['artist']) in UNKNOWN and norm(x['artist']) not in UNKNOWN:existing['artist']=x['artist']
                bypath[p]=existing;changes+=1
            # Correção de cantor desconhecido do mesmo arquivo não altera o código.
            elif op==p and norm(existing['artist']) in UNKNOWN and norm(x['artist']) not in UNKNOWN:
                existing['artist']=x['artist'];changes+=1
        else:
            x.pop('legacy',None)
            bycode[c]=x;bypath[p]=x;songs.append(x);changes+=1
    if not changes:return old,0
    songs.sort(key=lambda x:int(x['code']))
    artists={}
    for x in songs:
        k=norm(x['artist'])
        if k in UNKNOWN:continue
        artists.setdefault(k,{'name':x['artist'],'codes':[]})['codes'].append(code(x['code']))
    doc={**old,'updatedAt':datetime.now(timezone.utc).isoformat(),'songs':songs,'artists':[artists[k] for k in sorted(artists)]}
    validate(doc);return doc,changes
def main():
    if not entry.exists():print('Nenhum catálogo pendente para importar.');return
    old=json.loads(canonical.read_text(encoding='utf-8-sig'));new=json.loads(entry.read_text(encoding='utf-8-sig'))
    merged,n=merge(old,new)
    if n:
        tmp=canonical.with_suffix('.json.tmp');tmp.write_text(json.dumps(merged,ensure_ascii=False,separators=(',',':'))+'\n',encoding='utf-8');tmp.replace(canonical)
    entry.unlink() # removido somente após aceitar a importação; permanece no histórico Git.
    print(f'Importação concluída: {n} inclusões/ajustes; {len(merged["songs"])} músicas; códigos preservados.')
if __name__=='__main__':main()
