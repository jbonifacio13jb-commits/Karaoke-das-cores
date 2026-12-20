package br.com.ursoplayer.karaoke;

import android.app.Activity;
import android.Manifest;
import android.content.pm.PackageManager;
import android.os.Environment;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import android.provider.Settings;
import android.graphics.Rect;
import android.view.WindowInsets;
import android.view.inputmethod.InputMethodManager;
import java.util.HashSet;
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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Date;
import java.util.TreeSet;
import java.text.SimpleDateFormat;
import java.text.Normalizer;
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
    private static final int REQ_STORAGE = 1002, REQ_ALL_FILES = 1003;
    private boolean waitingDirectPermission = false;
    private volatile boolean remoteTextEditing = false;
    private boolean imeWasVisible = false;
    private final HashSet<Integer> remoteKeysDown = new HashSet<>();
    private static final String CATALOG_EXPORT_DIR = "catalogo atualizados";
    private static final String[] CATALOG_EXPORT_FILES = {
        "lista_atualizada.txt", "diagnostico_capas.txt",
        "catalogo_pendente.json", "cantores_pendente.json"
    };
    private static final String MISSING_NEW_FILE = "capas_novas_faltando.txt";
    private static final String MISSING_ALL_FILE = "capas_faltando_atual.txt";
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

    @Override protected void onResume() {
        super.onResume(); foreground = true;
        if(waitingDirectPermission&&hasDirectStoragePermission()) {
            waitingDirectPermission=false;
            new android.os.Handler(getMainLooper()).post(()->{if(!isFinishing())showStorageVolumes();});
        }
    }
    @Override protected void onPause() {
        foreground = false; remoteKeysDown.clear();
        if(webView!=null)webView.evaluateJavascript("if(window.vskRemoteCancel)window.vskRemoteCancel();",null);
        super.onPause();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        hideSystemUI();

        webView = new WebView(this);
        setContentView(webView);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        webView.setFocusable(true);
        webView.setFocusableInTouchMode(true);
        webView.requestFocus();
        webView.getViewTreeObserver().addOnGlobalLayoutListener(this::trackImeVisibility);
        if(Build.VERSION.SDK_INT>=30)webView.setOnApplyWindowInsetsListener((v,insets)->{
            onImeVisibility(insets.isVisible(WindowInsets.Type.ime()));
            return v.onApplyWindowInsets(insets);
        });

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
                        DocumentFile doc = selectedDocument(candidate);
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

    private boolean isTelevision() {
        UiModeManager mode = (UiModeManager) getSystemService(Context.UI_MODE_SERVICE);
        return (mode != null && mode.getCurrentModeType() == Configuration.UI_MODE_TYPE_TELEVISION) ||
            getPackageManager().hasSystemFeature("android.software.leanback") ||
            getPackageManager().hasSystemFeature("amazon.hardware.fire_tv");
    }

    // Preferência: SAF (permissão só para a pasta escolhida). Alternativa para TVs sem seletor SAF.
    private void openFolderPicker() {
        runOnUiThread(() -> {
            if (isFinishing()) return;
            if (!isTelevision()) { openSystemFolderPicker(); return; }
            new AlertDialog.Builder(this)
                .setTitle("Escolher pasta KARAOKÊ")
                .setItems(new String[]{"Seletor de pastas do Android (recomendado)", "USB / cartão SD — seletor alternativo"},
                    (dialog, which) -> { if(which==0) openSystemFolderPicker(); else requestDirectStorage(); })
                .setNegativeButton("Cancelar", null).show();
        });
    }

    private void openSystemFolderPicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        if (Build.VERSION.SDK_INT >= 29 && isTelevision()) {
            try {
                StorageManager sm = (StorageManager) getSystemService(Context.STORAGE_SERVICE);
                if (sm != null) for (StorageVolume vol : sm.getStorageVolumes()) {
                    if (vol.isRemovable() && Environment.MEDIA_MOUNTED.equals(vol.getState())) {
                        Intent suggested=vol.createOpenDocumentTreeIntent();if(suggested!=null)intent=suggested;break;
                    }
                }
            } catch (Exception ignored) {}
        }
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION |
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        intent.putExtra(Intent.EXTRA_LOCAL_ONLY, true);
        try { startActivityForResult(intent, REQ_FOLDER); }
        catch (Exception missing) { offerDirectStorage("O seletor de pastas do Android não está disponível."); }
    }

    private void offerDirectStorage(String message) {
        if (isFinishing()) return;
        new AlertDialog.Builder(this).setTitle("Acesso ao USB / SD")
            .setMessage(message + "\n\nUse o seletor alternativo para localizar a pasta KARAOKÊ.")
            .setPositiveButton("Seletor alternativo", (d,w)->requestDirectStorage())
            .setNegativeButton("Cancelar", null).show();
    }

    private boolean hasDirectStoragePermission() {
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager();
        if (Build.VERSION.SDK_INT >= 23) return checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED &&
            checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
        return true;
    }

    private void requestDirectStorage() {
        if (hasDirectStoragePermission()) { showStorageVolumes(); return; }
        if (Build.VERSION.SDK_INT >= 30) {
            new AlertDialog.Builder(this).setTitle("Permissão opcional para USB / SD")
                .setMessage("O seletor alternativo precisa da permissão especial de gerenciamento de arquivos do Android para ler vídeos, capas e gravar o catálogo. Ela é ampla. O app usará a pasta KARAOKÊ que você escolher. Use o seletor normal se preferir acesso limitado.")
                .setPositiveButton("Abrir permissões", (d,w) -> {
                    try {
                        waitingDirectPermission = true;
                        startActivityForResult(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                            Uri.parse("package:" + getPackageName())), REQ_ALL_FILES);
                    } catch (Exception unavailable) {
                        try { startActivityForResult(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION), REQ_ALL_FILES); }
                        catch (Exception denied) { waitingDirectPermission=false; Toast.makeText(this,"Esta TV não disponibiliza a permissão. Tente o seletor normal.",Toast.LENGTH_LONG).show(); }
                    }
                }).setNegativeButton("Cancelar", null).show();
        } else if (Build.VERSION.SDK_INT >= 23) {
            requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_STORAGE);
        }
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode,permissions,grantResults);
        if(requestCode==REQ_STORAGE) {
            if(hasDirectStoragePermission()) showStorageVolumes();
            else Toast.makeText(this,"Permissão de armazenamento não concedida.",Toast.LENGTH_LONG).show();
        }
    }

    private void addStorageCandidate(Map<String,File> result, File dir) {
        if (dir == null) return;
        try {
            File f=dir.getCanonicalFile();
            String path=f.getPath();
            if(f.isDirectory()&&f.canRead()&&!path.equals("/")&&!path.equals("/storage")&&!path.contains("/Android/data")) result.put(path, f);
        } catch (Exception ignored) {}
    }

    private void showStorageVolumes() {
        LinkedHashMap<String,File> found = new LinkedHashMap<>();
        // Preferir unidades removíveis visíveis ao sistema.
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                StorageManager sm=(StorageManager)getSystemService(Context.STORAGE_SERVICE);
                if(sm!=null) for(StorageVolume vol:sm.getStorageVolumes())
                    if(vol.isRemovable() && Environment.MEDIA_MOUNTED.equals(vol.getState())) addStorageCandidate(found,vol.getDirectory());
            } catch(Exception ignored) {}
        }
        try {
            for(File f:getExternalFilesDirs(null)) {
                if(f==null)continue;
                String path=f.getAbsolutePath();int split=path.indexOf("/Android/");
                if(split>0 && !path.substring(0,split).contains("/emulated/")) addStorageCandidate(found,new File(path.substring(0,split)));
            }
        } catch(Exception ignored) {}
        for(String mount : new String[]{"/storage", "/mnt/media_rw", "/mnt/usb_storage", "/mnt/usb"}) {
            File base=new File(mount);
            File[] children=null; try{children=base.listFiles();}catch(SecurityException ignored){}
            if(children!=null) for(File child:children)
                if(!child.getName().equals("emulated")&&!child.getName().equals("self")&&!child.getName().equals("Android")) addStorageCandidate(found,child);
        }
        addStorageCandidate(found,Environment.getExternalStorageDirectory());
        if(found.isEmpty()) {
            Toast.makeText(this,"Nenhum USB/SD acessível. Verifique se está montado e com permissão.",Toast.LENGTH_LONG).show();return;
        }
        List<File> roots=new ArrayList<>(found.values());
        String[] labels=new String[roots.size()];
        for(int i=0;i<roots.size();i++) labels[i]=roots.get(i).getPath();
        new AlertDialog.Builder(this).setTitle("Armazenamento — escolha o USB / SD")
            .setItems(labels,(d,i)->showDirectDirectory(roots.get(i),roots.get(i)))
            .setNegativeButton("Cancelar",null).show();
    }

    private static boolean fileInside(File root, File child) {
        try {
            String r=root.getCanonicalPath(), c=child.getCanonicalPath();
            return c.equals(r)||c.startsWith(r+File.separator);
        } catch(Exception e) {return false;}
    }

    private void showDirectDirectory(File volume, File dir) {
        if(!fileInside(volume,dir)||!dir.isDirectory()||!dir.canRead()) {
            Toast.makeText(this,"Pasta indisponível.",Toast.LENGTH_SHORT).show();return;
        }
        File[] folders=dir.listFiles(f->f.isDirectory()&&f.canRead()&&!f.getName().startsWith(".")&&
            !f.getName().equalsIgnoreCase("Android")&&fileInside(volume,f));
        if(folders==null)folders=new File[0];
        Arrays.sort(folders,(a,b)->a.getName().compareToIgnoreCase(b.getName()));
        final File[] items=folders;
        String[] names=new String[items.length];
        for(int i=0;i<items.length;i++) names[i]="📁 "+items[i].getName();
        AlertDialog dlg=new AlertDialog.Builder(this).setTitle(dir.getName().isEmpty()?"Armazenamento":dir.getName())
            .setItems(names,(d,i)->showDirectDirectory(volume,items[i]))
            .setPositiveButton("Usar esta pasta",null)
            .setNeutralButton("Voltar",(d,w)->{
                if(dir.equals(volume))showStorageVolumes();
                else {File parent=dir.getParentFile();if(parent!=null&&fileInside(volume,parent))showDirectDirectory(volume,parent);else showStorageVolumes();}
            }).setNegativeButton("Cancelar",null).create();
        dlg.setOnShowListener(d->dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            if(dir.equals(volume)) {Toast.makeText(this,"Abra a subpasta KARAOKÊ, não a raiz do volume.",Toast.LENGTH_LONG).show();return;}
            if(!dir.canWrite()){Toast.makeText(this,"Esta pasta não tem permissão de gravação. Escolha outra pasta ou verifique o USB.",Toast.LENGTH_LONG).show();return;}
            dlg.dismiss();useSelectedRoot(Uri.fromFile(dir));
        }));
        dlg.show();
    }

    private DocumentFile selectedDocument(Uri uri) {
        if(uri==null)return null;
        if("file".equals(uri.getScheme())) {
            if(!hasDirectStoragePermission()||uri.getPath()==null)return null;
            File dir=new File(uri.getPath());
            return dir.isDirectory()&&dir.canRead()?DocumentFile.fromFile(dir):null;
        }
        if("content".equals(uri.getScheme()))return DocumentFile.fromTreeUri(this,uri);
        return null;
    }

    private boolean allowedMediaUri(Uri uri) {
        if(uri==null)return false;
        if("content".equals(uri.getScheme()))return true; // SAF já limita acesso no provedor.
        Uri selected=rootTreeUri;
        return "file".equals(uri.getScheme())&&selected!=null&&"file".equals(selected.getScheme())&&
            uri.getPath()!=null&&selected.getPath()!=null&&fileInside(new File(selected.getPath()), new File(uri.getPath()));
    }

    private void useSelectedRoot(Uri uri) {
        DocumentFile doc=selectedDocument(uri);
        if(doc==null||!doc.exists()||!doc.canRead()||!doc.canWrite()) {
            offerDirectStorage("A pasta selecionada não permite leitura e gravação.");return;
        }
        rootTreeUri=uri;
        getSharedPreferences("karaoke_prefs",MODE_PRIVATE).edit().putString("tree_uri",uri.toString()).apply();
        // Se uma varredura anterior está terminando, solicita nova varredura quando liberar.
        requestScanAfterSelection();
    }

    private void requestScanAfterSelection() {
        if(isFinishing())return;
        if(scanning.get()) {new android.os.Handler(getMainLooper()).postDelayed(this::requestScanAfterSelection,250);return;}
        scanFolderAsync(false);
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
        if (hasFocus) { if (!remoteTextEditing) hideSystemUI(); } else { remoteKeysDown.clear(); if(webView!=null)webView.evaluateJavascript("if(window.vskRemoteCancel)window.vskRemoteCancel();",null); }
    }

    private boolean systemImeVisible() {
        try {
            if(Build.VERSION.SDK_INT>=30) {
                WindowInsets insets=webView.getRootWindowInsets();
                return insets!=null&&insets.isVisible(WindowInsets.Type.ime());
            }
            Rect frame=new Rect();getWindow().getDecorView().getWindowVisibleDisplayFrame(frame);
            return getResources().getDisplayMetrics().heightPixels-frame.bottom>getResources().getDisplayMetrics().heightPixels/5;
        }catch(Exception ignored){return false;}
    }

    private void trackImeVisibility() {
        if(webView==null)return;
        onImeVisibility(systemImeVisible());
    }
    private void onImeVisibility(boolean visible) {
        if(imeWasVisible&&!visible&&remoteTextEditing) {
            remoteTextEditing=false;
            if(webView!=null)webView.evaluateJavascript("if(window.vskImeDismissed)window.vskImeDismissed();",null);
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
            hideSystemUI();
        }
        imeWasVisible=visible;
    }

    private void finishSystemKeyboard() {
        remoteTextEditing=false;
        if(webView!=null) {
            InputMethodManager imm=(InputMethodManager)getSystemService(Context.INPUT_METHOD_SERVICE);
            if(imm!=null)imm.hideSoftInputFromWindow(webView.getWindowToken(),0);
            webView.evaluateJavascript("if(window.vskImeDismissed)window.vskImeDismissed();",null);
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        hideSystemUI();
    }

    private static String remoteKeyName(int kc) {
        if(kc>=KeyEvent.KEYCODE_0&&kc<=KeyEvent.KEYCODE_9)return String.valueOf(kc-KeyEvent.KEYCODE_0);
        if(kc>=KeyEvent.KEYCODE_NUMPAD_0&&kc<=KeyEvent.KEYCODE_NUMPAD_9)return String.valueOf(kc-KeyEvent.KEYCODE_NUMPAD_0);
        switch(kc) {
            case KeyEvent.KEYCODE_DPAD_UP:return "ArrowUp";
            case KeyEvent.KEYCODE_DPAD_DOWN:return "ArrowDown";
            case KeyEvent.KEYCODE_DPAD_LEFT:return "ArrowLeft";
            case KeyEvent.KEYCODE_DPAD_RIGHT:return "ArrowRight";
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_BUTTON_A:return "Enter";
            case KeyEvent.KEYCODE_DEL:return "Backspace";
            case KeyEvent.KEYCODE_ESCAPE:return "Escape";
            default:return null;
        }
    }

    private void deliverRemoteKey(String name,boolean down,boolean repeat) {
        if(webView!=null) webView.evaluateJavascript("if(window.vskRemoteKey)window.vskRemoteKey("+
            JSONObject.quote(name)+","+(down?"'down'":"'up'")+","+repeat+");",null);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if(webView==null)return super.dispatchKeyEvent(event);
        final int kc=event.getKeyCode(), action=event.getAction();
        boolean down=action==KeyEvent.ACTION_DOWN, up=action==KeyEvent.ACTION_UP;
        if(exitDialog!=null&&exitDialog.isShowing())return super.dispatchKeyEvent(event);
        if(kc==KeyEvent.KEYCODE_MEDIA_NEXT||kc==KeyEvent.KEYCODE_MEDIA_STOP||kc==KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
            if(down&&event.getRepeatCount()==0) {
                String key=kc==KeyEvent.KEYCODE_MEDIA_NEXT?"MediaTrackNext":kc==KeyEvent.KEYCODE_MEDIA_STOP?"MediaStop":"MediaPlayPause";
                deliverRemoteKey(key,true,false);
            }
            return true;
        }
        String name=remoteKeyName(kc);
        if(name==null||(!down&&!up))return super.dispatchKeyEvent(event);
        // Uma tecla interceptada sempre tem seu UP consumido, mesmo se abrir o teclado no meio.
        if(up&&remoteKeysDown.remove(kc)){deliverRemoteKey(name,false,false);return true;}
        if(remoteTextEditing||systemImeVisible()) return super.dispatchKeyEvent(event);
        if(down) {
            remoteKeysDown.add(kc);
            deliverRemoteKey(name,true,event.getRepeatCount()>0);
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if(requestCode==REQ_ALL_FILES) {
            if(!waitingDirectPermission)return;
            waitingDirectPermission=false;
            if(hasDirectStoragePermission())showStorageVolumes();
            else Toast.makeText(this,"Permissão USB/SD não concedida.",Toast.LENGTH_LONG).show();
            return;
        }
        if(requestCode!=REQ_FOLDER)return;
        if(resultCode==RESULT_OK && data!=null && data.getData()!=null) {
            Uri uri=data.getData();
            final int flags=data.getFlags()&(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            try{getContentResolver().takePersistableUriPermission(uri,flags);}catch(Exception ignored){}
            useSelectedRoot(uri);
        } else if(isTelevision()&&rootTreeUri==null) {
            offerDirectStorage("Nenhuma pasta foi selecionada.");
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
                traverse(root, root.getName() != null ? root.getName() : "KARAOKE", arr, silent, true);
                if (!selected.equals(rootTreeUri)) return;
                final String json = arr.toString();
                runOnUiThread(() -> {
                    if (webView != null && selected.equals(rootTreeUri)) webView.evaluateJavascript("window.onNativeFolderLoaded(" + json + ", " + silent + ");", null);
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

    private void traverse(DocumentFile dir, String path, JSONArray out, boolean silent, boolean atRoot) throws Exception {
        for (DocumentFile f : dir.listFiles()) {
            String name = f.getName();
            if (name == null) continue;
            String curPath = path + "/" + name;
            if ("file".equals(f.getUri().getScheme())) {
                if (!allowedMediaUri(f.getUri())) continue;
                try { File raw = new File(f.getUri().getPath()); if (!raw.getAbsoluteFile().equals(raw.getCanonicalFile())) continue; } catch(Exception ignored) { continue; }
            }
            if (f.isDirectory()) {
                // As exportações e os históricos não são fontes de metadados nem músicas.
                // Excluir só a pasta reservada, diretamente sob a raiz escolhida.
                if (atRoot && CATALOG_EXPORT_DIR.equalsIgnoreCase(name)) continue;
                traverse(f, curPath, out, silent, false);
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
        if(remoteTextEditing||systemImeVisible()){finishSystemKeyboard();return;}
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

    // Somente o diagnóstico que o próprio app já gera é utilizado.
    // Uma associação de capa online conta como existente, tal como no palco.
    private static final class MissingCover {
        final String code, name, title;
        MissingCover(String code, String name, String title) {
            this.code = code; this.name = name; this.title = title;
        }
        String key() { return code + "|" + normalizeCoverName(name); }
    }

    private static String normalizeCoverName(String value) {
        return Normalizer.normalize(value == null ? "" : value, Normalizer.Form.NFD)
            .replaceAll("\\p{M}+", "").toUpperCase(Locale.ROOT)
            .replaceAll("[^A-Z0-9]+", " ").trim();
    }

    // null significa que não existe um diagnóstico reconhecível; mapa vazio = zero capas faltando.
    private static LinkedHashMap<String, MissingCover> parseMissingCovers(String diagnostic) {
        if (diagnostic == null) return null;
        boolean inSection = false;
        LinkedHashMap<String, MissingCover> out = new LinkedHashMap<>();
        for (String raw : diagnostic.split("\\r?\\n")) {
            String line = raw.trim();
            String section = normalizeCoverName(line);
            if (!inSection) {
                if ("SEM ASSOCIACAO DE CAPA".equals(section)) inSection = true;
                continue;
            }
            if ("SO INDICE ONLINE".equals(section) ||
                "IMAGENS ENCONTRADAS NA PASTA".equals(section) ||
                section.startsWith("ZIPS ENCONTRADOS") || "SEM CODIGO LIVRE".equals(section)) break;
            if (line.isEmpty()) continue;
            // Formato do index 5.4: código | artista | música | caminho relativo.
            String[] cols = line.split("\\s*\\|\\s*", 4);
            if (cols.length < 3 || !cols[0].matches("[0-9]{1,4}")) continue;
            int number;
            try { number = Integer.parseInt(cols[0]); } catch (NumberFormatException e) { continue; }
            if (number < 1 || number > 9999) continue;
            String code = String.format(Locale.ROOT, "%04d", number);
            String name = cols[1].trim();
            if (name.isEmpty()) name = "ARTISTA DESCONHECIDO";
            MissingCover cover = new MissingCover(code, name, cols[2].trim());
            if (!out.containsKey(cover.key())) out.put(cover.key(), cover);
        }
        return inSection ? out : null;
    }

    private static boolean unknownCoverArtist(String value) {
        String n = normalizeCoverName(value);
        return n.isEmpty() || n.equals("ARTISTA DESCONHECIDO") || n.equals("DESCONHECIDO") ||
            n.equals("SEM ARTISTA") || n.equals("UNKNOWN") || n.equals("KARAOKE") || n.equals("MUSICAS");
    }

    // TXT diretamente compatível com o buscador: ARTISTA | 0001, 0002.
    // Faixas sem cantor identificado ficam em linhas individuais, com título para conferência.
    private static String formatMissingCovers(Iterable<MissingCover> covers) {
        LinkedHashMap<String, String> display = new LinkedHashMap<>();
        LinkedHashMap<String, TreeSet<String>> groups = new LinkedHashMap<>();
        List<String> unknown = new ArrayList<>();
        for (MissingCover cover : covers) {
            if (unknownCoverArtist(cover.name)) {
                unknown.add(cover.code + " | ARTISTA DESCONHECIDO | " + cover.title);
                continue;
            }
            String key = normalizeCoverName(cover.name);
            if (!display.containsKey(key)) display.put(key, cover.name);
            if (!groups.containsKey(key)) groups.put(key, new TreeSet<String>());
            groups.get(key).add(cover.code);
        }
        StringBuilder out = new StringBuilder();
        for (Map.Entry<String, TreeSet<String>> entry : groups.entrySet()) {
            out.append(display.get(entry.getKey())).append(" | ");
            boolean first = true;
            for (String code : entry.getValue()) {
                if (!first) out.append(", ");
                out.append(code);
                first = false;
            }
            out.append('\n');
        }
        for (String line : unknown) out.append(line).append('\n');
        if (out.length() == 0) out.append("# NENHUMA CAPA FALTANDO NESTA LISTA\n");
        return out.toString();
    }

    private String readExportText(DocumentFile folder, String name) throws Exception {
        DocumentFile doc = folder.findFile(name);
        if (doc == null) return null;
        if (!doc.isFile() || !doc.canRead()) throw new IllegalStateException("Arquivo inacessível: " + name);
        return new String(readLimited(getContentResolver().openInputStream(doc.getUri()), JSON_LIMIT),
            StandardCharsets.UTF_8);
    }

    private void writeExportText(Uri selected, DocumentFile folder, String filename, String content) throws Exception {
        if (!selected.equals(rootTreeUri)) throw new IllegalStateException("Pasta alterada durante exportação");
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > JSON_LIMIT) throw new IllegalArgumentException("Arquivo excede limite: " + filename);
        if ("file".equals(folder.getUri().getScheme())) {
            File parent=new File(folder.getUri().getPath()), targetFile=new File(parent,filename);
            if(!fileInside(parent,targetFile)||!selected.equals(rootTreeUri))throw new IllegalStateException("Destino inválido");
            try(FileOutputStream fos=new FileOutputStream(targetFile,false)){fos.write(bytes);fos.flush();}
            return;
        }
        DocumentFile target = folder.findFile(filename);
        if (target == null) {
            target = folder.createFile(filename.endsWith(".json") ? "application/json" : "text/plain", filename);
        }
        if (target == null || !target.isFile() || !target.canWrite()) {
            throw new IllegalStateException("Não foi possível criar: " + filename);
        }
        if (!selected.equals(rootTreeUri)) throw new IllegalStateException("Pasta alterada durante exportação");
        OutputStream stream;
        try { stream = getContentResolver().openOutputStream(target.getUri(), "wt"); }
        catch (Exception unsupported) { stream = getContentResolver().openOutputStream(target.getUri(), "rwt"); }
        if (stream == null) throw new IllegalStateException("Não foi possível gravar: " + filename);
        try (OutputStream os = stream) { os.write(bytes); os.flush(); }
    }

    private static String timestampedName(String name, String stamp) {
        int dot = name.lastIndexOf('.');
        return name.substring(0, dot) + "_" + stamp + name.substring(dot);
    }

    private boolean writeCatalogExportBatch(Uri selected, LinkedHashMap<String, String> batch) throws Exception {
        if (!selected.equals(rootTreeUri) || batch.size() != CATALOG_EXPORT_FILES.length) return false;
        DocumentFile root = selectedDocument(selected);
        if (root == null || !root.exists() || !root.isDirectory() || !root.canWrite()) return false;
        DocumentFile folder = root.findFile(CATALOG_EXPORT_DIR);
        if (folder == null) folder = root.createDirectory(CATALOG_EXPORT_DIR);
        if (folder == null || !folder.isDirectory() || !folder.canWrite()) return false;

        String oldList = readExportText(folder, "lista_atualizada.txt");
        String oldDiagnostic = readExportText(folder, "diagnostico_capas.txt");
        String diagnostic = batch.get("diagnostico_capas.txt");
        LinkedHashMap<String, MissingCover> current = parseMissingCovers(diagnostic);
        if (current == null) throw new IllegalArgumentException("Diagnóstico de capas não reconhecido");
        LinkedHashMap<String, MissingCover> previous = parseMissingCovers(oldDiagnostic);
        String currentList = batch.get("lista_atualizada.txt");

        // Verifica que os JSON do lote são válidos antes de gravar qualquer arquivo.
        if (new JSONObject(batch.get("catalogo_pendente.json")).optJSONArray("songs") == null ||
            new JSONObject(batch.get("cantores_pendente.json")).optJSONArray("artists") == null) {
            throw new IllegalArgumentException("Lote de catálogo inválido");
        }
        boolean complete = folder.findFile("catalogo_pendente.json") != null &&
            folder.findFile("cantores_pendente.json") != null &&
            folder.findFile(MISSING_NEW_FILE) != null && folder.findFile(MISSING_ALL_FILE) != null;
        // Não gerar históricos a cada varredura automática de uma pasta idêntica.
        // O updatedAt do JSON sozinho não constitui uma alteração de catálogo.
        if (complete && currentList.equals(oldList) && diagnostic.equals(oldDiagnostic)) return true;

        List<MissingCover> added = new ArrayList<>();
        for (Map.Entry<String, MissingCover> entry : current.entrySet()) {
            if (previous == null || !previous.containsKey(entry.getKey())) added.add(entry.getValue());
        }

        LinkedHashMap<String, String> files = new LinkedHashMap<>(batch);
        files.put(MISSING_NEW_FILE, formatMissingCovers(added));
        files.put(MISSING_ALL_FILE, formatMissingCovers(current.values()));

        // Hora local do aparelho; sem dois-pontos para funcionar em Android/Windows.
        String base = new SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.ROOT).format(new Date());
        String stamp = base;
        int suffix = 1;
        // Nunca sobrescrever um histórico já existente, nem se duas exportações
        // acontecerem no mesmo segundo, nem se uma anterior estiver incompleta.
        while (true) {
            boolean taken = false;
            for (String name : files.keySet()) {
                if (folder.findFile(timestampedName(name, stamp)) != null) { taken = true; break; }
            }
            if (!taken) break;
            stamp = base + "_" + (++suffix);
        }
        // Primeiro registra o histórico; os arquivos fixos são mantidos para
        // compatibilidade com o HTML e scripts já existentes.
        List<String> created = new ArrayList<>();
        try {
            for (Map.Entry<String, String> file : files.entrySet()) {
                String name = timestampedName(file.getKey(), stamp);
                created.add(name);
                writeExportText(selected, folder, name, file.getValue());
            }
        } catch (Exception fail) {
            // Somente arquivos novos deste próprio lote, nunca históricos antigos.
            for (String name : created) {
                try {
                    DocumentFile item = folder.findFile(name);
                    if (item != null) item.delete();
                } catch (Exception ignored) {}
            }
            throw fail;
        }
        // O diagnóstico fixo é gravado por último: ele é a referência para a
        // próxima diferença e só avança depois que os novos TXT foram salvos.
        for (Map.Entry<String, String> file : files.entrySet()) {
            if (!"diagnostico_capas.txt".equals(file.getKey())) {
                writeExportText(selected, folder, file.getKey(), file.getValue());
            }
        }
        writeExportText(selected, folder, "diagnostico_capas.txt", diagnostic);
        return true;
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
        @JavascriptInterface public String readLocalCatalogExport() {
            try {
                Uri selected=rootTreeUri;
                DocumentFile root=selectedDocument(selected);
                if(root==null)return "";
                DocumentFile folder=root.findFile(CATALOG_EXPORT_DIR);
                if(folder==null||!folder.isDirectory())return "";
                String raw=readExportText(folder,"catalogo_pendente.json");
                if(raw==null||!selected.equals(rootTreeUri))return "";
                JSONObject obj=new JSONObject(raw);
                return obj.optJSONArray("songs")!=null ? raw : "";
            } catch(Exception e){return "";}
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
        // A chamada do index.html 5.4 envia os quatro arquivos nesta ordem.
        // O lote é reunido para que todos os históricos usem a mesma data e hora.
        private Uri exportBatchRoot;
        private final LinkedHashMap<String, String> exportBatch = new LinkedHashMap<>();

        @JavascriptInterface
        public synchronized boolean saveText(String filename, String content) {
            final Uri selected = rootTreeUri;
            final int pos = Arrays.asList(CATALOG_EXPORT_FILES).indexOf(filename);
            if (pos < 0 || content == null || selected == null ||
                content.getBytes(StandardCharsets.UTF_8).length > JSON_LIMIT) return false;
            if (pos == 0) {
                exportBatch.clear();
                exportBatchRoot = selected;
            }
            if (!selected.equals(exportBatchRoot) || exportBatch.size() != pos) {
                exportBatch.clear();
                exportBatchRoot = null;
                return false;
            }
            exportBatch.put(filename, content);
            if (pos < CATALOG_EXPORT_FILES.length - 1) return true;
            try {
                return writeCatalogExportBatch(selected, exportBatch);
            } catch (Exception e) {
                android.util.Log.w("VideokeShow", "Falha ao exportar catálogo", e);
                return false;
            } finally {
                exportBatch.clear();
                exportBatchRoot = null;
            }
        }

        @JavascriptInterface public String getDeviceKind() { return isTelevision() ? "tv" : "phone"; }

        @JavascriptInterface public void setRemoteTextEditing(boolean active) { remoteTextEditing=active; }

        @JavascriptInterface public void showSystemKeyboard() {
            runOnUiThread(()->{
                if(webView==null)return;
                remoteTextEditing=true;
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
                getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
                webView.requestFocus();
                webView.postDelayed(()->{
                    if(webView==null||!remoteTextEditing)return;
                    InputMethodManager imm=(InputMethodManager)getSystemService(Context.INPUT_METHOD_SERVICE);
                    if(imm!=null)imm.showSoftInput(webView,InputMethodManager.SHOW_IMPLICIT);
                },120);
            });
        }

        @JavascriptInterface public void hideSystemKeyboard() { runOnUiThread(()->{
            remoteTextEditing=false;
            if(webView!=null){InputMethodManager imm=(InputMethodManager)getSystemService(Context.INPUT_METHOD_SERVICE);if(imm!=null)imm.hideSoftInputFromWindow(webView.getWindowToken(),0);}
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
            hideSystemUI();
        }); }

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
            if(!allowedMediaUri(Uri.parse(uriStr)))return "";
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
            if(!allowedMediaUri(Uri.parse(uriStr)))return "";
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
                DocumentFile root = selectedDocument(rootTreeUri);
                if (root == null) return false;
                if("file".equals(root.getUri().getScheme())) {
                    File dir=new File(root.getUri().getPath()), file=new File(dir,"lista.txt");
                    if(!fileInside(dir,file))return false;
                    try(FileOutputStream out=new FileOutputStream(file,false)){out.write(content.getBytes(StandardCharsets.UTF_8));out.flush();}
                    return true;
                }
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
                Uri uri=Uri.parse(uriStr);
                if(!allowedMediaUri(uri))return false;
                DocumentFile df = "file".equals(uri.getScheme()) ? DocumentFile.fromFile(new File(uri.getPath())) : DocumentFile.fromSingleUri(MainActivity.this, uri);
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
                if (!allowedMediaUri(uri)) return "";
                byte[] data = readLimited(getContentResolver().openInputStream(uri), COVER_LIMIT);
                return imageData("local", data);
            } catch (Exception e) { return ""; }
        }
    }
}
