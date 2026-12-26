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
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;
import java.io.FileNotFoundException;
import java.io.FileInputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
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
    private static final int REQ_USB_PERMISSIONS = 1002;
    private static final int REQ_STORAGE_SETTINGS = 1003;
    private static final String USB_AUTHORITY = "br.com.ursoplayer.karaoke.usbmedia";
    private static final ConcurrentHashMap<String, File> USB_MEDIA = new ConcurrentHashMap<>();
    private static volatile File usbMediaRoot;
    private volatile boolean folderPickerOpen = false;
    private boolean initialFolderPending = false;
    private Uri initialReadOnlyCandidate;
    private volatile boolean folderWritable = false;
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
        webView.setFocusableInTouchMode(true);
        webView.requestFocus();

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

    // SAF continua sendo o caminho principal no celular; TVs sem DocumentsUI
    // recebem um navegador nativo de unidades, controlável pelo controle remoto.
    private void openFolderPicker() {
        runOnUiThread(() -> {
            initialFolderPending = false;
            if (folderPickerOpen || isFinishing() || isDestroyed()) return;
            if (scanning.get()) {
                notifyFolderPickerClosed();
                Toast.makeText(this, "Aguarde a leitura da pasta terminar.", Toast.LENGTH_SHORT).show();
                return;
            }
            folderPickerOpen = true;
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION |
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
            try { startActivityForResult(intent, REQ_FOLDER); }
            catch (Exception e) {
                folderPickerOpen = false;
                openUsbFolderPicker();
            }
        });
    }

    private void notifyFolderPickerClosed() {
        if (webView != null)
            webView.evaluateJavascript("if(window.onNativeFolderPickerClosed) window.onNativeFolderPickerClosed();", null);
    }

    private void openInitialFolderIfPending() {
        if (!initialFolderPending || folderPickerOpen || isFinishing() || isDestroyed()) return;
        initialFolderPending = false;
        showStorageSetup(initialReadOnlyCandidate);
    }

    // Uma confirmação inicial, depois da intro. A pasta é escolhida pelo usuário.
    // O seletor interno funciona inclusive em TVs sem o seletor padrão do Android.
    private void showStorageSetup(Uri readOnlyCandidate) {
        if (folderPickerOpen || isFinishing() || isDestroyed()) return;
        folderPickerOpen = true;
        AlertDialog.Builder dialog = new AlertDialog.Builder(this)
            .setTitle("Configurar pasta do Karaokê")
            .setMessage("Escolha a pasta dos vídeos. Precisamos de leitura e gravação para atualizar e exportar o catálogo.")
            .setPositiveButton("USB / Memória", (d,w) -> {
                folderPickerOpen = false;
                openUsbFolderPicker();
            })
            .setNegativeButton("Seletor Android", (d,w) -> {
                folderPickerOpen = false;
                openFolderPicker();
            })
            .setOnCancelListener(d -> cancelUsbPicker());
        if (readOnlyCandidate != null) {
            dialog.setNeutralButton("Só leitura", (d,w) -> acceptFolder(readOnlyCandidate, false));
        }
        dialog.show();
    }

    private boolean hasLegacyReadPermission() {
        return Build.VERSION.SDK_INT < 23 ||
            checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    private void showUsbPermissionHelp() {
        if (!folderPickerOpen || isFinishing() || isDestroyed()) return;
        AlertDialog.Builder dialog = new AlertDialog.Builder(this)
            .setTitle("Acesso aos arquivos")
            .setMessage("Autorize o acesso aos arquivos nas configurações do aplicativo ou escolha a pasta pelo seletor do Android. Sem gravação, o catálogo não poderá ser exportado.")
            .setPositiveButton("Configurações", (d,w) -> {
                folderPickerOpen = false;
                notifyFolderPickerClosed();
                try {
                    Intent settings = new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + getPackageName()));
                    startActivityForResult(settings, REQ_STORAGE_SETTINGS);
                } catch (Exception e) {
                    Toast.makeText(this, "Abra Configurações > Aplicativos > Karaokê > Permissões.", Toast.LENGTH_LONG).show();
                }
            })
            .setNegativeButton("Seletor Android", (d,w) -> {
                folderPickerOpen = false;
                openFolderPicker();
            })
            .setOnCancelListener(d -> cancelUsbPicker());
        if (hasLegacyReadPermission()) dialog.setNeutralButton("Continuar", (d,w) -> showUsbVolumes());
        dialog.show();
    }

    // canWrite() sozinho não comprova que o volume aceita gravações: testa um
    // arquivo temporário inofensivo, verifica o conteúdo e remove o próprio teste.
    private boolean probeFolderWritable(Uri uri) {
        if (uri == null) return false;
        File temp = null;
        DocumentFile docTemp = null;
        boolean verified = false;
        try {
            byte[] marker = "KARAOKE".getBytes(StandardCharsets.UTF_8);
            DocumentFile root = selectedDocument(uri);
            if (root == null || !root.exists() || !root.canRead() || !root.canWrite()) return false;
            if ("file".equals(uri.getScheme())) {
                File dir = new File(uri.getPath()).getCanonicalFile();
                temp = File.createTempFile(".karaoke_teste_", ".tmp", dir);
                try (OutputStream out = new FileOutputStream(temp)) { out.write(marker); }
                try (InputStream in = new FileInputStream(temp)) {
                    verified = Arrays.equals(marker, readLimited(in, 64));
                }
            } else if ("content".equals(uri.getScheme())) {
                String name = "karaoke_teste_gravacao_" + java.util.UUID.randomUUID() + ".txt";
                docTemp = root.createFile("text/plain", name);
                if (docTemp == null) return false;
                try (OutputStream out = getContentResolver().openOutputStream(docTemp.getUri(), "wt")) {
                    if (out == null) return false;
                    out.write(marker);
                }
                verified = Arrays.equals(marker, readLimited(getContentResolver().openInputStream(docTemp.getUri()), 64));
            }
        } catch (Exception e) {
            android.util.Log.w("KaraokeStorage", "Teste de escrita falhou", e);
        } finally {
            try {
                if (temp != null && !temp.delete()) verified = false;
                if (docTemp != null && !docTemp.delete()) verified = false;
            } catch (Exception ignored) { verified = false; }
        }
        return verified;
    }

    private void acceptFolder(Uri uri, boolean writable) {
        folderPickerOpen = false;
        initialReadOnlyCandidate = null;
        setSelectedFolder(uri, writable);
        scanFolderAsync(false);
        hideSystemUI();
    }

    private void validateChosenFolder(Uri uri) {
        if (isFinishing() || isDestroyed()) return;
        folderPickerOpen = true;
        boolean readable = false;
        try {
            DocumentFile doc = selectedDocument(uri);
            readable = doc != null && doc.exists() && doc.canRead();
        } catch (Exception ignored) {}
        if (!readable) {
            folderPickerOpen = false;
            Toast.makeText(this, "Pasta indisponível. Escolha outra pasta.", Toast.LENGTH_LONG).show();
            showStorageSetup(null);
            return;
        }
        if (probeFolderWritable(uri)) {
            acceptFolder(uri, true);
            return;
        }
        folderPickerOpen = true;
        new AlertDialog.Builder(this)
            .setTitle("Pasta sem gravação")
            .setMessage("Os vídeos podem ser lidos, mas a pasta não aceitou o teste de escrita. Escolha outra pasta ou autorize a gravação. O modo somente leitura não exporta catálogos.")
            .setPositiveButton("Escolher outra", (d,w) -> {
                folderPickerOpen = false;
                showStorageSetup(uri);
            })
            .setNeutralButton("Só leitura", (d,w) -> acceptFolder(uri, false))
            .setNegativeButton("Cancelar", (d,w) -> cancelUsbPicker())
            .setOnCancelListener(d -> cancelUsbPicker())
            .show();
    }

    private void cancelUsbPicker() {
        folderPickerOpen = false;
        notifyFolderPickerClosed();
        hideSystemUI();
    }

    private void openUsbFolderPicker() {
        runOnUiThread(() -> {
            initialFolderPending = false;
            if (folderPickerOpen || isFinishing() || isDestroyed()) return;
            if (scanning.get()) {
                notifyFolderPickerClosed();
                Toast.makeText(this, "Aguarde a leitura da pasta terminar.", Toast.LENGTH_SHORT).show();
                return;
            }
            folderPickerOpen = true;
            // O projeto mantém targetSdk 28. No seletor direto, solicita as duas
            // permissões legadas antes de mostrar unidades e pastas.
            if (Build.VERSION.SDK_INT >= 23) {
                ArrayList<String> missing = new ArrayList<>();
                if (checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED)
                    missing.add(android.Manifest.permission.READ_EXTERNAL_STORAGE);
                if (checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED)
                    missing.add(android.Manifest.permission.WRITE_EXTERNAL_STORAGE);
                if (!missing.isEmpty()) {
                    try {
                        requestPermissions(missing.toArray(new String[0]), REQ_USB_PERMISSIONS);
                        return;
                    } catch (Exception ignored) {
                        showUsbPermissionHelp();
                        return;
                    }
                }
            }
            showUsbVolumes();
        });
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_USB_PERMISSIONS && folderPickerOpen && !isFinishing() && !isDestroyed()) {
            boolean canWrite = Build.VERSION.SDK_INT < 23 ||
                checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
            if (hasLegacyReadPermission() && canWrite) showUsbVolumes();
            else showUsbPermissionHelp();
        }
    }

    private static boolean within(File root, File child) {
        if (root == null || child == null) return false;
        String base = root.getPath(), path = child.getPath();
        return path.equals(base) || path.startsWith(base + File.separator);
    }

    private static void addVolume(LinkedHashMap<String, File> roots, File dir) {
        if (dir == null) return;
        try {
            File actual = dir.getCanonicalFile();
            if (actual.isDirectory() && actual.canRead() && actual.listFiles() != null)
                roots.put(actual.getPath(), actual);
        } catch (Exception ignored) {}
    }

    private LinkedHashMap<String, File> usbVolumes() {
        LinkedHashMap<String, File> roots = new LinkedHashMap<>();
        // Diretórios externos específicos do app identificam cada volume montado.
        try {
            for (File external : getExternalFilesDirs(null)) {
                if (external == null) continue;
                File dir = external;
                for (int n = 0; n < 4 && dir != null; n++) dir = dir.getParentFile();
                addVolume(roots, dir);
            }
        } catch (Exception ignored) {}
        // Android e Fire OS variam nos locais de montagem dos discos.
        try {
            android.os.storage.StorageManager sm = (android.os.storage.StorageManager) getSystemService(Context.STORAGE_SERVICE);
            if (sm != null && Build.VERSION.SDK_INT >= 24) {
                Object volumes = sm.getClass().getMethod("getStorageVolumes").invoke(sm);
                if (volumes instanceof Iterable) for (Object volume : (Iterable<?>) volumes) {
                    try {
                        Object path = volume.getClass().getMethod("getDirectory").invoke(volume);
                        if (path instanceof File) addVolume(roots, (File) path);
                    } catch (Exception ignored) {
                        try {
                            Object uuid = volume.getClass().getMethod("getUuid").invoke(volume);
                            if (uuid instanceof String && !((String) uuid).isEmpty())
                                addVolume(roots, new File("/storage", (String) uuid));
                        } catch (Exception ignored2) {}
                    }
                }
            }
        } catch (Exception ignored) {}
        for (String mount : new String[]{"/storage", "/mnt/media_rw", "/mnt/usb_storage", "/mnt/usb", "/mnt/sata", "/mnt/usbhost", "/mnt/usbhost1", "/mnt/usbhost2", "/mnt/usbhost3"}) {
            File base = new File(mount);
            if (!mount.equals("/storage") && !mount.equals("/mnt/media_rw")) addVolume(roots, base);
            File[] children = base.listFiles();
            if (children == null) continue;
            for (File child : children) {
                if ("emulated".equals(child.getName()) || "self".equals(child.getName()) || child.getName().startsWith(".")) continue;
                addVolume(roots, child);
            }
        }
        addVolume(roots, Environment.getExternalStorageDirectory());
        // Não oferecer entradas internas do sistema ou ancestrais redundantes.
        roots.remove("/");
        roots.remove("/storage");
        roots.remove("/storage/emulated");
        roots.remove("/data");
        return roots;
    }

    private void showUsbVolumes() {
        if (!folderPickerOpen || isFinishing() || isDestroyed()) return;
        ArrayList<File> disks = new ArrayList<>(usbVolumes().values());
        File internal = Environment.getExternalStorageDirectory();
        String internalPath = "";
        try { internalPath = internal.getCanonicalPath(); } catch (Exception ignored) {}
        final String internalCanonical = internalPath;
        java.util.Collections.sort(disks, (a,b) -> Boolean.compare(a.getPath().equals(internalCanonical), b.getPath().equals(internalCanonical)));
        if (disks.isEmpty()) {
            new AlertDialog.Builder(this)
                .setTitle("Nenhuma unidade acessível")
                .setMessage("Conecte o pendrive e permita o acesso a arquivos nas configurações da TV. Depois tente novamente.")
                .setPositiveButton("Tentar novamente", (d,w) -> { folderPickerOpen = false; openUsbFolderPicker(); })
                .setNegativeButton("Cancelar", (d,w) -> cancelUsbPicker())
                .setOnCancelListener(d -> cancelUsbPicker()).show();
            return;
        }
        String[] labels = new String[disks.size()];
        for (int n = 0; n < disks.size(); n++) {
            File disk = disks.get(n);
            labels[n] = (disk.getPath().equals(internalCanonical) ? "Memória interna" : "Unidade / USB") + "\n" + disk.getPath();
        }
        new AlertDialog.Builder(this)
            .setTitle("Escolher unidade do karaokê")
            .setItems(labels, (d,w) -> showUsbDirectory(disks.get(w), disks.get(w)))
            .setNegativeButton("Cancelar", (d,w) -> cancelUsbPicker())
            .setOnCancelListener(d -> cancelUsbPicker()).show();
    }

    private void showUsbDirectory(File volume, File current) {
        if (!folderPickerOpen || isFinishing() || isDestroyed()) return;
        File[] children = current.listFiles();
        if (children == null) {
            new AlertDialog.Builder(this).setTitle("Pasta indisponível")
                .setMessage("A TV não permitiu a leitura desta pasta. Escolha outra unidade ou verifique a permissão de arquivos.")
                .setPositiveButton("Voltar", (d,w) -> showUsbVolumes())
                .setNegativeButton("Cancelar", (d,w) -> cancelUsbPicker())
                .setOnCancelListener(d -> cancelUsbPicker()).show();
            return;
        }
        ArrayList<File> folders = new ArrayList<>();
        for (File child : children) try {
            File actual = child.getCanonicalFile();
            if (!within(volume, actual) || !actual.equals(child.getAbsoluteFile()) || !actual.isDirectory()
                    || !actual.canRead() || child.getName().startsWith(".") || "Android".equalsIgnoreCase(child.getName())) continue;
            folders.add(actual);
        } catch (Exception ignored) {}
        java.util.Collections.sort(folders, (a,b) -> a.getName().compareToIgnoreCase(b.getName()));
        String[] names = new String[folders.size()];
        for (int n=0; n<folders.size(); n++) names[n] = "📁 " + folders.get(n).getName();
        new AlertDialog.Builder(this)
            .setTitle("Pasta: " + current.getName())
            .setItems(names, (d,w) -> showUsbDirectory(volume, folders.get(w)))
            .setPositiveButton("Usar esta pasta", (d,w) -> selectUsbFolder(volume, current))
            .setNeutralButton("Voltar", (d,w) -> {
                File parent = current.getParentFile();
                if (current.equals(volume) || !within(volume,parent)) showUsbVolumes();
                else showUsbDirectory(volume,parent);
            })
            .setNegativeButton("Cancelar", (d,w) -> cancelUsbPicker())
            .setOnCancelListener(d -> cancelUsbPicker()).show();
    }

    private void selectUsbFolder(File volume, File directory) {
        if (!folderPickerOpen) return;
        try {
            File root = directory.getCanonicalFile();
            if (!within(volume, root) || !root.isDirectory() || root.listFiles() == null)
                throw new IllegalStateException("Pasta indisponível");
            validateChosenFolder(Uri.fromFile(root));
        } catch (Exception e) {
            cancelUsbPicker();
            Toast.makeText(this, "Não foi possível abrir a pasta USB.", Toast.LENGTH_LONG).show();
        }
    }

    private void setSelectedFolder(Uri uri, boolean writable) {
        if (uri == null) return;
        if ("file".equals(uri.getScheme())) {
            try {
                File root = new File(uri.getPath()).getCanonicalFile();
                if (!root.equals(usbMediaRoot)) {
                    USB_MEDIA.clear();
                    usbMediaRoot = root;
                }
            } catch (Exception e) { throw new IllegalStateException(e); }
        } else {
            usbMediaRoot = null;
            USB_MEDIA.clear();
        }
        rootTreeUri = uri;
        folderWritable = writable;
        getSharedPreferences("karaoke_prefs", MODE_PRIVATE).edit()
            .putString("tree_uri", uri.toString()).putBoolean("folder_read_only", !writable).apply();
    }

    private DocumentFile selectedDocument(Uri uri) {
        if (uri == null) return null;
        if ("file".equals(uri.getScheme())) {
            if (uri.getPath() == null) return null;
            File root = new File(uri.getPath());
            return root.isDirectory() && root.listFiles() != null ? DocumentFile.fromFile(root) : null;
        }
        if ("content".equals(uri.getScheme())) return DocumentFile.fromTreeUri(this, uri);
        return null;
    }

    // RawDocumentFile pode acrescentar extensões; no modo USB direto usamos o nome exato.
    private DocumentFile createNamedFile(DocumentFile directory, String mime, String name) throws Exception {
        if (directory == null) return null;
        Uri uri = directory.getUri();
        if ("file".equals(uri.getScheme())) {
            File dir = new File(uri.getPath()).getCanonicalFile();
            File child = new File(dir,name).getCanonicalFile();
            if (!within(usbMediaRoot,dir) || !dir.equals(child.getParentFile())) return null;
            if (!child.exists() && !child.createNewFile()) return null;
            return DocumentFile.fromFile(child);
        }
        return directory.createFile(mime,name);
    }

    private InputStream openSelectedInput(Uri uri) throws Exception {
        if ("file".equals(uri.getScheme())) {
            File file = new File(uri.getPath()).getCanonicalFile();
            if (!within(usbMediaRoot,file)) throw new SecurityException("Fora da pasta selecionada");
            return new FileInputStream(file);
        }
        return getContentResolver().openInputStream(uri);
    }

    private OutputStream openSelectedOutput(Uri uri) throws Exception {
        if ("file".equals(uri.getScheme())) {
            File file = new File(uri.getPath()).getCanonicalFile();
            if (!within(usbMediaRoot,file)) throw new SecurityException("Fora da pasta selecionada");
            return new FileOutputStream(file,false);
        }
        return getContentResolver().openOutputStream(uri,"wt");
    }

    // O WebView continua sem acesso genérico a file://. Só recebe URIs de leitura
    // dos arquivos efetivamente encontrados dentro da pasta escolhida pelo usuário.
    private Uri playbackUri(DocumentFile entry) throws Exception {
        Uri original = entry.getUri();
        if (!"file".equals(original.getScheme())) return original;
        File file = new File(original.getPath()).getCanonicalFile();
        if (!within(usbMediaRoot,file) || !file.isFile()) throw new SecurityException("Fora da pasta selecionada");
        String id = sha256(file.getPath().getBytes(StandardCharsets.UTF_8));
        USB_MEDIA.put(id,file);
        return new Uri.Builder().scheme("content").authority(USB_AUTHORITY).appendPath(id).appendPath(file.getName()).build();
    }

    public static class UsbMediaProvider extends ContentProvider {
        @Override public boolean onCreate() { return true; }
        private File getFile(Uri uri) {
            if (uri == null || !USB_AUTHORITY.equals(uri.getAuthority()) || uri.getPathSegments().size() != 2) return null;
            File file = USB_MEDIA.get(uri.getPathSegments().get(0));
            try {
                if (file == null || !file.getName().equals(uri.getLastPathSegment())) return null;
                File actual = file.getCanonicalFile();
                return within(usbMediaRoot, actual) && actual.equals(file) && actual.isFile() ? actual : null;
            } catch (Exception e) { return null; }
        }
        @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
            File file = getFile(uri);
            if (file == null || !"r".equals(mode)) throw new FileNotFoundException("Arquivo não autorizado");
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
        }
        @Override public String getType(Uri uri) {
            File file = getFile(uri);
            if (file == null) return null;
            String name = file.getName().toLowerCase(Locale.ROOT);
            int dot = name.lastIndexOf('.');
            String type = dot < 0 ? null : MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substring(dot + 1));
            return type == null ? "application/octet-stream" : type;
        }
        @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
            File file = getFile(uri);
            String[] columns = projection != null ? projection : new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
            MatrixCursor cursor = new MatrixCursor(columns);
            if (file != null) {
                Object[] row = new Object[columns.length];
                for (int n = 0; n < columns.length; n++) {
                    if (OpenableColumns.DISPLAY_NAME.equals(columns[n])) row[n] = file.getName();
                    else if (OpenableColumns.SIZE.equals(columns[n])) row[n] = file.length();
                }
                cursor.addRow(row);
            }
            return cursor;
        }
        @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException("Somente leitura"); }
        @Override public int update(Uri uri, ContentValues values, String where, String[] args) { throw new UnsupportedOperationException("Somente leitura"); }
        @Override public int delete(Uri uri, String where, String[] args) { throw new UnsupportedOperationException("Somente leitura"); }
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
        if (requestCode == REQ_STORAGE_SETTINGS) {
            if (isFinishing() || isDestroyed()) return;
            boolean canWrite = Build.VERSION.SDK_INT < 23 ||
                checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
            if (hasLegacyReadPermission() && canWrite) openUsbFolderPicker();
            else showStorageSetup(null);
            return;
        }
        if (requestCode != REQ_FOLDER) return;
        folderPickerOpen = false;
        if (resultCode == RESULT_OK && data != null && data.getData() != null) {
            Uri selected = data.getData();
            final int takeFlags = data.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            try {
                getContentResolver().takePersistableUriPermission(selected, takeFlags);
            } catch (Exception e) {
                android.util.Log.w("KaraokeStorage", "Permissão durável indisponível", e);
            }
            validateChosenFolder(selected);
        } else {
            notifyFolderPickerClosed();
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
                DocumentFile root = selectedDocument(selected);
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
                        folderWritable = false;
                        Toast.makeText(this, "Pasta indisponível. Conecte a unidade e escolha a pasta novamente.", Toast.LENGTH_LONG).show();
                        // A thread conclui antes de abrir outro seletor.
                        ui.postDelayed(() -> showStorageSetup(null), 250);
                    }
                });
            } finally { scanning.set(false); }
        }, "vsk-folder-scan").start();
    }

    private void traverse(DocumentFile dir, String path, JSONArray out, boolean silent) throws Exception {
        for (DocumentFile f : dir.listFiles()) {
            // Evita seguir links simbólicos em caminhos de USB direto.
            if ("file".equals(f.getUri().getScheme())) {
                File entryPath = new File(f.getUri().getPath());
                File actual = entryPath.getCanonicalFile();
                if (!actual.equals(entryPath.getAbsoluteFile()) || !within(usbMediaRoot,actual)) continue;
            }
            String name = f.getName();
            if (name == null) continue;
            String curPath = path + "/" + name;
            if (f.isDirectory()) {
                if (isReportDirectory(name)) continue;
                if ("file".equals(f.getUri().getScheme()) && ("Android".equalsIgnoreCase(name) || name.startsWith("."))) continue;
                traverse(f, curPath, out, silent);
            } else {
                JSONObject o = new JSONObject();
                o.put("name", name);
                o.put("path", curPath);
                o.put("uri", playbackUri(f).toString());
                out.put(o);
                if (!silent && (name.equalsIgnoreCase("intro.mp4") || name.toLowerCase().matches("^intro[1-5]\\.mp4$"))) {
                    final String introUri = playbackUri(f).toString();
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
            DocumentFile doc=selectedDocument(candidate);
            if (doc!=null && doc.exists() && doc.canRead()) {
                if (probeFolderWritable(candidate)) {
                    setSelectedFolder(candidate, true);
                    scanFolderAsync(false);
                    return;
                }
                if (getSharedPreferences("karaoke_prefs", MODE_PRIVATE).getBoolean("folder_read_only", false)) {
                    setSelectedFolder(candidate, false);
                    scanFolderAsync(false);
                    return;
                }
                initialReadOnlyCandidate = candidate;
            }
        } catch(Exception ignored) {}
        // Primeira instalação: a intro começa antes da escolha da pasta.
        // Interfaces anteriores recebem o seletor imediatamente; o timer evita travamento.
        initialFolderPending = true;
        webView.evaluateJavascript("if(window.onNativeFirstFolderRequired) window.onNativeFirstFolderRequired(); else AndroidHost.openInitialFolder();", null);
        ui.postDelayed(() -> openInitialFolderIfPending(), 60000);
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
            DocumentFile root=selectedDocument(rootTreeUri);
            DocumentFile dir="catalogo_pendente.json".equals(name) ? root : reportFolder(root,false);
            DocumentFile f=dir==null?null:dir.findFile(name);
            if(f==null) {
                if("estado_relatorios.json".equals(name)) return reportStateBackup();
                return "";
            }
            String raw=new String(readLimited(openSelectedInput(f.getUri()),JSON_LIMIT),StandardCharsets.UTF_8);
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
        if(rootTreeUri==null || !folderWritable || !reportName(name) || raw==null) return false;
        try {
            DocumentFile dir=reportFolder(selectedDocument(rootTreeUri),true);
            if(dir==null || !dir.canWrite()) return false;
            byte[] data=raw.getBytes(StandardCharsets.UTF_8);
            if(data.length>JSON_LIMIT) return false;
            if("estado_relatorios.json".equals(name)) {
                new JSONObject(raw); saveAtomic(reportStateFile(),data);
            }
            DocumentFile f=dir.findFile(name);
            if(f==null) f=createNamedFile(dir,name.endsWith(".json")?"application/json":"text/plain",name);
            if(f==null || f.isDirectory()) return false;
            try(OutputStream os=openSelectedOutput(f.getUri())) { if(os==null) return false; os.write(data); os.flush(); }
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
        if (rootTreeUri == null || !folderWritable || raw == null) return false;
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
            java.text.Collator pt = java.text.Collator.getInstance(new Locale("pt", "BR"));
            pt.setStrength(java.text.Collator.PRIMARY);
            java.util.Collections.sort(rows, (a,b) -> {
                int cmp = pt.compare(a.optString("artist"), b.optString("artist"));
                if (cmp == 0) cmp = pt.compare(a.optString("title"), b.optString("title"));
                if (cmp == 0) cmp = a.optString("code").compareTo(b.optString("code"));
                return cmp;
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
                        if (r % 2 == 1) {
                            p.setColor(0xFFF0F0F0);
                            c.drawRect(x - 3, y - 10, x + colW, y + 7, p);
                            p.setColor(android.graphics.Color.BLACK);
                        }
                        p.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
                        c.drawText(song.optString("code"), x, y, p);
                        p.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
                        drawCatalogCell(c, song.optString("title"), x + 38, y, colW - 158, p);
                        drawCatalogCell(c, song.optString("artist"), x + colW - 112, y, 110, p);
                    }
                }
                pdf.finishPage(page);
            }
            DocumentFile root = selectedDocument(rootTreeUri);
            DocumentFile dir = reportFolder(root, true);
            if (dir == null || !dir.canWrite()) return false;
            DocumentFile target = dir.findFile("CATALOGO_KARAOKE_IMPRESSAO.pdf");
            if (target == null) target = createNamedFile(dir,"application/pdf", "CATALOGO_KARAOKE_IMPRESSAO.pdf");
            if (target == null || target.isDirectory()) return false;
            try (OutputStream out = openSelectedOutput(target.getUri())) {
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
            if (foreground && rootTreeUri != null && !folderPickerOpen) scanFolderAsync(true);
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
        @JavascriptInterface public boolean canExportToFolder() { return rootTreeUri != null && folderWritable; }

        @JavascriptInterface
        public boolean saveText(String filename, String content) {
            if (content == null || rootTreeUri == null || !folderWritable ||
                !("lista_atualizada.txt".equals(filename) || "catalogo_atualizado.txt".equals(filename) || "catalogo_pendente.json".equals(filename) || "cantores_pendente.json".equals(filename) || "diagnostico_capas.txt".equals(filename) || "catalogo_profissional.html".equals(filename))) return false;
            try {
                DocumentFile root = selectedDocument(rootTreeUri);
                if (root == null || !root.canWrite()) return false;
                byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
                if (bytes.length > JSON_LIMIT) return false;
                DocumentFile target = root.findFile(filename);
                String mime = filename.endsWith(".json") ? "application/json" :
                    filename.endsWith(".html") ? "text/html" : "text/plain";
                if (target == null) target = createNamedFile(root, mime, filename);
                if (target == null || target.isDirectory()) return false;
                try (OutputStream os = openSelectedOutput(target.getUri())) {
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

        @JavascriptInterface public void chooseUsbFolder() { openUsbFolderPicker(); }

        @JavascriptInterface public void openInitialFolder() { runOnUiThread(() -> openInitialFolderIfPending()); }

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
            if (rootTreeUri == null || !folderWritable) return false;
            try {
                DocumentFile root = selectedDocument(rootTreeUri);
                if (root == null) return false;
                DocumentFile target = root.findFile("lista.txt");
                if (target == null) target = createNamedFile(root,"text/plain", "lista.txt");
                if (target == null) return false;
                try (OutputStream os = openSelectedOutput(target.getUri())) {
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
