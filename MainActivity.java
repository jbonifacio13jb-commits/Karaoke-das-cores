package br.com.ursoplayer.karaoke;

import android.app.Activity;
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
    private WebView webView;
    private volatile Uri rootTreeUri;
    private final ExecutorService remotePool = Executors.newFixedThreadPool(4);
    private final AtomicBoolean scanning = new AtomicBoolean(false);
    private static final String PUBLIC_BASE = "https://raw.githubusercontent.com/jbonifacio13jb-commits/Karaoke-das-cores/main/catalogo/";
    private static final int JSON_LIMIT = 8 * 1024 * 1024;
    private static final int COVER_LIMIT = 2 * 1024 * 1024;
    private boolean rockDoidoActive = false;
    private boolean initialLoaded = false;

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
        if (webView != null) { webView.destroy(); webView = null; }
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
                final String json = arr.toString();
                runOnUiThread(() -> {
                    if (webView != null) webView.evaluateJavascript("window.onNativeFolderLoaded(" + json + ", " + silent + ");", null);
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    if (webView != null) webView.evaluateJavascript("if(window.onNativeFolderLoadFailed) window.onNativeFolderLoadFailed();", null);
                    Toast.makeText(this, "Pasta indisponível. Conecte a unidade e escolha a pasta novamente.", Toast.LENGTH_LONG).show();
                    if (!silent) openFolderPicker();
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
        if (rockDoidoActive) return;
        webView.evaluateJavascript("if(typeof retornarAoCicloInicial==='function') retornarAoCicloInicial();", null);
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

    public class HostBridge {
        @JavascriptInterface
        public void fetchPublicAsset(String kind, String name, String id) {
            if (id == null || !id.matches("[0-9]{1,12}")) return;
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
                !("lista_atualizada.txt".equals(filename) || "catalogo_pendente.json".equals(filename) ||
                  "cantores_pendente.json".equals(filename))) return false;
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
        public boolean deleteFile(String uriStr) {
            try {
                DocumentFile df = DocumentFile.fromSingleUri(MainActivity.this, Uri.parse(uriStr));
                return df != null && df.delete();
            } catch (Exception e) { return false; }
        }

        @JavascriptInterface
        public void exitApp() {
            runOnUiThread(() -> finishAndRemoveTask());
        }
    }
}
