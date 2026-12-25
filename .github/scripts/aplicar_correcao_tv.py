#!/usr/bin/env python3
from pathlib import Path
import re, shutil
def locate(name, preferred):
    p=Path(preferred)
    if p.is_file(): return p
    found=[x for x in Path('.').rglob(name) if not any(t in x.parts for t in ('.git','build','.gradle'))]
    if len(found)!=1: raise SystemExit(f'ERRO: {name}: esperava 1 arquivo, encontrei {len(found)}. Nenhuma alteração aplicada.')
    return found[0]
java=locate('MainActivity.java','MainActivity.java')
manifest=locate('AndroidManifest.xml','AndroidManifest.xml')
src=java.read_text(encoding='utf-8')
for imp in ['import android.app.Dialog;','import android.view.Gravity;','import android.widget.VideoView;']:
    if imp not in src:
        m=re.search(r'(?m)^package\s+[^;]+;\s*',src)
        if not m: raise SystemExit('ERRO: package Java não encontrado.')
        src=src[:m.end()]+'\n'+imp+src[m.end():]
if 'nativeIntroDialog' not in src:
    anchor='private WebView webView;'
    if anchor not in src: raise SystemExit('ERRO: campo WebView não encontrado.')
    src=src.replace(anchor,anchor+'\n    private Dialog nativeIntroDialog;\n    private final AtomicBoolean nativeIntroStarted = new AtomicBoolean(false);',1)
if 'private void playIntroNative(' not in src:
    method = r'''
    private void playIntroNative(String uriString) {
        if (uriString == null || uriString.isEmpty() || isFinishing()) return;
        runOnUiThread(() -> {
            try {
                if (nativeIntroDialog != null && nativeIntroDialog.isShowing()) return;
                VideoView player = new VideoView(MainActivity.this);
                player.setBackgroundColor(android.graphics.Color.BLACK);
                Dialog dialog = new Dialog(MainActivity.this, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
                dialog.setContentView(player);
                dialog.setCancelable(false);
                dialog.setOnDismissListener(d -> { nativeIntroDialog = null; nativeIntroStarted.set(false); });
                nativeIntroDialog = dialog;
                player.setVideoURI(Uri.parse(uriString));
                player.setOnPreparedListener(mp -> { mp.setLooping(false); player.start(); });
                player.setOnCompletionListener(mp -> { if (dialog.isShowing()) dialog.dismiss(); });
                player.setOnErrorListener((mp, what, extra) -> {
                    if (dialog.isShowing()) dialog.dismiss();
                    Toast.makeText(MainActivity.this, "Falha na intro. Prefira MP4 H.264/AAC.", Toast.LENGTH_LONG).show();
                    return true;
                });
                dialog.show();
                if (dialog.getWindow() != null) dialog.getWindow().setLayout(-1, -1);
            } catch (Exception e) {
                nativeIntroStarted.set(false);
                Toast.makeText(this, "Falha ao abrir a introdução.", Toast.LENGTH_LONG).show();
            }
        });
    }

'''
    marker='private void openFolderPicker()'
    if marker not in src: raise SystemExit('ERRO: método openFolderPicker não encontrado.')
    src=src.replace(marker,method+'    '+marker,1)
if 'playIntroNative(introUri)' not in src:
    # Insert call immediately after introUri is obtained; keep existing JS callback.
    needle='final String introUri = f.getUri().toString();'
    if needle not in src: raise SystemExit('ERRO: detecção do vídeo intro não encontrada.')
    src=src.replace(needle,needle+'\n                    if (name.equalsIgnoreCase("intro.mp4") && nativeIntroStarted.compareAndSet(false, true)) playIntroNative(introUri);',1)
    src=src.replace('runOnUiThread(() -> { if (webView != null) webView.evaluateJavascript("if(window.onIntroFoundDuringScan)',
                  'if (!name.equalsIgnoreCase("intro.mp4")) runOnUiThread(() -> { if (webView != null) webView.evaluateJavascript("if(window.onIntroFoundDuringScan)',1)
if 'nativeIntroDialog.dismiss()' not in src:
    needle='if (exitDialog != null) { exitDialog.dismiss(); exitDialog = null; }'
    if needle not in src: raise SystemExit('ERRO: onDestroy não reconhecido.')
    src=src.replace(needle,needle+'\n        if (nativeIntroDialog != null) { nativeIntroDialog.dismiss(); nativeIntroDialog = null; }',1)
java.write_text(src,encoding='utf-8')

xml=manifest.read_text(encoding='utf-8')
m=re.search(r'<application\b[^>]*>',xml,re.S)
if not m: raise SystemExit('ERRO: tag application não encontrada.')
tag=m.group(0)
if 'android:banner=' not in tag:
    xml=xml[:m.start()]+tag[:-1]+' android:banner="@drawable/karaoke_tv_banner">'+xml[m.end():]
features=[]
if 'android.software.leanback' not in xml: features.append('<uses-feature android:name="android.software.leanback" android:required="false" />')
if 'android.hardware.touchscreen' not in xml: features.append('<uses-feature android:name="android.hardware.touchscreen" android:required="false" />')
if features:
    m=re.search(r'<application\b',xml)
    xml=xml[:m.start()]+'\n    '+'\n    '.join(features)+'\n'+xml[m.start():]
if 'android.intent.category.LEANBACK_LAUNCHER' not in xml:
    pat=r'(<intent-filter\b[^>]*>(?:(?!</intent-filter>).)*?<category\s+android:name="android\.intent\.category\.LAUNCHER"\s*/>(?:(?!</intent-filter>).)*?</intent-filter>)'
    mm=re.search(pat,xml,re.S)
    if mm:
        b=mm.group(1).replace('</intent-filter>','<category android:name="android.intent.category.LEANBACK_LAUNCHER" />\n        </intent-filter>')
        xml=xml[:mm.start()]+b+xml[mm.end():]
    else: print('AVISO: filtro LAUNCHER não localizado; banner registrado, mas valide categoria Leanback.')
manifest.write_text(xml,encoding='utf-8')
candidates=[manifest.parent/'src/main/res/drawable-nodpi',manifest.parent/'src/main/res/drawable',manifest.parent/'res/drawable-nodpi',manifest.parent/'res/drawable']
res=next((p for p in candidates if p.parent.exists()),manifest.parent/'res/drawable-nodpi')
res.mkdir(parents=True,exist_ok=True)
shutil.copy2('.github/scripts/karaoke_tv_banner.png',res/'karaoke_tv_banner.png')
print('Correção aplicada:',java,manifest,res/'karaoke_tv_banner.png')
