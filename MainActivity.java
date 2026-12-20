package br.com.ursoplayer.karaoke;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Build;
import android.text.InputType;
import android.widget.EditText;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.security.KeyStore;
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
    private static final String CATALOG_EXPORT_DIR = "catalogo atualizados";
    private WebView webView;
    private volatile Uri rootTreeUri;
    private final ExecutorService remotePool = Executors.newFixedThreadPool(4);
    private final AtomicBoolean scanning = new AtomicBoolean(false);
    private static final String PUBLIC_BASE = "https://raw.githubusercontent.com/jbonifacio13jb-commits/Karaoke-das-cores/main/catalogo/";
    private static final int JSON_LIMIT = 8 * 1024 * 1024;
    private static final int COVER_LIMIT = 2 * 1024 * 1024;
    private boolean rockDoidoActive = false;
    private boolean initialLoaded = false;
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
        ws.setAllowFileAccess(true);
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
                return !request.getUrl().toString().equals("file:///android_asset/index.html");
            }
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return !"file:///android_asset/index.html".equals(url);
            }
            @Override
            public void onPageFinished(WebView view, String url) {
                if (initialLoaded) return;
                initialLoaded = true;
                SharedPreferences prefs = getSharedPreferences("karaoke_prefs", MODE_PRIVATE);
                String savedUri = prefs.getString("tree_uri", null);
                if (savedUri != null) {
                    Uri candidate = Uri.parse(savedUri);
                    try {
                        DocumentFile doc = DocumentFile.fromTreeUri(MainActivity.this, candidate);
                        if (doc != null && doc.exists() && doc.canRead()) {
                            rootTreeUri = candidate;
                            scanFolderAsync(false);
                            return;
                        }
                    } catch (Exception ignored) {}
                }
                openFolderPicker();
            }
        });
        webView.addJavascriptInterface(new HostBridge(), "AndroidHost");
        webView.loadUrl("file:///android_asset/index.html");
    }

    @Override
    protected void onDestroy() {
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

    private static boolean jsonName(String name) {
        return "musicas.json".equals(name) || "cantores.json".equals(name) ||
               "capas.json".equals(name) || "versao.json".equals(name);
    }
    private static boolean coverName(String name) {
        return name != null && name.matches("(?i)[A-Za-z0-9][A-Za-z0-9_-]{0,100}\\.(jpg|jpeg|png|webp)");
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
            (cover ? "capas/" : "") + name).openConnection();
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

    public class HostBridge {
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
        public synchronized boolean saveText(String filename, String content) {
            // Aceita os arquivos de exportação do catálogo e a lista exclusiva de capas faltantes.
            final Uri selected = rootTreeUri;
            if (content == null || selected == null ||
                !("lista_atualizada.txt".equals(filename) || "diagnostico_capas.txt".equals(filename) ||
                  "CAPAS_FALTANDO.txt".equals(filename) || "catalogo_pendente.json".equals(filename) ||
                  "cantores_pendente.json".equals(filename))) {
                return false;
            }
            try {
                final byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
                if (bytes.length > JSON_LIMIT) return false;
                DocumentFile root = DocumentFile.fromTreeUri(MainActivity.this, selected);
                if (root == null || !root.exists() || !root.isDirectory() || !root.canWrite()) return false;

                // A pasta é sempre filha da pasta KARAOKÊ escolhida pelo usuário.
                // Reutiliza a pasta e os arquivos existentes, sem duplicações.
                DocumentFile folder = root.findFile(CATALOG_EXPORT_DIR);
                if (folder == null) folder = root.createDirectory(CATALOG_EXPORT_DIR);
                if (folder == null || !folder.isDirectory() || !folder.canWrite()) return false;

                DocumentFile target = folder.findFile(filename);
                if (target == null) target = folder.createFile(filename.endsWith(".json") ?
                    "application/json" : "text/plain", filename);
                if (target == null || !target.isFile() || !target.canWrite()) return false;
                // Não escreve em outro armazenamento se o usuário trocou a pasta.
                if (!selected.equals(rootTreeUri)) return false;

                // "wt" trunca o arquivo antigo. Se o provedor não aceitar a abertura
                // nesse modo, tenta "rwt"; nunca repete uma escrita parcialmente feita.
                OutputStream stream;
                try {
                    stream = getContentResolver().openOutputStream(target.getUri(), "wt");
                } catch (Exception unsupportedMode) {
                    stream = getContentResolver().openOutputStream(target.getUri(), "rwt");
                }
                if (stream == null) return false;
                try (OutputStream os = stream) {
                    os.write(bytes);
                    os.flush();
                }
                return true;
            } catch (Exception e) {
                android.util.Log.w("VideokeShow", "Falha ao exportar " + filename, e);
                return false;
            }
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
        public boolean deleteFile(String uriStr) {
            try {
                DocumentFile df = DocumentFile.fromSingleUri(MainActivity.this, Uri.parse(uriStr));
                return df != null && df.delete();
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
