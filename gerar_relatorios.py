"""Relatórios no GitHub, sem alterar músicas ou capas; preserva a última inclusão."""
from pathlib import Path
from datetime import datetime, timezone
from collections import defaultdict
import json, re, unicodedata

CAT = Path(__file__).resolve().parent / 'catalogo'
def clean(s): return ' '.join(str(s or '').split())
def key(s):
    s=unicodedata.normalize('NFD',clean(s)).encode('ascii','ignore').decode().upper()
    return re.sub(r'[^A-Z0-9]+',' ',s).strip()
def code(s):
    s=str(s).strip()
    if s.isdigit() and 275921<=int(s)<=276010: return str(2613+int(s)-275921)
    return str(int(s)).zfill(4) if s.isdigit() and 1<=int(s)<=9999 else ''
def valid_code(s): return isinstance(s,str) and re.fullmatch(r'\d{4}',s) and int(s)>0
def read_json(p): return json.loads(p.read_text(encoding='utf-8-sig'))
def write(p, text):
    tmp=p.with_suffix(p.suffix+'.tmp'); tmp.write_text(text,encoding='utf-8'); tmp.replace(p)
def lines(songs): return [f"{s['code']} - {clean(s.get('artist')) or 'ARTISTA DESCONHECIDO'} - {clean(s.get('title'))}" for s in sorted(songs,key=lambda s:s['code'])]

def generate(cat=CAT):
    doc=read_json(cat/'musicas.json')
    songs=[]; seen_now=set()
    if doc.get('schemaVersion')!=1 or not isinstance(doc.get('songs'),list): raise ValueError('Catálogo inválido')
    for s in doc['songs']:
        c=code(s['code'])
        if not c or c in seen_now: raise ValueError('Código inválido/duplicado '+str(s['code']))
        seen_now.add(c); songs.append({'code':c,'artist':clean(s.get('artist')),'title':clean(s.get('title'))})
    if not songs: raise ValueError('Catálogo vazio; relatórios anteriores preservados')
    now=datetime.now(timezone.utc).isoformat(timespec='seconds')
    state_path=cat/'estado_relatorios.json'
    if state_path.exists():
        state=read_json(state_path)
        if state.get('schemaVersion')!=1 or not isinstance(state.get('seen'),list) or not all(valid_code(c) for c in state['seen']) or not isinstance(state.get('batches'),list):
            raise ValueError('Estado de relatórios inválido; arquivos anteriores preservados')
        known=set(state['seen']); batches=state['batches']; initialized=state['initialized']; prior=True
    else:
        known=set(); batches=[]; initialized=now; prior=False
        previous=cat/'lista.txt'
        if previous.exists():
            for line in previous.read_text(encoding='utf-8-sig').splitlines():
                m=re.match(r'^\s*(\d{1,6})\s*[-–—]',line)
                if m and code(m[1]): known.add(code(m[1]))
            prior=bool(known)
    added=[s for s in songs if s['code'] not in known] if prior else []
    if added: batches=batches+[{'at':now,'songs':sorted(added,key=lambda s:s['code'])}]
    known |= seen_now
    last=batches[-1] if batches else None
    state={'schemaVersion':1,'initialized':initialized,'seen':sorted(known),'batches':batches}
    missing=defaultdict(list); names={}; index_file=cat/'capas.json'
    if index_file.exists():
        index=read_json(index_file)
        if index.get('schemaVersion')!=1 or not isinstance(index.get('artists'),list): raise ValueError('Índice de capas inválido')
        def exists(file):
            return isinstance(file,str) and re.fullmatch(r'[A-Za-z0-9_-]+\.(?i:jpg|jpeg|png|webp)',file) and (cat/'capas'/file).is_file()
        by_artist={key(a['name']) for a in index['artists'] if exists(a.get('file'))}
        by_code={}
        for a in index['artists']:
            if exists(a.get('file')):
                for c in a.get('codes',[]): by_code[code(c)]=key(a.get('name'))
        for a in index.get('byCode',[]):
            if exists(a.get('file')): by_code[code(a.get('code'))]=key(a.get('name'))
        for song in songs:
            k=key(song['artist']); c=song['code']
            if k in by_artist or (c in by_code and (not by_code[c] or not k or by_code[c]==k)): continue
            group=k if k and k not in {'ARTISTA DESCONHECIDO','DESCONHECIDO','UNKNOWN'} else 'SEM ARTISTA '+c
            names[group]=song['artist'] or 'ARTISTA DESCONHECIDO'; missing[group].append(c)
        capa='CAPAS FALTANDO — ÍNDICE ONLINE\nConsidera associação e existência no GitHub, não capas locais nem decodificação.\nGrupos sem capa: '+str(len(missing))+'\n\n'+'\n'.join(names[k]+' - '+', '.join(sorted(missing[k])) for k in sorted(missing))+'\n'
    else: capa='CAPAS FALTANDO — ÍNDICE ONLINE\nNão foi possível conferir: catalogo/capas.json indisponível.\n'
    updates = ('MÚSICAS NOVAS — ÚLTIMA INCLUSÃO (UTC): '+last['at']+'\nTotal: '+str(len(last['songs']))+'\n\n'+'\n'.join(lines(last['songs']))+'\n') if last else 'MÚSICAS NOVAS\nBase registrada em '+initialized+'. Nenhuma inclusão registrada ainda.\n'
    history=['HISTÓRICO DE INCLUSÕES (UTC)','Base: '+initialized,'Total de inclusões: '+str(sum(len(b['songs']) for b in batches)),'']
    for b in batches: history += [b['at']+' — '+str(len(b['songs']))+' novas',*lines(b['songs']),'']
    write(cat/'capas_faltando.txt',capa)
    write(cat/'musicas_novas.txt',updates)
    write(cat/'historico_atualizacoes.txt','\n'.join(history)+'\n')
    write(state_path,json.dumps(state,ensure_ascii=False,separators=(',',':'))+'\n')
    print(f'{len(songs)} músicas; {len(added)} inclusões; {len(missing)} grupos sem capa no índice disponível')

if __name__=='__main__': generate()
