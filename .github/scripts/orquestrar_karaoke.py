#!/usr/bin/env python3
"""Orquestrador de Actions reais: prepara, aguarda e só então libera a revisão."""
import argparse
import json
import os
from pathlib import Path, PurePosixPath
import subprocess
import sys
import time
import uuid
import zipfile
import xml.etree.ElementTree as ET

import bot_karaoke as bot

ETAPAS = (
    ('aplicar-correcoes-android-tv.yml', 'Conferir correções Android TV (sem compilar)', {}),
    ('importar-capas.yml', 'Importar capas da Release', {'tag': 'capas-iniciais'}),
    ('catalogo-capas.yml', 'Atualizar índice de capas', {}),
    ('catalogo-musicas.yml', 'Atualizar listas online, capas e relatórios', {}),
    ('catalogo-pdf.yml', 'Gerar catálogo PDF para impressão', {}),
    ('publicar-interface.yml', 'Publicar dados e manifesto do palco no repositório', {}),
    ('publicar-catalogo-interativo.yml', 'Preparar catálogo interativo sem publicar na internet', {'apenas_preparar': 'true'}),
)
LOG = Path('etapas-actions.md')

def cmd(*args, capture=False):
    return bot.command(*args,capture=capture)

def api(endpoint, *args):
    raw = cmd('gh','api',endpoint,*args,capture=True)
    return json.loads(raw) if raw else {}

def repo():
    return os.environ['GITHUB_REPOSITORY']

def log(msg):
    print(msg,flush=True)
    with LOG.open('a',encoding='utf-8') as f:
        f.write(msg+'\n')
    path=os.environ.get('GITHUB_STEP_SUMMARY')
    if path:
        with open(path,'a',encoding='utf-8') as f:
            f.write(msg+'\n')

def wait_idle(limit=300):
    """Não começa outra geração enquanto um workflow de catálogo está escrevendo."""
    start=time.monotonic()
    while True:
        busy=[]
        for name,_,_ in ETAPAS:
            ep=f'repos/{repo()}/actions/workflows/{name}'
            wf=api(ep)
            if wf.get('state')!='active':
                raise RuntimeError(f'{name} não está ativo. Nenhuma automação foi desativada pelo BOT.')
            for run in api(ep+'/runs?branch=main&per_page=50').get('workflow_runs',[]):
                if run.get('status')!='completed':
                    busy.append(f'{name} #{run["run_number"]}')
        if not busy: return
        if time.monotonic()-start>limit:
            raise RuntimeError('Outras Actions ainda ativas: '+', '.join(busy))
        print('Aguardando execuções anteriores: '+', '.join(busy),flush=True)
        time.sleep(15)

def dispatch(name, label, fields, number):
    """Dispara a Action nomeada, identifica exclusivamente esta execução e aguarda."""
    if name not in {x[0] for x in ETAPAS}:
        raise RuntimeError('Action não autorizada: '+name)
    marker=f'{os.environ["GITHUB_RUN_ID"]}-{os.environ.get("GITHUB_RUN_ATTEMPT","1")}-{number}-{uuid.uuid4().hex[:8]}'
    expected=f'BOT ETAPA {marker}'
    ep=f'repos/{repo()}/actions/workflows/{name}'
    args=['-X','POST','-f','ref=main','-f',f'inputs[bot_ref]={marker}']
    for key,value in fields.items(): args+=['-F' if key=='apenas_preparar' else '-f',f'inputs[{key}]={value}']
    log(f'- ⏳ {label} — disparando {name}')
    # Sem reenvio: se a resposta falhar, parar em vez de criar execução duplicada.
    response=api(ep+'/dispatches',*args)
    run_id=response.get('workflow_run_id') or response.get('run_id')
    start=time.monotonic()
    while not run_id:
        runs=api(ep+'/runs?branch=main&event=workflow_dispatch&per_page=50').get('workflow_runs',[])
        matches=[r for r in runs if r.get('display_title')==expected]
        if len(matches)>1:
            raise RuntimeError(f'Mais de uma execução com o mesmo identificador de {name}.')
        if matches: run_id=matches[0]['id']; break
        if time.monotonic()-start>120:
            raise RuntimeError(f'{name}: execução solicitada, mas não apareceu em Actions. Confira manualmente.')
        time.sleep(5)
    run_ep=f'repos/{repo()}/actions/runs/{run_id}'
    logged=False
    while True:
        run=api(run_ep)
        if run.get('display_title')!=expected:
            raise RuntimeError(f'{name}: identificador inesperado da execução {run_id}.')
        url=run.get('html_url',f'https://github.com/{repo()}/actions/runs/{run_id}')
        if not logged:
            log(f'  - [Acompanhar execução #{run.get("run_number",run_id)}]({url})')
            logged=True
        if run.get('status')=='completed':
            if run.get('conclusion')!='success':
                log(f'- ❌ {label}: **{run.get("conclusion")}**. O BOT parou.')
                raise RuntimeError(f'{name} falhou: {url}')
            jobs=api(run_ep+'/jobs?per_page=100').get('jobs',[])
            if not any(j.get('conclusion')=='success' for j in jobs):
                raise RuntimeError(f'{name}: nenhum job executado com sucesso.')
            log(f'- ✅ {label} — concluído com sucesso.')
            return
        if time.monotonic()-start>1200:
            raise RuntimeError(f'{name}: tempo de espera excedido; confira {url}.')
        time.sleep(10)

def preparar():
    LOG.write_text('## Actions executadas antes da revisão\n\n',encoding='utf-8')
    wait_idle()
    for number,(name,label,fields) in enumerate(ETAPAS,1):
        dispatch(name,label,fields,number)
        # Pode existir uma Action automática iniciada externamente; esperar.
        wait_idle()
    log('\n**PASSOU — PRÓXIMA ETAPA: REVISAR.** Todas as sete Actions concluíram; Build APK não foi chamado.')
    cmd('git','fetch','origin','main')
    cmd('git','reset','--hard','origin/main')

def publicar_site():
    wait_idle()
    head=cmd('git','rev-parse','HEAD',capture=True)
    live=api(f'repos/{repo()}/commits/main').get('sha')
    if head!=live:
        raise RuntimeError('main mudou após a aprovação. Não será publicado conteúdo diferente do aprovado.')
    dispatch('publicar-catalogo-interativo.yml','Publicar catálogo interativo aprovado',
             {'apenas_preparar':'false','commit_esperado':head},8)

def legado(what):
    """Compatibilidade: geradores antigos exigem objeto songs; manter o JSON real."""
    source=bot.CAT/'musicas.json'
    original=source.read_bytes()
    data=bot.read(source)
    rows=bot.songs_from(data,'catalogo/musicas.json')
    try:
        if isinstance(data,list):
            bot.write_json(source,{'schemaVersion':1,'songs':list(rows.values())})
        bot.command(sys.executable,'atualizar_capas.py')
        if what=='listas':
            bot.command(sys.executable,'gerar_relatorios.py')
            bot.command(sys.executable,'gerar_lista_online.py')
    finally:
        source.write_bytes(original)
    print(f'{what}: geradores concluídos; {len(rows)} músicas; JSON original preservado.')

def importar():
    """A importação inicial pode ser repetida sem sobrescrever capas existentes."""
    dest=Path('catalogo/capas')
    dest.mkdir(parents=True,exist_ok=True)
    total=0; new=0; identical=0; conflicts=[]; size=0
    with zipfile.ZipFile(os.environ['ZIP_FILE']) as z:
        for info in z.infolist():
            if info.is_dir(): continue
            parts=PurePosixPath(info.filename).parts
            if not parts or '..' in parts or PurePosixPath(info.filename).is_absolute() or '\\' in info.filename:
                raise ValueError('Caminho inseguro no ZIP.')
            idx=[i for i,p in enumerate(parts[:-1]) if p.lower() in ('capas','covers')]
            if not idx or PurePosixPath(parts[-1]).suffix.lower() not in ('.jpg','.jpeg','.png','.webp','.gif'): continue
            if info.file_size>20*1024*1024: raise ValueError('Imagem acima de 20 MB.')
            total+=1; size+=info.file_size
            if size>1024*1024*1024: raise ValueError('Limite de 1 GB excedido.')
            target=dest.joinpath(*parts[idx[-1]+1:])
            content=z.read(info)
            if target.exists():
                if target.read_bytes()==content: identical+=1
                else: conflicts.append(str(target))
                continue
            target.parent.mkdir(parents=True,exist_ok=True)
            target.write_bytes(content)
            new+=1
    if not total: raise ValueError('ZIP não contém imagens em Capas/Covers.')
    if conflicts and not os.environ.get('BOT_REF'):
        raise ValueError('Conflito de nomes: '+', '.join(conflicts[:20]))
    if conflicts:
        print('::warning::Capas existentes diferentes da Release inicial foram preservadas: '+str(len(conflicts)))
        for p in conflicts[:30]: print(p)
    print(f'{total} imagens encontradas; {new} novas; {identical} já presentes; {len(conflicts)} existentes preservadas.')

def android():
    """A Action histórica é executada em modo de conferência pelo BOT.
    O APK atual e seus fontes não são sobrescritos por um patch antigo."""
    java=Path('MainActivity.java').read_text(encoding='utf-8')
    manifest=ET.parse('AndroidManifest.xml').getroot()
    ns='{http://schemas.android.com/apk/res/android}'
    launcher=any(e.get(ns+'name')=='android.intent.category.LEANBACK_LAUNCHER' for e in manifest.iter('category'))
    # As mesmas condições nativas utilizadas pelo Build APK, sem chamar o build.
    if 'class UsbMediaProvider' in java and launcher and Path('.github/scripts/karaoke_tv_banner.png').is_file():
        print('Correção Android TV conferida: USB nativo, Leanback e imagem do banner presentes. Patch antigo não reaplicado, APK não compilado.')
        return
    # Não modificar a versão que funciona em produção. O patch real roda apenas no checkout descartável.
    cmd(sys.executable,'.github/scripts/aplicar_correcao_tv.py')
    diff=cmd('git','diff','--name-only',capture=True)
    print('Patch histórico validado em checkout temporário; não salvo:',diff or 'sem diferenças')
    print('::warning::Se a correção nativa for necessária, execute manualmente a Action correspondente; não se aplica à atualização online do catálogo.')

def main():
    p=argparse.ArgumentParser()
    p.add_argument('modo',choices=['preparar','publicar_site','listas','capas','importar','android'])
    mode=p.parse_args().modo
    if mode in ('listas','capas'): legado(mode)
    else: globals()[mode]()
if __name__=='__main__':
    try: main()
    except Exception as exc:
        print(f'::error::{exc}',file=sys.stderr)
        if LOG.exists(): log(f'\n**BLOQUEADO:** {exc}')
        sys.exit(1)
