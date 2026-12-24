package br.com.ursoplayer.karaoke;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Build;
import android.text.InputType;
import android.widget.EditText;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.security.KeyStore;
import java.security.MessageDigest;
import android.os.Handler;
import android.os.Looper;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import android.app.UiModeManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.pdf.PdfDocument;
import android.net.Uri;
import android.os.Bundle;
import android.util.Base64;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.WebResourceRequest;
import android.util.AtomicFile;
import android.widget.Toast;
import java.io.File;
import java.io.FileOutputStream;
import java.net.URL;
import javax.net.ssl.HttpsURLConnection;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import androidx.documentfile.provider.DocumentFile;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

public class MainActivity extends Activity {
    private static final int REQ_FOLDER = 1001;
    private WebView webView;
    private volatile Uri rootTreeUri;
    private final ExecutorService remotePool = Executors.newFixedThreadPool(4);
    private final AtomicBoolean scanning = new AtomicBoolean(false);
    private static final String PUBLIC_BASE = "https://raw.githubusercontent.com/jbonifacio13jb-commits/Karaoke-das-cores/main/catalogo/";
    private static final int JSON_LIMIT = 8 * 1024 * 1024;
    private static final int COVER_LIMIT = 2 * 1024 * 1024;
    private boolean rockDoidoActive = false;
    private boolean initialLoaded = false;
    private boolean interfaceInjected = false;
    private boolean interfaceReady = false;
    private boolean recoveryShown = false;
    private boolean directFallback = false;
    private String bootHash = "";
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final AtomicBoolean uiChecking = new AtomicBoolean(false);
    private static final String UI_BASE = "https://raw.githubusercontent.com/jbonifacio13jb-commits/Karaoke-das-cores/main/interface/";
    private static final String BOOT_URL = "file:///android_asset/index.html";
    private static final int UI_LIMIT = 300 * 1024;
    private static final String REPORT_DIR = "Catálogo Atualizados";
    private AlertDialog exitDialog;
    private volatile boolean foreground = false;
    private static final String TOKEN_KEY = "vsk-github-catalog-token";
    private static final String GITHUB_API = "https://api.github.com/repos/jbonifacio13jb-commits/Karaoke-das-cores";
    private static final String CATALOG_ENDPOINT = "/contents/catalogo/musicas.json";
    private final ExecutorService publishPool = Executors.newSingleThreadExecutor();

    @Override protected void onResume() { super.onResume(); foreground = true; }
    @Override protected void onPause() { foreground = false; super.onPause(); }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        hideSystemUI();

        webView = new WebView(this);
        setContentView(webView);

        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        // Os assets internos e content:// da pasta selecionada continuam acessíveis.
        // Arquivos file:// arbitrários e acesso universal por scripts ficam bloqueados.
        ws.setAllowFileAccess(false);
        ws.setAllowFileAccessFromFileURLs(false);
        ws.setAllowUniversalAccessFromFileURLs(false);
        ws.setAllowContentAccess(true);
        ws.setMediaPlaybackRequiresUserGesture(false);
        ws.setCacheMode(WebSettings.LOAD_DEFAULT);

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public Bitmap getDefaultVideoPoster() {
                return Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
            }
        });

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                // Não permite abrir páginas externas dentro do WebView com a ponte Android.
                return true;
            }
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return true;
            }
            @Override
            public void onPageFinished(WebView view, String url) {
                if (BOOT_URL.equals(url) && !interfaceInjected) injectInterface();
            }
        });
        webView.addJavascriptInterface(new HostBridge(), "AndroidHost");
        prepareInterfaceBoot();
        webView.loadUrl(BOOT_URL);
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        remotePool.shutdownNow();
        publishPool.shutdownNow();
        if (exitDialog != null) { exitDialog.dismiss(); exitDialog = null; }
        if (webView != null) { webView.onPause(); webView.stopLoading(); webView.destroy(); webView = null; }
        super.onDestroy();
    }

    private void openFolderPicker() {
        runOnUiThread(() -> {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            try { startActivityForResult(intent, REQ_FOLDER); }
            catch (Exception e) {
                Toast.makeText(this, "Seletor de pastas indisponível.", Toast.LENGTH_LONG).show();
            }
        });
    }

    private void finishKaraoke() {
        if (isFinishing()) return;
        if (webView != null) {
            webView.evaluateJavascript("if(window.vskPrepareExit) window.vskPrepareExit();", null);
            webView.onPause();
            webView.stopLoading();
        }
        // Encerra o modo fixado, se estiver ativo, e volta à tela inicial.
        try { stopLockTask(); } catch (Exception ignored) {}
        try {
            Intent home = new Intent(Intent.ACTION_MAIN);
            home.addCategory(Intent.CATEGORY_HOME);
            home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(home);
        } catch (Exception ignored) {}
        finishAndRemoveTask();
    }
    private void confirmExitKaraoke() {
        if (isFinishing() || (exitDialog != null && exitDialog.isShowing())) return;
        exitDialog = new AlertDialog.Builder(this)
            .setTitle("Sair do Karaokê?")
            .setMessage("A reprodução será encerrada.")
            .setNegativeButton("Continuar", null)
            .setPositiveButton("Sair", (dialog, which) -> finishKaraoke())
            .create();
        exitDialog.setOnDismissListener(d -> { exitDialog = null; if (!isFinishing()) hideSystemUI(); });
        exitDialog.show();
    }

    private void hideSystemUI() {
        getWindow().getDecorView().setSystemUiVisibility(
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            | View.SYSTEM_UI_FLAG_FULLSCREEN
            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
        );
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemUI();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getKeyCode() == KeyEvent.KEYCODE_BACK) {
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() > 0 &&
                (event.isLongPress() || event.getEventTime() - event.getDownTime() >= 2000)) {
                if (!recoveryShown) { recoveryShown = true; showInterfaceRestore(); }
                return true;
            }
            if (event.getAction() == KeyEvent.ACTION_UP && recoveryShown) { recoveryShown = false; return true; }
        }
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            int kc = event.getKeyCode();
            if (kc == KeyEvent.KEYCODE_MEDIA_NEXT) {
                webView.evaluateJavascript("if(typeof vskSkip==='function') vskSkip();", null);
                return true;
            }
            if (kc == KeyEvent.KEYCODE_MEDIA_STOP) {
                webView.evaluateJavascript("if(typeof vskStop==='function') vskStop();", null);
                return true;
            }
            if (kc == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
                webView.evaluateJavascript(
                    "if(typeof state!=='undefined' && state.songActive && typeof video!=='undefined' && video.style.display==='block'){ if(video.paused) video.play(); else video.pause(); } else if(typeof vskStart==='function'){ vskStart(); }",
                    null
                );
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_FOLDER && resultCode == RESULT_OK && data != null && data.getData() != null) {
            rootTreeUri = data.getData();
            final int takeFlags = data.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            try { getContentResolver().takePersistableUriPermission(rootTreeUri, takeFlags); } catch (Exception ignored) {}
            getSharedPreferences("karaoke_prefs", MODE_PRIVATE).edit().putString("tree_uri", rootTreeUri.toString()).apply();
            scanFolderAsync(false);
        }
    }

    private void scanFolderAsync(final boolean silent) {
        final Uri selected = rootTreeUri;
        if (selected == null) { if (!silent) openFolderPicker(); return; }
        if (!scanning.compareAndSet(false, true)) return;
        if (!silent) {
            runOnUiThread(() -> { if (webView != null) webView.evaluateJavascript("if(window.onFolderScanStarted) window.onFolderScanStarted();", null); });
        }
        new Thread(() -> {
            try {
                DocumentFile root = DocumentFile.fromTreeUri(this, selected);
                if (root == null || !root.exists() || !root.canRead()) throw new IllegalStateException("Unidade indisponível");
                JSONArray arr = new JSONArray();
                traverse(root, root.getName() != null ? root.getName() : "KARAOKE", arr, silent);
                if (!selected.equals(rootTreeUri)) return;
                final String json = arr.toString();
                runOnUiThread(() -> {
                    if (webView != null) webView.evaluateJavascript("window.onNativeFolderLoaded(" + json + ", " + silent + ");", null);
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    if (!silent && webView != null) webView.evaluateJavascript("if(window.onNativeFolderLoadFailed) window.onNativeFolderLoadFailed();", null);
                    if (!silent) {
                        Toast.makeText(this, "Pasta indisponível. Conecte a unidade e escolha a pasta novamente.", Toast.LENGTH_LONG).show();
                        openFolderPicker();
                    }
                });
            } finally { scanning.set(false); }
        }, "vsk-folder-scan").start();
    }

    private void traverse(DocumentFile dir, String path, JSONArray out, boolean silent) throws Exception {
        for (DocumentFile f : dir.listFiles()) {
            String name = f.getName();
            if (name == null) continue;
            String curPath = path + "/" + name;
            if (f.isDirectory()) {
                if (isReportDirectory(name)) continue;
                traverse(f, curPath, out, silent);
            } else {
                JSONObject o = new JSONObject();
                o.put("name", name);
                o.put("path", curPath);
                o.put("uri", f.getUri().toString());
                out.put(o);
                if (!silent && (name.equalsIgnoreCase("intro.mp4") || name.toLowerCase().matches("^intro[1-5]\\.mp4$"))) {
                    final String introUri = f.getUri().toString();
                    runOnUiThread(() -> { if (webView != null) webView.evaluateJavascript("if(window.onIntroFoundDuringScan) window.onIntroFoundDuringScan(" + JSONObject.quote(introUri) + ");", null); });
                }
            }
        }
    }

    @Override
    public void onBackPressed() {
        if (webView != null) webView.evaluateJavascript("if(window.vskNativeBack) window.vskNativeBack();", null);
    }

    // Interface remota: somente o repositório fixo, HTTPS, SHA-256 e aprovação nativa.
    // A origem da página permanece o asset index.html, preservando o localStorage antigo.
    private SharedPreferences interfacePrefs() { return getSharedPreferences("vsk_interface_v6", MODE_PRIVATE); }
    private static boolean validHash(String hash) { return hash != null && hash.matches("[a-f0-9]{64}"); }
    private static String sha256(byte[] bytes) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
        StringBuilder hex = new StringBuilder();
        for (byte b : digest) hex.append(String.format(java.util.Locale.ROOT,"%02x",b & 0xff));
        return hex.toString();
    }
    private File interfaceFile(String hash) {
        if (!validHash(hash)) throw new IllegalArgumentException("Hash inválido");
        File dir = new File(getFilesDir(), "vsk-interface"); dir.mkdirs();
        return new File(dir, hash + ".html");
    }
    private byte[] verifiedInterface(String hash) throws Exception {
        byte[] bytes = readCache(interfaceFile(hash), UI_LIMIT);
        if (!hash.equals(sha256(bytes))) throw new IllegalStateException("Arquivo danificado");
        return bytes;
    }
    private byte[] downloadInterface(String relative, int limit) throws Exception {
        if (!("manifest.json".equals(relative) || relative.matches("releases/[a-f0-9]{64}\\.html")))
            throw new IllegalArgumentException("Caminho inválido");
        HttpsURLConnection c = (HttpsURLConnection)new URL(UI_BASE + relative).openConnection();
        c.setConnectTimeout(6000); c.setReadTimeout(10000); c.setInstanceFollowRedirects(false);
        c.setUseCaches(false); c.setRequestProperty("Cache-Control","no-cache");
        try {
            if (c.getResponseCode()!=200) throw new IllegalStateException("HTTP "+c.getResponseCode());
            return readLimited(c.getInputStream(),limit);
        } finally { c.disconnect(); }
    }
    private void rollbackInterface(String badHash) {
        SharedPreferences p = interfacePrefs();
        String previous = p.getString("previous", "");
        if (previous.equals(badHash)) previous = "";
        try { if (!previous.isEmpty()) verifiedInterface(previous); } catch(Exception e) { previous=""; }
        p.edit().putString("active",previous).putString("previous", "")
            .putString("blocked",badHash).remove("trial").remove("attempted").commit();
    }
    private void prepareInterfaceBoot() {
        SharedPreferences p=interfacePrefs();
        bootHash=p.getString("active", "");
        if (!bootHash.isEmpty()) {
            try {
                verifiedInterface(bootHash);
                if (bootHash.equals(p.getString("trial",""))) {
                    if (bootHash.equals(p.getString("attempted",""))) throw new IllegalStateException("Inicialização interrompida");
                    if (!p.edit().putString("attempted",bootHash).commit()) throw new IllegalStateException("Falha ao registrar teste");
                }
            } catch(Exception e) {
                rollbackInterface(bootHash); bootHash=p.getString("active", "");
                Toast.makeText(this,"Interface restaurada automaticamente.",Toast.LENGTH_LONG).show();
            }
        }
    }
    private String secureHtml(byte[] raw) throws Exception {
        String html=new String(raw,StandardCharsets.UTF_8);
        java.util.regex.Matcher head=java.util.regex.Pattern.compile("(?i)<head\\s*>").matcher(html);
        if (!head.find()) throw new IllegalArgumentException("HTML sem cabeçalho");
        // Nenhuma página externa, iframe, script remoto ou objeto pode compartilhar a ponte.
        String csp="<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src 'self' file: content: data: blob: https://raw.githubusercontent.com; media-src 'self' file: content: data: blob:; font-src 'self' file: data:; connect-src https://raw.githubusercontent.com; frame-src 'none'; object-src 'none'; base-uri 'none'; form-action 'none'\">";
        String marker="<script>window.__vskBootErrors=0;window.addEventListener('error',function(e){if(e instanceof ErrorEvent)window.__vskBootErrors++;});</script>";
        return html.substring(0,head.end())+csp+marker+html.substring(head.end());
    }
    private void injectInterface() {
        if (interfaceInjected || webView==null) return;
        interfaceInjected=true;
        try {
            byte[] raw = bootHash.isEmpty() ? readLimited(getAssets().open("interface_bundled.html"), UI_LIMIT) : verifiedInterface(bootHash);
            String html=secureHtml(raw);
            // Escreve apenas bytes previamente validados na origem local original; não navega ao GitHub.
            webView.evaluateJavascript("document.open();document.write("+JSONObject.quote(html)+");document.close();",null);
            final String expected=bootHash;
            ui.postDelayed(() -> { if(!interfaceReady && expected.equals(bootHash)) recoverFailedBoot(); }, 16000);
        } catch(Exception e) { recoverFailedBoot(); }
    }
    private void recoverFailedBoot() {
        if (isFinishing() || interfaceReady) return;
        if (!bootHash.isEmpty()) {
            rollbackInterface(bootHash);
            Toast.makeText(this,"Falha na interface. Restaurando a cópia de segurança.",Toast.LENGTH_LONG).show();
            recreate();
        } else if (!directFallback && webView != null) {
            // Último recurso: abre diretamente a cópia do APK, sem document.write.
            directFallback=true;
            webView.loadUrl("file:///android_asset/interface_bundled.html");
            ui.postDelayed(() -> { if(!interfaceReady) recoverFailedBoot(); },16000);
        } else {
            new AlertDialog.Builder(this).setTitle("Falha ao iniciar a interface")
                .setMessage("A cópia interna não iniciou. Seus vídeos e listas não foram apagados.")
                .setPositiveButton("Tentar novamente", (d,w)->recreate()).setNegativeButton("Sair", (d,w)->finish()).show();
        }
    }
    private void onInterfaceReady() {
        if (interfaceReady || webView==null) return;
        interfaceReady=true;
        SharedPreferences p=interfacePrefs();
        if (bootHash.equals(p.getString("trial","-"))) p.edit().remove("trial").remove("attempted").commit();
        checkInterfaceUpdate(false);
        if (initialLoaded) return;
        initialLoaded=true;
        String savedUri=getSharedPreferences("karaoke_prefs", MODE_PRIVATE).getString("tree_uri",null);
        if (savedUri!=null) try {
            Uri candidate=Uri.parse(savedUri);
            DocumentFile doc=DocumentFile.fromTreeUri(this,candidate);
            if (doc!=null && doc.exists() && doc.canRead()) { rootTreeUri=candidate; scanFolderAsync(false); return; }
        } catch(Exception ignored) {}
        openFolderPicker();
    }
    private void notifyInterface(String message) {
        runOnUiThread(() -> { if(!isFinishing() && !isDestroyed()) Toast.makeText(this,message,Toast.LENGTH_LONG).show(); });
    }
    private void checkInterfaceUpdate(boolean manual) {
        if (!uiChecking.compareAndSet(false,true)) { if(manual) notifyInterface("Já verificando a interface…"); return; }
        if(manual) notifyInterface("Verificando atualização da interface…");
        remotePool.execute(() -> {
            try {
                JSONObject manifest=new JSONObject(new String(downloadInterface("manifest.json",8192),StandardCharsets.UTF_8));
                String hash=manifest.getString("sha256"), version=manifest.getString("version");
                int size=manifest.getInt("size");
                if (manifest.getInt("nativeApi")!=1 || !validHash(hash) || size<=0 || size>UI_LIMIT ||
                    !version.matches("[A-Za-z0-9 ._:+-]{1,80}")) throw new IllegalArgumentException("Manifesto incompatível");
                // O hash é de integridade; a autenticidade depende do repositório HTTPS controlado pelo proprietário.
                if (hash.equals(interfacePrefs().getString("active",""))) { if(manual) notifyInterface("Interface já atualizada."); return; }
                if (hash.equals(interfacePrefs().getString("blocked",""))) { if(manual) notifyInterface("Versão revertida. Publique uma versão corrigida no GitHub."); return; }
                // Não oferece instalar a mesma interface interna.
                if (hash.equals(sha256(readLimited(getAssets().open("interface_bundled.html"),UI_LIMIT)))) {
                    if(manual) notifyInterface("A interface interna já corresponde à publicação."); return;
                }
                byte[] raw=downloadInterface("releases/"+hash+".html",UI_LIMIT);
                if (raw.length!=size || !hash.equals(sha256(raw))) throw new IllegalStateException("Integridade inválida");
                secureHtml(raw); // valida a estrutura mínima antes de gravar.
                saveAtomic(interfaceFile(hash),raw);
                if (!manual) return; // Verificação automática silenciosa: não exibe Toast na inicialização.
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    new AlertDialog.Builder(this).setTitle("Nova interface: "+version)
                        .setMessage("Baixada do seu repositório GitHub. A versão atual será guardada. Instalar na próxima abertura? Nenhum vídeo será alterado.")
                        .setNegativeButton("Agora não",null).setPositiveButton("Instalar",(d,w)->{
                            try {
                                verifiedInterface(hash);
                                SharedPreferences p=interfacePrefs();
                                String active=p.getString("active", "");
                                if(!p.edit().putString("previous",active).putString("active",hash).putString("trial",hash).remove("attempted").commit()) throw new IllegalStateException();
                                notifyInterface("Atualização preparada. Feche e abra o Karaokê.");
                            } catch(Exception e) { notifyInterface("Não foi possível preparar a atualização."); }
                        }).show();
                });
            } catch(Exception e) { if(manual) notifyInterface("Sem atualização válida ou sem conexão. A interface atual foi preservada."); }
            finally { uiChecking.set(false); }
        });
    }
    private void showInterfaceRestore() {
        if(isFinishing() || isDestroyed()) return;
        new AlertDialog.Builder(this).setTitle("Recuperar interface")
            .setMessage("A mudança vale na próxima abertura. Seus vídeos, códigos e relatórios permanecem.")
            .setNegativeButton("Cancelar",null)
            .setNeutralButton("Versão interna", (d,w)->{
                SharedPreferences p=interfacePrefs();
                p.edit().putString("blocked",p.getString("active", "")).putString("active", "").putString("previous", "").remove("trial").remove("attempted").commit();
                notifyInterface("Interface interna preparada. Feche e abra o Karaokê.");
            }).setPositiveButton("Versão anterior",(d,w)->{
                rollbackInterface(interfacePrefs().getString("active", ""));
                notifyInterface("Versão anterior preparada. Feche e abra o Karaokê.");
            }).show();
    }
    private static boolean isReportDirectory(String name) {
        if(name==null) return false;
        String n=java.text.Normalizer.normalize(name,java.text.Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
        return n.equalsIgnoreCase("Catalogo Atualizados") || n.equalsIgnoreCase("Catalogos Atualizados");
    }
    private DocumentFile reportFolder(DocumentFile root, boolean create) {
        if(root==null) return null;
        for(DocumentFile f:root.listFiles()) if(f.isDirectory() && isReportDirectory(f.getName())) return f;
        return create ? root.createDirectory(REPORT_DIR) : null;
    }
    private boolean reportName(String name) {
        return "capas_faltando.txt".equals(name) || "musicas_novas.txt".equals(name) || "historico_atualizacoes.txt".equals(name) || "estado_relatorios.json".equals(name);
    }
    private String readSelectedReport(String name) {
        if(rootTreeUri==null || !(reportName(name) || "catalogo_pendente.json".equals(name))) return "";
        try {
            DocumentFile root=DocumentFile.fromTreeUri(this,rootTreeUri);
            DocumentFile dir="catalogo_pendente.json".equals(name) ? root : reportFolder(root,false);
            DocumentFile f=dir==null?null:dir.findFile(name);
            if(f==null) {
                if("estado_relatorios.json".equals(name)) return reportStateBackup();
                return "";
            }
            String raw=new String(readLimited(getContentResolver().openInputStream(f.getUri()),JSON_LIMIT),StandardCharsets.UTF_8);
            if("estado_relatorios.json".equals(name)) {
                try { new JSONObject(raw); } catch(Exception e) { String backup=reportStateBackup(); return backup.isEmpty()?raw:backup; }
            }
            return raw;
        } catch(Exception e) { return "estado_relatorios.json".equals(name)?reportStateBackup():""; }
    }
    private File reportStateFile() throws Exception {
        return new File(codeMapFile().getParentFile(),codeMapFile().getName()+".reports");
    }
    private String reportStateBackup() {
        try { return new String(readCache(reportStateFile(),JSON_LIMIT),StandardCharsets.UTF_8); } catch(Exception e) { return ""; }
    }
    private boolean writeSelectedReport(String name,String raw) {
        if(rootTreeUri==null || !reportName(name) || raw==null) return false;
        try {
            DocumentFile dir=reportFolder(DocumentFile.fromTreeUri(this,rootTreeUri),true);
            if(dir==null || !dir.canWrite()) return false;
            byte[] data=raw.getBytes(StandardCharsets.UTF_8);
            if(data.length>JSON_LIMIT) return false;
            if("estado_relatorios.json".equals(name)) {
                new JSONObject(raw); saveAtomic(reportStateFile(),data);
            }
            DocumentFile f=dir.findFile(name);
            if(f==null) f=dir.createFile(name.endsWith(".json")?"application/json":"text/plain",name);
            if(f==null || f.isDirectory()) return false;
            try(OutputStream os=getContentResolver().openOutputStream(f.getUri(),"wt")) { if(os==null) return false; os.write(data); os.flush(); }
            return true;
        } catch(Exception e) { return false; }
    }
    private File codeMapFile() throws Exception {
        Uri uri=rootTreeUri; if(uri==null) throw new IllegalStateException();
        File dir=new File(getFilesDir(),"vsk-code-maps");dir.mkdirs();
        return new File(dir,sha256(uri.toString().getBytes(StandardCharsets.UTF_8))+".json");
    }
    private static boolean jsonName(String name) {
        return "musicas.json".equals(name) || "cantores.json".equals(name) ||
               "capas.json".equals(name) || "versao.json".equals(name);
    }
    private static boolean coverName(String name) {
        // Compatível com nomes de capas reais: espaços, acentos e pontuação segura.
        return name != null && name.matches("(?i)[\\p{L}0-9][\\p{L}0-9 _().,&'+!\\-]{0,140}\\.(jpg|jpeg|png|webp)");
    }
    private File cacheFile(String kind, String name) {
        File base = new File("cover".equals(kind) ? getCacheDir() : getFilesDir(), "vsk-public");
        base.mkdirs();
        return new File(base, name);
    }
    private byte[] readLimited(InputStream input, int limit) throws Exception {
        if (input == null) throw new IllegalArgumentException("Arquivo indisponível");
        try (InputStream in = input; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[16384]; int n;
            while ((n = in.read(buf)) != -1) {
                if (out.size() + n > limit) throw new IllegalArgumentException("Arquivo excede limite");
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }
    private byte[] getHttpsAsset(String name, boolean cover) throws Exception {
        HttpsURLConnection conn = (HttpsURLConnection) new URL(PUBLIC_BASE +
            (cover ? "capas/" : "") + (cover ? Uri.encode(name, "-_.!~*'()") : name)).openConnection();
        conn.setConnectTimeout(3000);
        conn.setReadTimeout(3000);
        conn.setUseCaches(false);
        conn.setInstanceFollowRedirects(false);
        conn.setRequestProperty("Cache-Control", "no-cache");
        conn.setRequestProperty("Accept", cover ? "image/*" : "application/json");
        try {
            if (conn.getResponseCode() != 200) throw new IllegalStateException("HTTP " + conn.getResponseCode());
            return readLimited(conn.getInputStream(), cover ? COVER_LIMIT : JSON_LIMIT);
        } finally { conn.disconnect(); }
    }
    private void saveAtomic(File target, byte[] bytes) throws Exception {
        AtomicFile atomic = new AtomicFile(target);
        FileOutputStream out = null;
        try { out = atomic.startWrite(); out.write(bytes); atomic.finishWrite(out); }
        catch (Exception e) { if (out != null) atomic.failWrite(out); throw e; }
    }
    private byte[] readCache(File target, int limit) throws Exception {
        return readLimited(new AtomicFile(target).openRead(), limit);
    }
    private String imageData(String name, byte[] bytes) throws Exception {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0 ||
            bounds.outWidth > 4096 || bounds.outHeight > 4096) throw new IllegalArgumentException("Imagem inválida");
        String mime = bounds.outMimeType;
        if (!"image/jpeg".equals(mime) && !"image/png".equals(mime) && !"image/webp".equals(mime))
            throw new IllegalArgumentException("Formato de capa inválido");
        return "data:" + mime + ";base64," + Base64.encodeToString(bytes, Base64.NO_WRAP);
    }
    private void trimCovers(File dir) {
        File[] items = dir.listFiles(File::isFile);
        if (items == null || items.length <= 80) return;
        Arrays.sort(items, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
        for (int i = 0; i < items.length - 80; i++) items[i].delete();
    }
    private void deliverPublic(String id, String value) {
        runOnUiThread(() -> {
            if (webView != null) webView.evaluateJavascript(
                "if(window.onVskRemoteResult) window.onVskRemoteResult(" +
                JSONObject.quote(id) + "," + JSONObject.quote(value == null ? "" : value) + ");", null);
        });
    }

    // A credencial é opcional, guardada cifrada no Android Keystore e nunca entregue ao JavaScript.
    private SharedPreferences tokenPrefs() { return getSharedPreferences("vsk_online_private", MODE_PRIVATE); }
    private SecretKey tokenKey(boolean create) throws Exception {
        if (Build.VERSION.SDK_INT < 23) throw new IllegalStateException("Android 6+ necessário");
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore"); ks.load(null);
        if (ks.containsAlias(TOKEN_KEY)) return (SecretKey) ks.getKey(TOKEN_KEY, null);
        if (!create) return null;
        KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        g.init(new KeyGenParameterSpec.Builder(TOKEN_KEY, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return g.generateKey();
    }
    private void storeGitHubToken(String token) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, tokenKey(true));
        byte[] encrypted = cipher.doFinal(token.getBytes(StandardCharsets.UTF_8));
        tokenPrefs().edit().putString("iv", Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP))
            .putString("cipher", Base64.encodeToString(encrypted, Base64.NO_WRAP)).commit();
    }
    private String githubToken() {
        try {
            String iv = tokenPrefs().getString("iv", ""), data = tokenPrefs().getString("cipher", "");
            SecretKey key = tokenKey(false);
            if (iv.isEmpty() || data.isEmpty() || key == null) return "";
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, Base64.decode(iv, Base64.DEFAULT)));
            return new String(c.doFinal(Base64.decode(data, Base64.DEFAULT)), StandardCharsets.UTF_8);
        } catch (Exception e) { return ""; }
    }
    private void notifyGitHubConfig() {
        if (webView != null) webView.evaluateJavascript("if(window.onGitHubConfiguredVsk)window.onGitHubConfiguredVsk();", null);
    }
    private void showGitHubSettings() {
        runOnUiThread(() -> {
            if (Build.VERSION.SDK_INT < 23) {
                Toast.makeText(this,"Publicação automática requer Android 6 ou superior.",Toast.LENGTH_LONG).show(); return;
            }
            EditText field = new EditText(this);
            field.setSingleLine(true);
            field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            field.setHint("Token fine-grained do GitHub");
            new AlertDialog.Builder(this).setTitle("Sincronização GitHub")
                .setMessage("Opcional: somente nomes de músicas, artistas, códigos e caminhos relativos serão públicos. Nenhum vídeo será enviado. Use um token limitado a Karaoke-das-cores, Contents: Read and write. O token será guardado apenas neste aparelho.")
                .setView(field).setNegativeButton("Cancelar", null)
                .setNeutralButton("Desativar", (d,w) -> {
                    tokenPrefs().edit().clear().apply(); notifyGitHubConfig();
                })
                .setPositiveButton("Salvar e sincronizar", (d,w) -> {
                    String token = field.getText().toString().trim(); field.setText("");
                    if (!token.startsWith("github_pat_")) {
                        Toast.makeText(this,"Use um token fine-grained (github_pat_...).",Toast.LENGTH_LONG).show(); return;
                    }
                    try { storeGitHubToken(token); notifyGitHubConfig(); }
                    catch (Exception e) { Toast.makeText(this,"Não foi possível guardar a credencial.",Toast.LENGTH_LONG).show(); }
                }).show();
        });
    }
    private JSONObject githubRequest(String path, String method, JSONObject body, String token) throws Exception {
        HttpsURLConnection conn = (HttpsURLConnection) new URL(GITHUB_API + path).openConnection();
        conn.setConnectTimeout(8000); conn.setReadTimeout(10000);
        conn.setInstanceFollowRedirects(false); conn.setUseCaches(false);
        conn.setRequestMethod(method);
        conn.setRequestProperty("Authorization", "Bearer " + token);
        conn.setRequestProperty("Accept", "application/vnd.github+json");
        conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
        conn.setRequestProperty("User-Agent", "Karaoke-das-Cores");
        try {
            if (body != null) {
                byte[] data = body.toString().getBytes(StandardCharsets.UTF_8);
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                conn.setFixedLengthStreamingMode(data.length);
                try(OutputStream os = conn.getOutputStream()) { os.write(data); }
            }
            int status = conn.getResponseCode();
            if (status != 200 && status != 201) throw new IllegalStateException("HTTP " + status);
            return new JSONObject(new String(readLimited(conn.getInputStream(), JSON_LIMIT * 2), StandardCharsets.UTF_8));
        } finally { conn.disconnect(); }
    }
    private JSONObject githubSnapshot(String token) throws Exception {
        JSONObject meta = githubRequest(CATALOG_ENDPOINT + "?ref=main","GET",null,token);
        String sha = meta.getString("sha");
        if (!sha.matches("[a-f0-9]{40}")) throw new IllegalArgumentException("SHA inválido");
        if (!"base64".equals(meta.optString("encoding"))) {
            meta = githubRequest("/git/blobs/" + sha,"GET",null,token);
        }
        byte[] decoded = Base64.decode(meta.getString("content"), Base64.DEFAULT);
        if (decoded.length > JSON_LIMIT) throw new IllegalArgumentException("Catálogo grande");
        JSONObject doc = new JSONObject(new String(decoded, StandardCharsets.UTF_8));
        if (doc.optInt("schemaVersion") != 1 || doc.optJSONArray("songs") == null) throw new IllegalArgumentException("Catálogo inválido");
        return new JSONObject().put("sha",sha).put("doc",doc);
    }


    // Gera o catálogo PDF diretamente da lista atual do APK (mesma fonte da tela).
    private boolean writeCatalogPdf(String raw) {
        if (rootTreeUri == null || raw == null) return false;
        PdfDocument pdf = null;
        try {
            JSONObject data = new JSONObject(raw);
            JSONArray songs = data.optJSONArray("songs");
            if (songs == null || songs.length() == 0 || songs.length() > 20000) return false;
            java.util.ArrayList<JSONObject> rows = new java.util.ArrayList<>();
            for (int i = 0; i < songs.length(); i++) {
                JSONObject s = songs.optJSONObject(i);
                if (s == null) continue;
                String code = s.optString("code", "").trim();
                String title = s.optString("title", "").trim();
                String artist = s.optString("artist", "ARTISTA DESCONHECIDO").trim();
                if (code.isEmpty() || title.isEmpty()) continue;
                rows.add(new JSONObject().put("code", code).put("title", title)
                    .put("artist", artist.isEmpty() ? "ARTISTA DESCONHECIDO" : artist));
            }
            if (rows.isEmpty()) return false;
            java.util.Collections.sort(rows, (a,b) -> {
                try { return Integer.compare(Integer.parseInt(a.optString("code")), Integer.parseInt(b.optString("code"))); }
                catch (Exception e) { return a.optString("code").compareTo(b.optString("code")); }
            });

            final int pageW = 842, pageH = 595;
            final int margin = 24, gap = 18, colW = (pageW - margin * 2 - gap) / 2;
            final int top = 92, rowH = 18, rowsPerColumn = 26;
            final int perPage = rowsPerColumn * 2;
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setColor(android.graphics.Color.BLACK);
            pdf = new PdfDocument();
            int pageCount = (rows.size() + perPage - 1) / perPage;
            for (int pageNo = 0; pageNo < pageCount; pageNo++) {
                PdfDocument.PageInfo info = new PdfDocument.PageInfo.Builder(pageW, pageH, pageNo + 1).create();
                PdfDocument.Page page = pdf.startPage(info);
                Canvas c = page.getCanvas();
                p.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
                p.setTextSize(15f);
                c.drawText("KARAOKÊ DAS CORES  |  CATÁLOGO DE IMPRESSÃO", margin, 28, p);
                p.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
                p.setTextSize(8f);
                c.drawText("Atualizado em " + data.optString("updatedAt", new java.text.SimpleDateFormat("dd/MM/yyyy", new java.util.Locale("pt", "BR")).format(new java.util.Date())), margin, 43, p);
                c.drawText(rows.size() + " músicas • " + pageCount + " páginas", margin, 56, p);
                c.drawText("Página " + (pageNo + 1), pageW - 65, 28, p);

                for (int side = 0; side < 2; side++) {
                    int x = margin + side * (colW + gap);
                    p.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
                    p.setTextSize(7.2f);
                    c.drawText("CÓDIGO", x, 76, p);
                    c.drawText("MÚSICA", x + 38, 76, p);
                    c.drawText("ARTISTA", x + colW - 112, 76, p);
                    p.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
                    p.setTextSize(6.7f);
                    for (int r = 0; r < rowsPerColumn; r++) {
                        int index = pageNo * perPage + side * rowsPerColumn + r;
                        if (index >= rows.size()) break;
                        JSONObject song = rows.get(index);
                        float y = top + r * rowH;
                        c.drawText(song.optString("code"), x, y, p);
                        drawCatalogCell(c, song.optString("title"), x + 38, y, colW - 158, p);
                        drawCatalogCell(c, song.optString("artist"), x + colW - 112, y, 110, p);
                        if (r % 2 == 1) {
                            p.setColor(0xFFE6E6E6);
                            c.drawLine(x, y + 4, x + colW, y + 4, p);
                            p.setColor(android.graphics.Color.BLACK);
                        }
                    }
                }
                pdf.finishPage(page);
            }
            DocumentFile root = DocumentFile.fromTreeUri(this, rootTreeUri);
            DocumentFile dir = reportFolder(root, true);
            if (dir == null || !dir.canWrite()) return false;
            DocumentFile target = dir.findFile("CATALOGO_KARAOKE_IMPRESSAO.pdf");
            if (target == null) target = dir.createFile("application/pdf", "CATALOGO_KARAOKE_IMPRESSAO.pdf");
            if (target == null || target.isDirectory()) return false;
            try (OutputStream out = getContentResolver().openOutputStream(target.getUri(), "wt")) {
                if (out == null) return false;
                pdf.writeTo(out);
                out.flush();
            }
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            if (pdf != null) try { pdf.close(); } catch (Exception ignored) {}
        }
    }

    private static void drawCatalogCell(Canvas canvas, String value, float x, float y, float maxWidth, Paint paint) {
        String text = value == null ? "" : value.replaceAll("\\s+", " ").trim().toUpperCase(java.util.Locale.ROOT);
        if (paint.measureText(text) <= maxWidth) { canvas.drawText(text, x, y, paint); return; }
        while (!text.isEmpty() && paint.measureText(text + "…") > maxWidth) text = text.substring(0, text.length() - 1);
        canvas.drawText(text.isEmpty() ? "" : text + "…", x, y, paint);
    }

    public class HostBridge {
        @JavascriptInterface public void interfaceReady() { runOnUiThread(() -> onInterfaceReady()); }
        @JavascriptInterface public void checkInterfaceUpdate() { MainActivity.this.checkInterfaceUpdate(true); }
        @JavascriptInterface public void restoreInterface() { runOnUiThread(() -> showInterfaceRestore()); }
        @JavascriptInterface public String readReport(String name) { return readSelectedReport(name); }
        @JavascriptInterface public boolean saveReport(String name,String content) { return writeSelectedReport(name,content); }
        @JavascriptInterface public String readCodeMap() {
            try { return new String(readCache(codeMapFile(),JSON_LIMIT),StandardCharsets.UTF_8); } catch(Exception e) { return ""; }
        }
        @JavascriptInterface public boolean saveCatalogPdf(String raw) { return writeCatalogPdf(raw); }

        @JavascriptInterface public boolean saveCodeMap(String raw) {
            try { byte[] data=raw.getBytes(StandardCharsets.UTF_8); if(data.length>JSON_LIMIT)return false; new JSONObject(raw); saveAtomic(codeMapFile(),data); return true; } catch(Exception e) { return false; }
        }
        @JavascriptInterface public void configureGitHub() { showGitHubSettings(); }
        @JavascriptInterface public boolean hasGitHubToken() { return !githubToken().isEmpty(); }
        @JavascriptInterface public String readBundledCatalog(String name) {
            if (!"musicas.json".equals(name) && !"cantores.json".equals(name)) return "";
            try { return new String(readLimited(getAssets().open("catalogo/" + name), JSON_LIMIT), StandardCharsets.UTF_8); }
            catch (Exception e) { return ""; }
        }
        @JavascriptInterface public void refreshFolderSilent() {
            if (foreground && rootTreeUri != null) scanFolderAsync(true);
        }
        @JavascriptInterface public void commitCatalog(String raw, String sha, String id) {
            if (id == null || !id.matches("[0-9]{1,12}")) return;
            if (sha == null || !sha.matches("[a-f0-9]{40}") || raw == null) { deliverPublic(id,""); return; }
            publishPool.execute(() -> {
                try {
                    String token = githubToken();
                    if (token.isEmpty()) throw new IllegalStateException("Sem autorização");
                    byte[] data = raw.getBytes(StandardCharsets.UTF_8);
                    if (data.length > JSON_LIMIT) throw new IllegalArgumentException("Catálogo grande");
                    JSONObject doc = new JSONObject(raw);
                    if (doc.optInt("schemaVersion") != 1 || doc.optJSONArray("songs") == null || doc.optJSONArray("artists") == null)
                        throw new IllegalArgumentException("Catálogo inválido");
                    JSONObject body = new JSONObject().put("message","Atualiza catálogo pelo Karaokê das Cores")
                        .put("branch","main").put("sha",sha).put("content",Base64.encodeToString(data,Base64.NO_WRAP));
                    githubRequest(CATALOG_ENDPOINT,"PUT",body,token);
                    deliverPublic(id,"OK");
                } catch (Exception e) { deliverPublic(id,""); }
            });
        }
        @JavascriptInterface
        public void fetchPublicAsset(String kind, String name, String id) {
            if (id == null || !id.matches("[0-9]{1,12}")) return;
            if ("snapshot".equals(kind) && "musicas.json".equals(name)) {
                publishPool.execute(() -> {
                    try {
                        String token = githubToken();
                        if (token.isEmpty()) throw new IllegalStateException("Sem autorização");
                        deliverPublic(id, githubSnapshot(token).toString());
                    } catch(Exception e) { deliverPublic(id,""); }
                });
                return;
            }
            final boolean cover = "cover".equals(kind);
            if (!(cover ? coverName(name) : ("json".equals(kind) && jsonName(name)))) {
                deliverPublic(id, ""); return;
            }
            remotePool.execute(() -> {
                String result = "";
                try {
                    byte[] data = getHttpsAsset(name, cover);
                    if (cover) {
                        result = imageData(name, data);
                        File target = cacheFile("cover", name);
                        try { saveAtomic(target, data); trimCovers(target.getParentFile()); } catch (Exception ignored) {}
                    } else result = new String(data, StandardCharsets.UTF_8);
                } catch (Exception e) {
                    if (cover) try {
                        result = imageData(name, readCache(cacheFile("cover", name), COVER_LIMIT));
                    } catch (Exception ignored) {}
                }
                deliverPublic(id, result);
            });
        }
        @JavascriptInterface
        public String readCatalogCache(String name) {
            if (!jsonName(name)) return "";
            try { return new String(readCache(cacheFile("json", name), JSON_LIMIT), StandardCharsets.UTF_8); }
            catch (Exception e) { return ""; }
        }
        @JavascriptInterface
        public boolean saveCatalogCache(String name, String raw) {
            if (!jsonName(name) || raw == null) return false;
            try {
                byte[] bytes = raw.getBytes(StandardCharsets.UTF_8);
                if (bytes.length > JSON_LIMIT) return false;
                new JSONObject(raw);
                saveAtomic(cacheFile("json", name), bytes);
                return true;
            } catch (Exception e) { return false; }
        }
        @JavascriptInterface
        public String readCachedCover(String name) {
            if (!coverName(name)) return "";
            try {
                File target = cacheFile("cover", name);
                return imageData(name, readCache(target, COVER_LIMIT));
            } catch (Exception e) { return ""; }
        }
        @JavascriptInterface
        public boolean saveText(String filename, String content) {
            if (content == null || rootTreeUri == null ||
                !("lista_atualizada.txt".equals(filename) || "catalogo_atualizado.txt".equals(filename) || "catalogo_pendente.json".equals(filename) || "cantores_pendente.json".equals(filename) || "diagnostico_capas.txt".equals(filename))) return false;
            try {
                DocumentFile root = DocumentFile.fromTreeUri(MainActivity.this, rootTreeUri);
                if (root == null || !root.canWrite()) return false;
                byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
                if (bytes.length > JSON_LIMIT) return false;
                DocumentFile target = root.findFile(filename);
                if (target == null) target = root.createFile(filename.endsWith(".json") ?
                    "application/json" : "text/plain", filename);
                if (target == null || target.isDirectory()) return false;
                try (OutputStream os = getContentResolver().openOutputStream(target.getUri(), "wt")) {
                    if (os == null) return false;
                    os.write(bytes); os.flush(); return true;
                }
            } catch (Exception e) { return false; }
        }

        @JavascriptInterface
        public String getDeviceKind() {
            UiModeManager uiModeManager = (UiModeManager) getSystemService(Context.UI_MODE_SERVICE);
            if (uiModeManager != null && uiModeManager.getCurrentModeType() == Configuration.UI_MODE_TYPE_TELEVISION) {
                return "tv";
            }
            return "phone";
        }

        @JavascriptInterface
        public void chooseFolder() { openFolderPicker(); }

        @JavascriptInterface
        public void pickNewFolder() { openFolderPicker(); }

        @JavascriptInterface
        public void refreshFolder() {
            if (rootTreeUri == null) openFolderPicker();
            else scanFolderAsync(false);
        }

        @JavascriptInterface
        public void setOrientation(int mode) {
            runOnUiThread(() -> setRequestedOrientation(mode == 1 ? ActivityInfo.SCREEN_ORIENTATION_PORTRAIT : ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE));
        }

        @JavascriptInterface
        public void setRockDoidoActive(boolean active) { rockDoidoActive = active; }

        @JavascriptInterface
        public String readText(String uriStr) {
            try (InputStream is = getContentResolver().openInputStream(Uri.parse(uriStr));
                 BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) sb.append(line).append("\n");
                return sb.toString();
            } catch (Exception e) { return ""; }
        }

        @JavascriptInterface
        public String readDataUrl(String uriStr) {
            try (InputStream is = getContentResolver().openInputStream(Uri.parse(uriStr));
                 ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = is.read(buf)) != -1) bos.write(buf, 0, n);
                String mime = getContentResolver().getType(Uri.parse(uriStr));
                if (mime == null) mime = "application/octet-stream";
                return "data:" + mime + ";base64," + Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP);
            } catch (Exception e) { return ""; }
        }

        @JavascriptInterface
        public boolean writeListaTxt(String content) {
            if (rootTreeUri == null) return false;
            try {
                DocumentFile root = DocumentFile.fromTreeUri(MainActivity.this, rootTreeUri);
                if (root == null) return false;
                DocumentFile target = root.findFile("lista.txt");
                if (target == null) target = root.createFile("text/plain", "lista.txt");
                if (target == null) return false;
                try (OutputStream os = getContentResolver().openOutputStream(target.getUri(), "wt")) {
                    os.write(content.getBytes(StandardCharsets.UTF_8));
                    os.flush();
                    return true;
                }
            } catch (Exception e) { return false; }
        }

        @JavascriptInterface
        public void exitApp() {
            runOnUiThread(() -> finishKaraoke());
        }
        @JavascriptInterface
        public void askExitApp() {
            runOnUiThread(() -> confirmExitKaraoke());
        }
        @JavascriptInterface
        public String readLocalCover(String uriStr) {
            try {
                Uri uri = Uri.parse(uriStr);
                if (!"content".equals(uri.getScheme())) return "";
                byte[] data = readLimited(getContentResolver().openInputStream(uri), COVER_LIMIT);
                return imageData("local", data);
            } catch (Exception e) { return ""; }
        }
    }
}
