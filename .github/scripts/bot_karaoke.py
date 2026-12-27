#!/usr/bin/env python3
"""Fiscal do Karaokê das Cores. Após Actions de preparação, revisão e publicação explícita."""
from __future__ import annotations

import argparse
import datetime as dt
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import textwrap
import time
from urllib.request import Request, urlopen
import unicodedata

ROOT = Path.cwd()
CAT = ROOT / 'catalogo'
PENDING = CAT / 'entrada' / 'catalogo_pendente.json'
PUBLIC = os.environ.get('KARAOKE_PUBLIC_URL', 'https://jbonifacio13jb-commits.github.io/Karaoke-das-cores/').rstrip('/') + '/'
REPORT = Path(os.environ.get('KARAOKE_REPORT', 'relatorio-bot.md'))
IMAGE_EXT = {'.jpg', '.jpeg', '.png', '.webp'}
PDFS = ['CATALOGO_KARAOKE_IMPRESSAO.pdf', 'CATALOGO_KARAOKE_OFICIAL.pdf', 'CATALOGO_KARAOKE_ATUALIZADO.pdf']
GENERATED = ['lista.txt','cantores-atualizado.txt','cantores.json','capas.json',
             'capas_faltando.txt','musicas_novas.txt','historico_atualizacoes.txt',
             'estado_relatorios.json','versao.json','bot_estado.json', *PDFS]
AUTO = ['catalogo-musicas.yml','catalogo-pdf.yml','publicar-catalogo-interativo.yml','importar-capas.yml']

def sha(raw): return hashlib.sha256(raw).hexdigest()
def norm(s): return re.sub(r'[^A-Z0-9]+', ' ', unicodedata.normalize('NFKD',str(s or '')).encode('ascii','ignore').decode().upper()).strip()
def clean(s): return ' '.join(str(s or '').split())
def read(p): return json.loads(p.read_text(encoding='utf-8-sig'))
def write_json(p, data):
    p.parent.mkdir(parents=True, exist_ok=True)
    p.write_text(json.dumps(data, ensure_ascii=False, separators=(',',':'))+'\n',encoding='utf-8')
def command(*args, capture=False):
    return subprocess.run(args, cwd=ROOT, check=True, text=True, capture_output=capture).stdout.strip() if capture else subprocess.run(args, cwd=ROOT, check=True)
def get_public(path):
    req = Request(PUBLIC+path+'?bot='+str(time.time_ns()),headers={'User-Agent':'Karaoke-Catalogo-Bot/1.0','Cache-Control':'no-cache'})
    with urlopen(req, timeout=35) as response:
        data=response.read(30*1024*1024+1)
    if len(data)>30*1024*1024: raise ValueError('Arquivo público acima do limite de conferência.')
    return data
def songs_from(data, label, empty_ok=False):
    rows = data if isinstance(data,list) else data.get('songs') if isinstance(data,dict) else None
    if not isinstance(rows,list) or (not rows and not empty_ok):
        raise ValueError(f'{label}: esperado JSON com uma lista de músicas ou objeto songs não vazio.')
    out={}
    for i,s in enumerate(rows,1):
        if not isinstance(s,dict): raise ValueError(f'{label}: registro {i} não é objeto.')
        r=str(s.get('code','')).strip()
        if not re.fullmatch(r'\d{1,4}',r) or not 1<=int(r)<=9999:
            raise ValueError(f'{label}: código inválido {r!r}, registro {i}.')
        c=r.zfill(4)
        if c in out: raise ValueError(f'{label}: código duplicado {c}.')
        title=clean(s.get('title'))
        if not title: raise ValueError(f'{label}: título vazio {c}.')
        a=dict(s); a.update(code=c,title=title,artist=clean(s.get('artist')))
        out[c]=a
    return out
def label(s): return f"{s['code']} — {s.get('artist') or '(artista não informado)'} — {s['title']}"
def md(s): return str(s).replace('&','&amp;').replace('<','&lt;').replace('>','&gt;').replace('\n',' ').replace('\r',' ')
def rows_section(title, rows):
    out=[f'### {title} ({len(rows)})','']
    out.extend('- '+md(x) for x in rows)
    if not rows: out.append('Nenhum.')
    return out+['']
def local_covers():
    result={}
    for p in sorted((CAT/'capas').rglob('*')):
        if not p.is_file() or p.suffix.lower() not in IMAGE_EXT or p.name.startswith('vsk-') or any(x.startswith('.') for x in p.relative_to(CAT/'capas').parts): continue
        result[p.relative_to(ROOT).as_posix()]=sha(p.read_bytes())[:16]
    return result
def index_diff(covers, public_index):
    old={c.get('path'):c.get('version') for c in public_index.get('covers',[]) if isinstance(c,dict)}
    return sorted(k for k,v in covers.items() if old.get(k)!=v)
def compare(old,new):
    return (sorted(set(new)-set(old)), sorted(set(old)-set(new)),
            sorted(c for c in new.keys() & old.keys() if new[c]!=old[c]))
def legacy_status():
    """Confere se as Actions anteriores terminaram antes da geração final."""
    if os.environ.get('GITHUB_ACTIONS')!='true': return [], []
    repo=os.environ['GITHUB_REPOSITORY']
    names=AUTO+['catalogo-capas.yml','publicar-interface.yml']
    def inspect():
        active=[]; busy=[]
        for name in names:
            endpoint=f'repos/{repo}/actions/workflows/{name}'
            obj=json.loads(command('gh','api',endpoint,capture=True))
            if obj.get('state')=='active': active.append(name)
            # A execução antiga pode ainda estar em andamento mesmo depois de desativada.
            runs=json.loads(command('gh','api',endpoint+'/runs?branch=main&per_page=100',capture=True))
            for run in runs.get('workflow_runs',[]):
                state=run.get('status')
                if state!='completed':
                    busy.append(f"{name} #{run.get('run_number')} ({state})")
        return active,busy
    for attempt in range(7):
        active,busy=inspect()
        if not busy: return active,[]
        print('Aguardando rotinas anteriores: '+', '.join(busy),flush=True)
        if attempt<6: time.sleep(15)
    return active,busy
def audit():
    head=command('git','rev-parse','HEAD',capture=True)
    current=songs_from(read(CAT/'musicas.json'),'catalogo/musicas.json')
    remote_bytes=get_public('catalogo/musicas.json')
    published=songs_from(json.loads(remote_bytes),'catálogo publicado')
    candidate=dict(current); conflicts=[]
    pending={}
    if PENDING.is_file():
        pending=songs_from(read(PENDING),str(PENDING.relative_to(ROOT)))
        for c,new in pending.items():
            if c not in candidate: candidate[c]=new; continue
            old=candidate[c]
            # Jamais trocar um código já existente por outra gravação sem revisão humana.
            diffs=[k for k in ('title','artist','filePath') if clean(old.get(k)) and clean(new.get(k)) and norm(old.get(k))!=norm(new.get(k))]
            if diffs: conflicts.append(f'Código {c}: {label(old)} / pendente: {label(new)} ({", ".join(diffs)})')
            else:
                for k,v in new.items():
                    if k not in old or old[k] in (None,''): old={**old,k:v}
                candidate[c]=old
    added,removed,modified=compare(published,candidate)
    errors=[]
    if conflicts: errors.append('Conflitos de código na entrada. Corrija a origem, sem trocar códigos existentes automaticamente.')
    if removed: errors.append('O catálogo candidato perderia músicas que já estão publicadas. Restaure os códigos faltantes antes de publicar.')
    warnings=[]
    try:
        legacy,busy=legacy_status()
        if legacy:
            warnings.append('Rotinas antigas continuam disponíveis: '+', '.join(legacy)+'. O BOT executa as sete Actions antes da revisão, com links em etapas-actions.md. Gatilhos externos continuam ativos.')
        if busy:
            errors.append('Execuções anteriores ainda não terminaram. Aguarde e rode REVISAR novamente: '+', '.join(busy))
    except Exception as exc:
        errors.append('Não foi possível confirmar que as rotinas anteriores estão livres: '+str(exc))
    for p in [CAT/'index.html',ROOT/'interface/palco.html',ROOT/'publicar_interface.py',ROOT/'gerar_lista_online.py',ROOT/'gerar_relatorios.py',ROOT/'atualizar_capas.py',ROOT/'.github/workflows/catalogo-pdf.yml']:
        if not p.is_file() or not p.stat().st_size: errors.append('Arquivo obrigatório ausente: '+str(p.relative_to(ROOT)))
    covers=local_covers()
    try:
        online_index=json.loads(get_public('catalogo/capas.json'))
        if not isinstance(online_index,dict): raise ValueError('índice não é objeto')
        cover_changes=index_diff(covers,online_index)
    except Exception as exc:
        cover_changes=[]
        warnings.append('Não foi possível comparar o índice de capas publicado: '+str(exc))
    try:
        iface=songs_from(read(ROOT/'interface/assets/musicas.json'),'cópia TV')
        ia,ir,im=compare(iface,candidate)
        iface_info=f'{len(iface)} músicas; faltam {len(ia)} inclusões; {len(ir)} códigos extras; {len(im)} registros diferentes.'
    except Exception as exc: iface_info='Não validada; será sincronizada: '+str(exc)
    try:
        local_index=read(CAT/'capas.json')
        def file_exists(v):
            name=v.get('file')
            return isinstance(name,str) and Path(name).name==name and (CAT/'capas'/name).is_file()
        named={norm(a.get('name')) for a in local_index.get('artists',[]) if file_exists(a)}
        codes={str(c).zfill(4) for a in local_index.get('artists',[]) if file_exists(a) for c in a.get('codes',[])}
        codes|={str(a.get('code')).zfill(4) for a in local_index.get('byCode',[]) if file_exists(a)}
        missing=sorted({s.get('artist') or '(sem artista)' for c,s in candidate.items() if norm(s.get('artist')) not in named and c not in codes})
    except Exception: missing=[]; warnings.append('Índice local de capas inválido ou ausente; será regenerado se houver originais.')
    alt=[]
    for p in [ROOT/'musicas.json',CAT/'entrada'/'musicas.json']:
        if p.is_file():
            try:
                other=songs_from(read(p),str(p.relative_to(ROOT)))
                extra=sorted(set(other)-set(candidate))
                alt.append(f'{p.relative_to(ROOT)}: {len(other)} músicas, {len(extra)} códigos não presentes no candidato. Não será importado automaticamente.')
                if p.parent==PENDING.parent and extra: errors.append('Arquivo novo na entrada com nome errado: renomeie para catalogo_pendente.json.')
            except Exception as exc: alt.append(f'{p.relative_to(ROOT)}: formato não validado ({exc}).')
    deriv=[]
    for n in GENERATED:
        p=CAT/n
        if not p.is_file() or not p.stat().st_size: deriv.append(f'{n}: ausente/ vazio')
    try:
        lista={m.group(1) for l in (CAT/'lista.txt').read_text(encoding='utf-8-sig').splitlines() if (m:=re.match(r'^\s*(\d{4})\s*[-–—]',l))}
        deriv.append(f'lista.txt: {len(lista)} códigos; {len(set(candidate)-lista)} faltando; {len(lista-set(candidate))} extras.')
    except OSError: pass
    for pdf in PDFS:
        p=CAT/pdf
        if p.is_file():
            try:
                from pypdf import PdfReader
                # Não inferir lista exata de PDFs antigos: a contagem é da fonte JSON.
                pr=PdfReader(p)
                deriv.append(f'{pdf}: {len(pr.pages)} páginas; será regenerado a partir do candidato.')
            except Exception: deriv.append(f'{pdf}: leitura não validada; será regenerado.')
    try:
        oldstate=read(CAT/'bot_estado.json')
        prior=oldstate.get('sourceCommit','')
        changed=command('git','diff','--name-status',prior,head,'--','catalogo/entrada','catalogo/musicas.json','catalogo/capas','catalogo/index.html','interface/palco.html','qrlista.png',capture=True).splitlines() if re.fullmatch('[0-9a-f]{40}',prior) else []
        changed=[x for x in changed if '/vsk-' not in x]
    except Exception: changed=[]; warnings.append('Primeira execução: comparação de músicas usa o catálogo online; histórico de arquivos começará após publicar.')
    token=sha((head+'\n'+sha(remote_bytes)).encode())[:20].upper()
    artists={norm(s.get('artist')) for s in candidate.values()} - {''}
    lines=['# BOT KARAOKÊ — revisão antes de publicar','',
           '**Código de aprovação: disponível somente após a geração passar.**', '',
           f'- Commit aprovado: `{head}`',
           f'- Catálogo online: **{len(published)} músicas**',
           f'- JSON principal no GitHub: **{len(current)} músicas**',
           f'- Entrada pendente: **{len(pending)} registros**',
           f'- Resultado previsto: **{len(candidate)} músicas**, {len(artists)} nomes de artistas e maior código {max(candidate)}.',
           f'- Cópia de dados do palco/TV: {md(iface_info)}',
           f'- Capas originais encontradas: {len(covers)}; novas/alteradas em relação ao índice público: {len(cover_changes)}.',
           '', '**Resultado:** '+('BLOQUEADO — corrigir pendências.' if errors else 'EM CONFERÊNCIA — testando geração antes de autorizar a publicação.'), '']
    lines+=rows_section('Novas músicas em relação ao catálogo online',[label(candidate[c]) for c in added])
    lines+=rows_section('Músicas já publicadas que desapareceriam',[label(published[c]) for c in removed])
    lines+=rows_section('Registros alterados',[f'{label(published[c])} → {label(candidate[c])}' for c in modified])
    lines+=rows_section('Conflitos que exigem correção',conflicts)
    lines+=rows_section('Capas novas ou modificadas',cover_changes)
    lines+=rows_section('Artistas sem associação no índice atual (reconfere depois de gerar)',missing)
    lines+=rows_section('Outros arquivos de lista encontrados',alt)
    lines+=rows_section('Arquivos de entrada alterados desde publicação pelo bot',changed)
    lines+=rows_section('Conferência dos derivados',deriv)
    lines+=rows_section('Avisos',warnings)
    lines+=rows_section('Impedimentos',errors)
    lines+=['### Etapas da geração e publicação','',
        '1. Preservar códigos e incorporar somente novos registros válidos da entrada.',
        '2. Gerar índice de capas, lista pública, cantores e relatórios.',
        '3. Gerar o PDF compacto e sincronizar os três nomes de PDF; sincronizar dados e manifesto do palco sem mudar seu HTML.',
        '4. Salvar os resultados num commit, publicar GitHub Pages e testar os arquivos online.',
        '5. Não chamar Gradle, build.yml, AndroidManifest.xml, MainActivity.java ou compilação do APK.','',
        'Os arquivos da entrada não são apagados nem publicados no site. A aprovação expira após mudança na main ou no JSON público.']
    return token,head,candidate,errors,'\n'.join(lines)+'\n'

def report(text):
    REPORT.write_text(text,encoding='utf-8')
    summary=os.environ.get('GITHUB_STEP_SUMMARY')
    if summary:
        # GitHub limita tamanho do resumo; relatório completo fica no artefato.
        with open(summary,'a',encoding='utf-8') as f:
            f.write(text[:850000])
            if len(text)>850000: f.write('\nRelatório completo disponível no artefato.\n')
    print('\n'.join(text.splitlines()[:13]))

def make_pdf():
    # Reutiliza fielmente o gerador de PDF compacto já existente no projeto.
    # A entrada é temporariamente um objeto no formato que a rotina original espera.
    code=(ROOT/'.github/workflows/catalogo-pdf.yml').read_text(encoding='utf-8')
    match=re.search(r"^([ \t]*)python3 - <<'PY'\s*\n(.*?)^\1PY\s*$",code,re.M|re.S)
    if not match: raise ValueError('Gerador de PDF existente mudou; revisão necessária antes de publicar.')
    source=textwrap.dedent(match.group(2))
    if 'CATALOGO_KARAOKE_IMPRESSAO.pdf' not in source or 'reportlab' not in source: raise ValueError('Gerador de PDF inesperado.')
    subprocess.run([sys.executable,'-c',source], cwd=ROOT, check=True)
    src=CAT/PDFS[0]
    if not src.is_file() or not src.read_bytes().startswith(b'%PDF'): raise ValueError('PDF de impressão inválido.')
    for name in PDFS[1:]: shutil.copy2(src,CAT/name)

def generate(head,candidate,stage_changes=False):
    # REVISAR executa os mesmos geradores em ambiente temporário, sem enviar nada.
    records=[candidate[k] for k in sorted(candidate)]
    source=CAT/'musicas.json'
    original=source.read_bytes()
    revision=sha(json.dumps(records,ensure_ascii=False,sort_keys=True,separators=(',',':')).encode())[:20]
    try:
        # Os quatro geradores legados exigem {"songs":[...]}; a página e o palco
        # atuais exigem uma lista simples. Adaptamos só dentro do runner.
        write_json(source, {'schemaVersion':1,'catalogRevision':revision,'songs':records})
        if local_covers(): command(sys.executable,'atualizar_capas.py')
        elif not (CAT/'capas.json').is_file(): raise ValueError('Não há capas originais nem índice válido.')
        command(sys.executable,'gerar_relatorios.py')
        command(sys.executable,'gerar_lista_online.py')
        make_pdf()
        # Restaurar o formato real utilizado pelo APK e pelo HTML atual.
        write_json(source,records)
        command(sys.executable,'publicar_interface.py')
        ver=read(CAT/'versao.json') if (CAT/'versao.json').is_file() else {}
        ver.update(catalogRevision=revision,updatedAt=dt.datetime.now(dt.timezone.utc).isoformat(),catalogCount=len(records))
        write_json(CAT/'versao.json',ver)
        write_json(CAT/'bot_estado.json', {'schemaVersion':1,'sourceCommit':head,'catalogRevision':revision,'catalogCount':len(records),'publishedAt':ver['updatedAt']})
        validate_generated(candidate)
    except BaseException:
        source.write_bytes(original)
        raise
    if not stage_changes:
        print(f'Prévia final validada: {len(records)} músicas; nenhum commit adicional nesta etapa.')
        return
    # Estágio explícito: nunca usar git add . e nunca alterar arquivos Android.
    stage=[str(source.relative_to(ROOT)),*[f'catalogo/{n}' for n in GENERATED],
           'interface/manifest.json','interface/assets/musicas.json','interface/assets/CATALOGO_KARAOKE_OFICIAL.pdf']
    manifest=read(ROOT/'interface/manifest.json')
    stage.append(f"interface/releases/{manifest['sha256']}.html")
    stage.extend(str(p.relative_to(ROOT)) for p in sorted((CAT/'capas').glob('vsk-*')) if p.is_file())
    command('git','add','-f','--',*stage)
    # O publisher existente não modifica o palco; qualquer mudança inesperada aborta.
    staged=command('git','diff','--cached','--name-only',capture=True).splitlines()
    if set(staged)-set(stage): raise ValueError('Arquivo inesperado no estágio: '+str(set(staged)-set(stage)))
    if command('git','diff','--name-only',capture=True): raise ValueError('Mudança inesperada não incluída no estágio.')
    with Path(os.environ.get('GITHUB_STEP_SUMMARY','resultado-bot.md')).open('a',encoding='utf-8') as f:
        f.write(f'\n## Geração concluída\n{len(records)} músicas validadas. PDF, dados da TV e catálogo sincronizados.\n')
    print(f'Geração validada: {len(records)} músicas; nenhuma compilação.')

def review():
    key,head,candidate,errors,text=audit()
    if errors:
        report(text)
        raise ValueError('Revisão bloqueada. Veja os impedimentos no relatório; nenhum código liberado.')
    try:
        generate(head,candidate,stage_changes=False)
        # Caso a main pública tenha mudado enquanto os geradores rodavam, a
        # revisão deve ser repetida, não liberar um código potencialmente antigo.
        if os.environ.get('GITHUB_ACTIONS')=='true':
            live_head=command('gh','api',f"repos/{os.environ['GITHUB_REPOSITORY']}/commits/main",'--jq','.sha',capture=True)
            if live_head!=head: raise ValueError('A main mudou durante a revisão; execute REVISAR novamente.')
            fresh_key=sha((head+'\n'+sha(get_public('catalogo/musicas.json'))).encode())[:20].upper()
            if fresh_key!=key: raise ValueError('O catálogo online mudou durante a revisão; execute REVISAR novamente.')
    except Exception as exc:
        text=text.replace('EM CONFERÊNCIA — testando geração antes de autorizar a publicação.','BLOQUEADO — erro em uma etapa de geração.')
        text+='\n## Etapa que falhou\n'+md(str(exc))+'\n'
        report(text)
        raise
    text=text.replace('Código de aprovação: disponível somente após a geração passar.',f'Código de aprovação: `{key}`')
    text=text.replace('EM CONFERÊNCIA — testando geração antes de autorizar a publicação.','PASSOU — PRÓXIMA ETAPA: PUBLICAR. Actions de preparo concluídas no GitHub; a publicação do site pelo BOT aguarda aprovação.')
    etapas=Path('etapas-actions.md')
    if etapas.is_file(): text+='\n'+etapas.read_text(encoding='utf-8')+'\n'
    text+='\n## Etapas verificadas com sucesso\n- Índice de capas.\n- Relatórios e listas de músicas e cantores.\n- PDF e seus três nomes.\n- Dados, manifesto e integridade do palco/TV.\n- Todos os códigos do candidato no TXT e no PDF.\n- Nenhum APK compilado.\n\n**Ação:** abra Run workflow, escolha PUBLICAR e cole o código exibido no início do relatório.\n'
    report(text)

def publish(token):
    if not token.strip(): raise ValueError('Informe o código liberado por REVISAR.')
    key,head,candidate,errors,text=audit()
    if errors:
        report(text)
        raise ValueError('Revisão bloqueada; nenhuma publicação efetuada.')
    if key!=token.strip().upper():
        report(text.replace('EM CONFERÊNCIA — testando geração antes de autorizar a publicação.','BLOQUEADO — código desatualizado ou incorreto.'))
        raise ValueError('Código de aprovação não corresponde à revisão atual. Rode REVISAR novamente.')
    report(text.replace('EM CONFERÊNCIA — testando geração antes de autorizar a publicação.','APROVAÇÃO RECEBIDA — executando as etapas em sequência.'))
    generate(head,candidate,stage_changes=True)

def validate_generated(candidate):
    if songs_from(read(CAT/'musicas.json'),'canônico')!=candidate: raise ValueError('Catálogo canônico divergente.')
    if (ROOT/'interface/assets/musicas.json').read_bytes()!=(CAT/'musicas.json').read_bytes(): raise ValueError('Cópia da TV divergente.')
    manifest=read(ROOT/'interface/manifest.json')
    if manifest.get('catalogCount')!=len(candidate): raise ValueError('Contagem do manifesto divergente.')
    palco=(ROOT/'interface/palco.html').read_bytes()
    if manifest.get('sha256')!=sha(palco) or manifest.get('size')!=len(palco): raise ValueError('Integridade do palco divergente.')
    codes={m.group(1) for l in (CAT/'lista.txt').read_text(encoding='utf-8').splitlines() if (m:=re.match(r'^\s*(\d{4})\s*-',l))}
    if codes!=set(candidate): raise ValueError('Lista derivada não contém todos os códigos.')
    index=read(CAT/'capas.json')
    for entry in index.get('artists',[])+index.get('byCode',[]):
        n=entry.get('file')
        if not isinstance(n,str) or Path(n).name!=n or not (CAT/'capas'/n).is_file(): raise ValueError('Índice referencia capa ausente: '+str(n))
    for n in PDFS:
        if (CAT/n).read_bytes()!=(CAT/PDFS[0]).read_bytes(): raise ValueError('PDFs divergentes.')
    if (ROOT/'interface/assets/CATALOGO_KARAOKE_OFICIAL.pdf').read_bytes()!=(CAT/PDFS[0]).read_bytes(): raise ValueError('PDF da TV divergente.')
    from pypdf import PdfReader
    pages=PdfReader(CAT/PDFS[0]).pages
    text='\n'.join(p.extract_text() or '' for p in pages)
    missing=set(candidate)-set(re.findall(r'(?<!\d)\d{4}(?!\d)',text))
    if missing: raise ValueError('PDF não contém todos os códigos: '+', '.join(sorted(missing)[:20]))

def verify():
    checks=['catalogo/musicas.json','catalogo/capas.json','catalogo/CATALOGO_KARAOKE_IMPRESSAO.pdf',
            'interface/assets/musicas.json','interface/assets/CATALOGO_KARAOKE_OFICIAL.pdf','interface/manifest.json','catalogo/index.html']
    for attempt in range(8):
        bad=[]
        for path in checks:
            try:
                if sha(get_public(path))!=sha((ROOT/path).read_bytes()): bad.append(path+' (conteúdo diferente)')
            except Exception as exc: bad.append(path+' ('+str(exc)+')')
        if not bad:
            result='## Publicação verificada\nTodos os arquivos principais conferidos online. '+PUBLIC+'catalogo/\n'
            print(result)
            if os.environ.get('GITHUB_STEP_SUMMARY'):
                with open(os.environ['GITHUB_STEP_SUMMARY'],'a',encoding='utf-8') as f:f.write(result)
            return
        if attempt<7: time.sleep(15)
    raise ValueError('O deploy foi solicitado, mas a verificação pública não confirmou estes arquivos: '+', '.join(bad))

def main():
    p=argparse.ArgumentParser(); p.add_argument('mode',choices=['review','publish','verify']); p.add_argument('--approval',default='')
    args=p.parse_args()
    if args.mode=='verify': verify(); return
    if args.mode=='review':
        review(); return
    publish(args.approval)

if __name__=='__main__':
    try: main()
    except Exception as exc:
        msg=f'ERRO: {exc}'
        print(msg,file=sys.stderr)
        if os.environ.get('GITHUB_STEP_SUMMARY'):
            with open(os.environ['GITHUB_STEP_SUMMARY'],'a',encoding='utf-8') as f:f.write('\n**'+md(msg)+'**\n')
        if not REPORT.exists(): REPORT.write_text(msg+'\n',encoding='utf-8')
        sys.exit(1)
