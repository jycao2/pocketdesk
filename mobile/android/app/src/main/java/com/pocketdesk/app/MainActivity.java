package com.pocketdesk.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.BroadcastReceiver;
import android.content.ContentValues;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Base64;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.webkit.DownloadListener;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.ArrayAdapter;
import android.widget.AdapterView;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MainActivity extends Activity {

    private static final String PREF = "pocketdesk";
    private static final String KEY_ADDR = "address";
    private static final String KEY_ADDR_LAN = "address_lan";
    private static final String KEY_ADDR_WAN = "address_wan";
    private static final String KEY_MODE = "mode";
    private static final String MAGIC = "POCKETDESK_DISCOVER";
    private static final int DISCOVERY_PORT = 8790;
    private static final int REQ_FILE_CHOOSER = 7001;
    private static final int REQ_CAMERA = 7002;
    private static final int REQ_TRANSFER_FILE = 7003;
    private static final int REQ_TRANSFER_PERMS = 7004;
    private static final String SCAN_PAGE = "file:///android_asset/scanner.html";

    private SharedPreferences prefs;
    private final Handler main = new Handler(Looper.getMainLooper());

    private LinearLayout navShell;
    private ScrollView homePanel;
    private ScrollView mePanel;
    private ScrollView addPanel;
    private LinearLayout deviceList;
    private TextView deviceEmpty;
    private TextView fabBtn;
    private Button navHomeBtn;
    private Button navMeBtn;
    private TextView myVersion;
    private TextView versionAction;
    private TextView cacheSizeText;
    private LinearLayout webPanel;
    private FrameLayout transferPanel;
    private View transferHomeView;
    private View transferTextView;
    private View transferHistoryView;
    private LinearLayout transferActions;
    private LinearLayout transferDeviceList;
    private TextView transferDeviceEmpty;
    private TextView transferScanHint;
    private View radarPulse;
    private ProgressBar radarProgress;
    private TextView transferTextTarget;
    private EditText transferTextInput;
    private Button transferTextSendBtn;
    private TextView transferTextStatus;
    private LinearLayout transferHistoryList;
    private TextView transferHistoryEmpty;
    private LinearLayout transferDeleteBar;
    private Button transferDeleteBtn;
    private String selectedTransferDevice = null;   // "名称|ip:port"
    private Uri pendingTransferUri = null;
    private String pendingTransferName = null;
    private long pendingTransferSize = 0;
    private boolean historyMultiMode = false;
    private final java.util.Set<Integer> historySelected = new java.util.HashSet<>();
    private boolean transferReceiverRegistered = false;
    private final BroadcastReceiver transferOfferReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            try {
                showReceiveDialog(intent.getStringExtra("token"),
                        intent.getStringExtra("name"), intent.getStringExtra("size"),
                        intent.getStringExtra("from"), intent.getStringExtra("kind"));
            } catch (Throwable ignore) { }
        }
    };
    private final BroadcastReceiver transferTextReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            try {
                showTextViewDialog(intent.getStringExtra("text"), intent.getStringExtra("from"));
            } catch (Throwable ignore) { }
        }
    };
    private boolean transferTextReceiverRegistered = false;
    private EditText addressEdit;
    private Spinner deviceSpinner;
    private ProgressBar discoverProgress;
    private TextView statusText;
    private TextView modeHint;
    private Button modeLanBtn;
    private Button modeWanBtn;
    private WebView webView;
    private String currentUrl = "";
    /** 连接模式：lan = 局域网（默认），wan = 公网（IPv6 直连）。 */
    private String mode = "lan";
    private ValueCallback<Uri[]> fileChooserCallback;

    private static final String KEY_DEVICES = "devices_json";
    private static final String GH_RELEASE_API =
            "https://api.github.com/repos/jycao2/pocketdesk/releases/latest";
    /** atom 兜底源：不走 API 配额，API 匿名额度 60 次/小时/IP 很容易被共享出口耗尽。 */
    private static final String GH_RELEASE_ATOM =
            "https://github.com/jycao2/pocketdesk/releases.atom";
    private boolean ghChecking = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        prefs = getSharedPreferences(PREF, MODE_PRIVATE);
        navShell = findViewById(R.id.navShell);
        homePanel = findViewById(R.id.homePanel);
        mePanel = findViewById(R.id.mePanel);
        addPanel = findViewById(R.id.addPanel);
        deviceList = findViewById(R.id.deviceList);
        deviceEmpty = findViewById(R.id.deviceEmpty);
        fabBtn = findViewById(R.id.fabBtn);
        navHomeBtn = findViewById(R.id.navHome);
        navMeBtn = findViewById(R.id.navMe);
        myVersion = findViewById(R.id.myVersion);
        versionAction = findViewById(R.id.versionAction);
        cacheSizeText = findViewById(R.id.cacheSizeText);
        webPanel = findViewById(R.id.webPanel);
        transferPanel = findViewById(R.id.transferPanel);
        transferHomeView = findViewById(R.id.transferHomeView);
        transferTextView = findViewById(R.id.transferTextView);
        transferHistoryView = findViewById(R.id.transferHistoryView);
        transferActions = findViewById(R.id.transferActions);
        transferDeviceList = findViewById(R.id.transferDeviceList);
        transferDeviceEmpty = findViewById(R.id.transferDeviceEmpty);
        transferScanHint = findViewById(R.id.transferScanHint);
        radarPulse = findViewById(R.id.radarPulse);
        radarProgress = findViewById(R.id.radarProgress);
        transferTextTarget = findViewById(R.id.transferTextTarget);
        transferTextInput = findViewById(R.id.transferTextInput);
        transferTextSendBtn = findViewById(R.id.transferTextSendBtn);
        transferTextStatus = findViewById(R.id.transferTextStatus);
        transferHistoryList = findViewById(R.id.transferHistoryList);
        transferHistoryEmpty = findViewById(R.id.transferHistoryEmpty);
        transferDeleteBar = findViewById(R.id.transferDeleteBar);
        addressEdit = findViewById(R.id.addressEdit);
        deviceSpinner = findViewById(R.id.deviceSpinner);
        discoverProgress = findViewById(R.id.discoverProgress);
        statusText = findViewById(R.id.statusText);
        modeHint = findViewById(R.id.modeHint);
        modeLanBtn = findViewById(R.id.modeLanBtn);
        modeWanBtn = findViewById(R.id.modeWanBtn);
        webView = findViewById(R.id.webView);

        // 自动发现列表选中某台电脑后，把地址填进下方手动输入框
        deviceSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (deviceSpinner.getVisibility() == android.view.View.VISIBLE) {
                    Object item = parent.getItemAtPosition(position);
                    if (item != null) {
                        addressEdit.setText(String.valueOf(item));
                    }
                }
            }
            @Override
            public void onNothingSelected(AdapterView<?> parent) { }
        });

        // 迁移旧版本保存的地址到局域网槽位
        String legacy = prefs.getString(KEY_ADDR, "");
        if (!TextUtils.isEmpty(legacy)
                && TextUtils.isEmpty(prefs.getString(KEY_ADDR_LAN, ""))) {
            prefs.edit().putString(KEY_ADDR_LAN, legacy).apply();
        }

        setupWebView();
        modeLanBtn.setOnClickListener(v -> switchMode("lan"));
        modeWanBtn.setOnClickListener(v -> switchMode("wan"));
        findViewById(R.id.connectBtn).setOnClickListener(v -> connect());
        findViewById(R.id.scanBtn).setOnClickListener(v -> startScan());
        findViewById(R.id.discoverBtn).setOnClickListener(v -> discover());
        findViewById(R.id.backBtn).setOnClickListener(v -> showHome());
        findViewById(R.id.refreshBtn).setOnClickListener(v -> webView.reload());
        // 首页 / 我的 / 添加设备
        findViewById(R.id.fabBtn).setOnClickListener(v -> showAdd());
        findViewById(R.id.addBackBtn).setOnClickListener(v -> showHome());
        navHomeBtn.setOnClickListener(v -> showNav("home"));
        navMeBtn.setOnClickListener(v -> showNav("me"));
        findViewById(R.id.versionRow).setOnClickListener(v -> checkGithubUpdate(true));
        findViewById(R.id.clearCacheRow).setOnClickListener(v -> confirmClearCache());
        // 局域网互传（AirDrop 风格）
        findViewById(R.id.transferRow).setOnClickListener(v -> showTransfer());
        findViewById(R.id.transferBackBtn).setOnClickListener(v -> showNav("me"));
        findViewById(R.id.transferHistoryBtn).setOnClickListener(v -> showTransferHistory());
        findViewById(R.id.transferTextBtn).setOnClickListener(v -> showTransferText());
        findViewById(R.id.transferFileBtn).setOnClickListener(v -> pickTransferFile());
        findViewById(R.id.transferTextBackBtn).setOnClickListener(v -> showTransferHome());
        findViewById(R.id.transferTextSendBtn).setOnClickListener(v -> sendTransferText());
        findViewById(R.id.transferHistoryBackBtn).setOnClickListener(v -> showTransferHome());
        findViewById(R.id.transferMultiBtn).setOnClickListener(v -> toggleHistoryMulti());
        findViewById(R.id.transferCancelMultiBtn).setOnClickListener(v -> cancelHistoryMulti());
        transferDeleteBtn = findViewById(R.id.transferDeleteBtn);
        transferDeleteBtn.setOnClickListener(v -> deleteSelectedHistory());
        applyMode(prefs.getString(KEY_MODE, "lan"));
        showNav("home");
        startTransferService();
        // 从通知点击进来：弹出接收确认
        handleTransferIntent(getIntent());
        // 启动后静默检查一次 GitHub 新版本（失败不打扰）
        main.postDelayed(() -> checkGithubUpdate(false), 3500);
    }

    /** 切换连接模式（局域网 / 公网），两种模式各自记住上次的地址。 */
    private void switchMode(String newMode) {
        if (newMode.equals(mode)) return;
        // 把当前输入框里的地址存回旧模式
        prefs.edit().putString("lan".equals(mode) ? KEY_ADDR_LAN : KEY_ADDR_WAN,
                addressEdit.getText().toString().trim()).apply();
        applyMode(newMode);
    }

    private void applyMode(String newMode) {
        mode = "wan".equals(newMode) ? "wan" : "lan";
        prefs.edit().putString(KEY_MODE, mode).apply();
        boolean wan = "wan".equals(mode);

        modeLanBtn.setBackgroundResource(wan
                ? R.drawable.btn_secondary : R.drawable.btn_primary);
        modeLanBtn.setTextColor(wan ? 0xFFFFFFFF : 0xFF07101E);
        modeWanBtn.setBackgroundResource(wan
                ? R.drawable.btn_primary : R.drawable.btn_secondary);
        modeWanBtn.setTextColor(wan ? 0xFF07101E : 0xFFFFFFFF);

        deviceSpinner.setVisibility(android.view.View.GONE);
        discoverBtn().setVisibility(wan ? android.view.View.GONE : android.view.View.VISIBLE);

        if (wan) {
            modeHint.setText("在外网/流量下连接家中的电脑：在电脑端「连接与安全」页复制带「公网」标记的 IPv6 地址，粘贴到下方。地址变更后需重新复制。");
            addressEdit.setHint("粘贴公网地址，如 http://[2409:..]:8788");
            statusText.setText("首次连接需在电脑窗口查看 6 位配对码。\n公网模式：手机使用移动流量（需支持 IPv6），电脑端服务保持运行。");
        } else {
            modeHint.setText("电脑和手机连同一个 Wi-Fi，点「自动发现」即可找到电脑。");
            addressEdit.setHint("例如 http://192.168.1.10:8788");
            statusText.setText("首次连接需在电脑窗口查看 6 位配对码。\n手机与电脑必须连接同一个 Wi-Fi。");
        }

        String saved = prefs.getString(wan ? KEY_ADDR_WAN : KEY_ADDR_LAN, "");
        addressEdit.setText("");  // 输入框默认留空，选择自动发现结果或手动填写
        if (!TextUtils.isEmpty(saved)) {
            statusText.append("\n上次连接：" + saved);
        }
    }

    private Button discoverBtn() {
        return findViewById(R.id.discoverBtn);
    }

    private void setupWebView() {
        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        s.setCacheMode(WebSettings.LOAD_NO_CACHE);
        webView.setBackgroundColor(0x0a0f1c);
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (request == null || !request.isForMainFrame()) {
                    return;  // 子资源失败不打扰
                }
                String target = currentUrl != null ? currentUrl : String.valueOf(request.getUrl());
                String safe = target.replace("'", "\\'");
                String html = "<!doctype html><html><head><meta charset='utf-8'>"
                        + "<meta name='viewport' content='width=device-width,initial-scale=1,viewport-fit=cover'>"
                        + "<style>body{margin:0;height:100vh;background:#0a0f1c;color:#dbe6ff;"
                        + "font-family:-apple-system,'PingFang SC','Microsoft YaHei',sans-serif;"
                        + "display:flex;align-items:center;justify-content:center}"
                        + ".c{text-align:center;padding:32px}"
                        + ".ic{width:64px;height:64px;margin:0 auto 18px;border-radius:18px;"
                        + "background:rgba(251,113,133,.12);border:1px solid rgba(251,113,133,.45);"
                        + "position:relative}"
                        + ".ic:before{content:'!';position:absolute;left:50%;top:50%;"
                        + "transform:translate(-50%,-52%);color:#fb7185;font-size:34px;font-weight:800}"
                        + ".h{font-size:17px;font-weight:700;margin-bottom:10px}"
                        + ".p{font-size:13px;color:#8b9ab8;line-height:1.9;margin-bottom:24px}"
                        + "button{min-width:160px;height:44px;border-radius:13px;border:0;color:#fff;"
                        + "font-size:14px;font-weight:700;"
                        + "background:linear-gradient(135deg,#4d6bff,#7c6cff)}"
                        + "</style></head><body><div class='c'>"
                        + "<div class='ic'></div><div class='h'>连接不上电脑</div>"
                        + "<div class='p'>请确认电脑端服务已启动、防火墙已放行<br>"
                        + "公网模式需电脑所在宽带支持 IPv6<br>连Wi-Fi时手机需与电脑同一网络</div>"
                        + "<button onclick=\"location.href='" + safe + "'\">重新连接</button>"
                        + "</div></body></html>";
                view.loadDataWithBaseURL(null, html, "text/html", "utf-8", null);
                Toast.makeText(MainActivity.this, "连接失败，请检查电脑端服务是否启动", Toast.LENGTH_LONG).show();
            }

            @Override
            public void onReceivedError(WebView view, int errorCode, String description,
                                        String failingUrl) {
                // API < 23（Android 5.x）走这个老重载，同样给出错误页，避免白屏
                super.onReceivedError(view, errorCode, description, failingUrl);
                if (!failingUrl.equals(currentUrl)) {
                    return;  // 子资源失败不打扰
                }
                String safe = failingUrl.replace("'", "\\'");
                String html = "<!doctype html><html><head><meta charset='utf-8'>"
                        + "<meta name='viewport' content='width=device-width,initial-scale=1'>"
                        + "<style>body{margin:0;height:100vh;background:#0a0f1c;color:#dbe6ff;"
                        + "font-family:sans-serif;display:flex;align-items:center;justify-content:center}"
                        + ".c{text-align:center;padding:32px}"
                        + ".h{font-size:17px;font-weight:700;margin-bottom:10px}"
                        + ".p{font-size:13px;color:#8b9ab8;line-height:1.9;margin-bottom:24px}"
                        + "button{min-width:160px;height:44px;border-radius:13px;border:0;color:#fff;"
                        + "font-size:14px;font-weight:700;"
                        + "background:linear-gradient(135deg,#4d6bff,#7c6cff)}"
                        + "</style></head><body><div class='c'>"
                        + "<div class='h'>连接不上电脑</div>"
                        + "<div class='p'>请确认电脑端服务已启动、防火墙已放行<br>"
                        + "公网模式需电脑所在宽带支持 IPv6</div>"
                        + "<button onclick=\"location.href='" + safe + "'\">重新连接</button>"
                        + "</div></body></html>";
                view.loadDataWithBaseURL(null, html, "text/html", "utf-8", null);
            }
        });
        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onPermissionRequest(android.webkit.PermissionRequest request) {
                // 扫码页需要摄像头（getUserMedia）；回调已在 UI 线程，立即授予
                request.grant(request.getResources());
            }

            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                             FileChooserParams params) {
                if (fileChooserCallback != null) {
                    fileChooserCallback.onReceiveValue(null);
                }
                fileChooserCallback = callback;
                Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("*/*");
                intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                try {
                    startActivityForResult(
                            Intent.createChooser(intent, "选择要上传的文件"), REQ_FILE_CHOOSER);
                } catch (android.content.ActivityNotFoundException e) {
                    fileChooserCallback = null;
                    Toast.makeText(MainActivity.this, "没有可用的文件选择器", Toast.LENGTH_SHORT).show();
                    return false;
                }
                return true;
            }
        });
        webView.setDownloadListener((url, userAgent, contentDisposition, mimetype, contentLength) -> {
            if (url.startsWith("data:")) {
                saveDataUrlToGallery(url);
            }
        });
        webView.addJavascriptInterface(new JsBridge(), "PocketDeskNative");
    }

    /** 截屏「保存到手机」：data:URL → 相册 Pictures/PocketDesk。 */
    private void saveDataUrlToGallery(String url) {
        try {
            String mime = "image/jpeg";
            int semi = url.indexOf(';');
            if (url.startsWith("data:") && semi > 5 && url.substring(5, semi).contains("/")) {
                mime = url.substring(5, semi);
            }
            String ext = mime.contains("png") ? ".png" : ".jpg";
            String b64 = url.substring(url.indexOf(',') + 1);
            byte[] bytes = Base64.decode(b64, Base64.DEFAULT);
            String name = "PocketDesk_"
                    + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.CHINA).format(new Date())
                    + ext;
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Images.Media.DISPLAY_NAME, name);
            cv.put(MediaStore.Images.Media.MIME_TYPE, mime);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                cv.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/PocketDesk");
            }
            Uri uri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
            if (uri == null) throw new IOException("无法创建相册文件");
            try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                if (os == null) throw new IOException("无法写入相册");
                os.write(bytes);
            }
            Toast.makeText(this, "已保存到相册 Pictures/PocketDesk/" + name, Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            Toast.makeText(this, "保存失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQ_FILE_CHOOSER && fileChooserCallback != null) {
            Uri[] uris = null;
            if (resultCode == RESULT_OK && data != null) {
                // 多选时结果在 ClipData 里，单选在 getData()；只处理 getData 会丢掉多选结果
                if (data.getClipData() != null) {
                    int n = data.getClipData().getItemCount();
                    uris = new Uri[n];
                    for (int i = 0; i < n; i++) {
                        uris[i] = data.getClipData().getItemAt(i).getUri();
                    }
                } else if (data.getData() != null) {
                    uris = new Uri[]{data.getData()};
                }
            }
            fileChooserCallback.onReceiveValue(uris);
            fileChooserCallback = null;
        } else if (requestCode == REQ_TRANSFER_FILE && resultCode == RESULT_OK && data != null) {
            Uri u = data.getData();
            if (u != null) {
                if (selectedTransferDevice == null) {
                    toast("请先在附近设备里点选一台设备");
                    return;
                }
                pendingTransferUri = u;
                String display = null;
                long sz = 0;
                Cursor cur = getContentResolver().query(u, null, null, null, null);
                if (cur != null) {
                    try {
                        if (cur.moveToFirst()) {
                            int ni = cur.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                            int si = cur.getColumnIndex(android.provider.OpenableColumns.SIZE);
                            if (ni >= 0) display = cur.getString(ni);
                            if (si >= 0) sz = cur.getLong(si);
                        }
                    } finally {
                        cur.close();
                    }
                }
                pendingTransferName = display == null ? "文件" : display;
                pendingTransferSize = sz;
                sendTransferFile();
            }
        } else {
            super.onActivityResult(requestCode, resultCode, data);
        }
    }

    /** WebView 内的全屏按钮调用：真正隐藏系统状态栏与导航栏。 */
    public class JsBridge {
        @JavascriptInterface
        public void fullscreen(boolean on) {
            main.post(() -> applyImmersiveMode(on));
        }

        /** 当前 APK 版本名（用于更新检查比对）。 */
        @JavascriptInterface
        public String getAppVersion() {
            return appVersion();
        }

        /** 应用内更新：经电脑代理下载 APK（系统通知栏显示进度），完成后弹安装。 */
        @JavascriptInterface
        public boolean installUpdate(String url) {
            return main.post(() -> startUpdateDownload(url));
        }

        /** 网页控制应用内顶栏（返回/刷新）显隐，如配对页全屏沉浸。 */
        @JavascriptInterface
        public void topBar(boolean on) {
            main.post(() -> findViewById(R.id.topBar)
                    .setVisibility(on ? View.VISIBLE : View.GONE));
        }

        /** 全屏页横竖屏切换：landscape / portrait / auto */
        @JavascriptInterface
        public void orientation(String mode) {
            main.post(() -> {
                if ("landscape".equals(mode)) {
                    setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
                } else if ("portrait".equals(mode)) {
                    setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT);
                } else {
                    setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
                }
            });
        }

        /** 扫码页识别成功：回传二维码内容（PC 地址） */
        @JavascriptInterface
        public void scanResult(String text) {
            main.post(() -> handleScanResult(text));
        }

        /** 扫码页取消：回到添加设备页 */
        @JavascriptInterface
        public void closeScanner() {
            main.post(() -> showAdd());
        }

        /** 网页连上电脑后回传电脑名：首页设备列表的显示名（addr=当前页 origin）。 */
        @JavascriptInterface
        public void saveDevice(String addr, String name) {
            main.post(() -> {
                String a = addr == null ? "" : addr.trim();
                if (!a.startsWith("http")) {
                    a = currentUrl;  // origin 拿不到时用当前页地址兜底
                }
                String u = normalizeUrl(a);
                if (u == null || u.startsWith("file:")) return;
                MainActivity.this.saveDevice(u, TextUtils.isEmpty(name) ? null : name.trim(),
                        u.contains("[") ? "wan" : "lan");
            });
        }
    }

    // ---------------- 应用内更新：DownloadManager 下载 + FileProvider 安装 ----------------

    private long updateDownloadId = -1;
    private String updateFileName = null;
    private boolean updateReceiverRegistered = false;
    private final BroadcastReceiver updateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            // 广播里抛出的任何异常都会直接干掉进程（用户侧表现就是「点更新后闪退」），全部兜住
            try {
                onDownloadFinished(intent);
            } catch (Throwable t) {
                toast("更新包处理失败：" + t.getMessage());
            }
        }
    };

    private File pendingApk = null;

    private void onDownloadFinished(Intent intent) {
        long id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1);
        if (id != updateDownloadId) {
            return;
        }
        DownloadManager dm = (DownloadManager) getSystemService(DOWNLOAD_SERVICE);
        if (dm == null) {
            toast("系统下载服务不可用，请稍后重试");
            return;
        }
        boolean ok = false;
        String reason = "";
        Cursor c = dm.query(new DownloadManager.Query().setFilterById(id));
        if (c != null) {
            try {
                if (c.moveToFirst()) {
                    int status = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
                    ok = status == DownloadManager.STATUS_SUCCESSFUL;
                    if (!ok) {
                        int code = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON));
                        reason = "错误码 " + code;
                    }
                }
            } finally {
                c.close();
            }
        }
        File dir = getExternalFilesDir("update");
        File apk = new File(dir == null ? getFilesDir() : dir,
                updateFileName == null ? "PocketDesk-update.apk" : updateFileName);
        if (ok && apk.exists() && apk.length() > 0) {
            ulog("download ok, apk=" + apk.getAbsolutePath() + " size=" + apk.length());
            toast("更新包下载完成，正在启动安装…");
            installApk(apk);
        } else {
            ulog("download failed: " + reason);
            toast("更新包下载失败（" + reason + "），请稍后重试");
        }
    }

    /** 通过系统 DownloadManager 下载更新包（通知栏自带进度条）。任何异常都只提示，不闪退。 */
    private void startUpdateDownload(String url) {
        ulog("start url=" + url);
        try {
            String abs = absolutize(url);
            if (abs == null) {
                ulog("bad url, webView=" + (webView == null ? "null" : webView.getUrl()));
                toast("更新地址无效，请重试");
                return;
            }
            ulog("absolute url=" + abs);
            registerUpdateReceiver();
            String fileName = desiredFileName(abs);
            updateFileName = fileName;
            DownloadManager dm = (DownloadManager) getSystemService(DOWNLOAD_SERVICE);
            if (dm == null) {
                toast("系统下载服务不可用，请稍后重试");
                return;
            }
            DownloadManager.Request req = new DownloadManager.Request(Uri.parse(abs));
            req.setTitle("PocketDesk 更新包");
            req.setDescription("下载完成后将提示安装新版本");
            req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            req.setDestinationInExternalFilesDir(this, "update", fileName);
            updateDownloadId = dm.enqueue(req);
            ulog("enqueued id=" + updateDownloadId + " file=" + fileName);
            toast("开始下载更新，可在通知栏查看进度");
        } catch (Throwable t) {
            updateDownloadId = -1;
            ulog("enqueue failed: " + t);
            toast("下载任务创建失败：" + t.getMessage());
        }
    }

    private void registerUpdateReceiver() {
        if (updateReceiverRegistered) {
            return;
        }
        try {
            // targetSdk 33+ 注册广播必须声明导出性，否则 SecurityException 直接闪退；
            // ContextCompat 会按系统版本自动决定是否需要该 flag（Android 5.0 也兼容）。
            ContextCompat.registerReceiver(this, updateReceiver,
                    new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE),
                    ContextCompat.RECEIVER_NOT_EXPORTED);
            updateReceiverRegistered = true;
        } catch (Throwable ignore) {
            // 注册失败不至于崩，用户仍可从通知栏关闭后重试
        }
    }

    /** 相对地址（/api/...）按当前网页的 host 补全成绝对地址：DownloadManager 只认 http/https。 */
    private String absolutize(String url) {
        if (url == null) {
            return null;
        }
        String u = url.trim();
        if (u.startsWith("http://") || u.startsWith("https://")) {
            return u;
        }
        String base = webView.getUrl();
        if (base == null) {
            return null;
        }
        Uri b = Uri.parse(base);
        String scheme = b.getScheme();
        String host = b.getAuthority();
        if (scheme == null || host == null) {
            return null;
        }
        if (!u.startsWith("/")) {
            u = "/" + u;
        }
        return scheme + "://" + host + u;
    }

    /** 从更新地址里取 APK 文件名：GitHub 直链取路径名，代理地址取 asset= 参数。 */
    private String desiredFileName(String url) {
        try {
            String path = Uri.parse(url).getPath();
            if (path != null && path.endsWith(".apk")) {
                int slash = path.lastIndexOf('/');
                return slash >= 0 ? path.substring(slash + 1) : path;
            }
        } catch (Exception ignore) { }
        String decoded = url;
        try {
            // decode(String, Charset) 重载是 API 33 才有的，低版本会 NoSuchMethodError
            decoded = java.net.URLDecoder.decode(url, "UTF-8");
        } catch (Exception ignore) {
            // 解码失败就用原始 url
        }
        int a = decoded.indexOf("asset=");
        if (a < 0) {
            return "PocketDesk-update.apk";
        }
        String asset = decoded.substring(a + 6).split("\\?")[0];
        int slash = asset.lastIndexOf('/');
        String name = slash >= 0 ? asset.substring(slash + 1) : "";
        return name.endsWith(".apk") ? name : "PocketDesk-update.apk";
    }

    /** 用系统安装器安装已下载的 APK；缺「安装未知应用」权限时引导去开启，返回后自动续装。 */
    private void installApk(File apk) {
        try {
            if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
                pendingApk = apk;
                toast("请允许 PocketDesk 安装应用，返回后会自动继续安装");
                try {
                    startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:" + getPackageName())));
                } catch (Exception ignore) {
                    // 个别 ROM 没有该设置页，忽略即可
                }
                return;
            }
            Uri uri = FileProvider.getUriForFile(this, "com.pocketdesk.app.fileprovider", apk);
            Intent it = new Intent(Intent.ACTION_VIEW);
            it.setDataAndType(uri, "application/vnd.android.package-archive");
            it.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(it);
        } catch (Throwable t) {
            ulog("install intent failed: " + t);
            toast("无法启动安装：" + t.getMessage() + "（可在通知栏点开下载好的安装包）");
        }
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
    }

    /** 更新链路日志：写 应用外部目录/update.log，闪退或失败时能查到原因。 */
    private void ulog(String msg) {
        try {
            File f = new File(getExternalFilesDir(null), "update.log");
            java.io.FileWriter w = new java.io.FileWriter(f, true);
            w.write(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
                    .format(new Date()) + " " + msg + "\n");
            w.close();
        } catch (Throwable ignore) {
            // 日志失败不影响主流程
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (pendingApk != null && Build.VERSION.SDK_INT >= 26
                && getPackageManager().canRequestPackageInstalls()) {
            File apk = pendingApk;
            pendingApk = null;
            installApk(apk);
        }
        registerTransferReceiver();
        registerTransferTextReceiver();
    }

    private void registerTransferReceiver() {
        if (transferReceiverRegistered) return;
        try {
            ContextCompat.registerReceiver(this, transferOfferReceiver,
                    new IntentFilter("com.pocketdesk.TRANSFER_OFFER"),
                    ContextCompat.RECEIVER_NOT_EXPORTED);
            transferReceiverRegistered = true;
        } catch (Throwable ignore) { }
    }

    private void registerTransferTextReceiver() {
        if (transferTextReceiverRegistered) return;
        try {
            ContextCompat.registerReceiver(this, transferTextReceiver,
                    new IntentFilter("com.pocketdesk.TRANSFER_TEXT"),
                    ContextCompat.RECEIVER_NOT_EXPORTED);
            transferTextReceiverRegistered = true;
        } catch (Throwable ignore) { }
    }

    @Override
    protected void onDestroy() {
        if (transferReceiverRegistered) {
            try { unregisterReceiver(transferOfferReceiver); } catch (Throwable ignore) { }
            transferReceiverRegistered = false;
        }
        if (transferTextReceiverRegistered) {
            try { unregisterReceiver(transferTextReceiver); } catch (Throwable ignore) { }
            transferTextReceiverRegistered = false;
        }
        if (updateReceiverRegistered) {
            try {
                unregisterReceiver(updateReceiver);
            } catch (Throwable ignore) {
                // 已注销或从未注册成功
            }
            updateReceiverRegistered = false;
        }
        super.onDestroy();
    }

    /** 打开扫码页（先确认相机权限）。ContextCompat/ActivityCompat 兼容 Android 5.0（API 21）。 */
    private void startScan() {
        if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.CAMERA)
                == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            openScanner();
        } else {
            ActivityCompat.requestPermissions(this,
                    new String[]{android.Manifest.permission.CAMERA}, REQ_CAMERA);
        }
    }

    private void openScanner() {
        navShell.setVisibility(View.GONE);
        webPanel.setVisibility(View.VISIBLE);
        findViewById(R.id.topBar).setVisibility(View.GONE);  // 扫码页不需要顶栏
        webView.loadUrl(SCAN_PAGE);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        if (requestCode == REQ_CAMERA) {
            if (grantResults.length > 0 && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                openScanner();
            } else {
                Toast.makeText(this, "需要相机权限才能扫码，请到系统设置中开启", Toast.LENGTH_LONG).show();
            }
        } else {
            super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        }
    }

    /** 扫码结果：兼容单地址与 JSON 多地址 {"v":1,"urls":[...]}，探测可用后连接。 */
    private void handleScanResult(String raw) {
        String text = raw == null ? "" : raw.trim();
        java.util.List<String> candidates = new java.util.ArrayList<>();
        if (text.startsWith("{")) {
            try {
                org.json.JSONObject o = new org.json.JSONObject(text);
                org.json.JSONArray arr = o.optJSONArray("urls");
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        String u = normalizeUrl(String.valueOf(arr.opt(i)).trim());
                        if (u != null && !candidates.contains(u)) candidates.add(u);
                    }
                }
            } catch (Exception ignored) { }
        }
        if (candidates.isEmpty()) {
            String u = normalizeUrl(text);
            if (u != null) candidates.add(u);
        }
        if (candidates.isEmpty()) {
            Toast.makeText(this, "二维码内容不是有效的电脑地址", Toast.LENGTH_LONG).show();
            showHome();
            return;
        }
        Toast.makeText(this, "扫码成功，正在连接…", Toast.LENGTH_SHORT).show();
        probeAndConnect(candidates, false);
    }

    /**
     * 后台逐个探测候选地址，连通的第一个直接连接。
     * stayHomeIfFail=true：全部不通则留在首页并提示（不进空白的网页面板）；
     * stayHomeIfFail=false：退回加载第一个候选，由错误页兜底（扫码场景）。
     */
    private void probeAndConnect(final java.util.List<String> candidates,
                                 final boolean stayHomeIfFail) {
        new Thread(() -> {
            String hit = null;
            for (String u : candidates) {
                if (reachable(u)) { hit = u; break; }
            }
            final String chosen = hit;
            final String fallback = candidates.get(0);
            runOnUiThread(() -> {
                if (chosen != null) {
                    connectTo(chosen);
                } else if (stayHomeIfFail) {
                    showHome();
                    Toast.makeText(MainActivity.this,
                            "连接不上电脑：请确认电脑端服务已启动、手机与电脑在同一网络",
                            Toast.LENGTH_LONG).show();
                } else {
                    connectTo(fallback);
                }
            });
        }, "pd-probe").start();
    }

    /** 快速探测地址是否可达（1.6s 超时）。 */
    private boolean reachable(String url) {
        try {
            java.net.HttpURLConnection c =
                    (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
            c.setConnectTimeout(1600);
            c.setReadTimeout(1600);
            c.setRequestMethod("GET");
            int code = c.getResponseCode();
            c.disconnect();
            return code >= 200 && code < 500;
        } catch (Exception e) {
            return false;
        }
    }

    /** 按地址类型自动切模式并加载页面；同时保存到首页设备列表。 */
    private void connectTo(String url) {
        // 扫到的地址带 [] 即 IPv6 → 公网模式；否则 → 局域网模式。
        String targetMode = url.contains("[") ? "wan" : "lan";
        if (!targetMode.equals(mode)) {
            mode = targetMode;
            prefs.edit().putString(KEY_MODE, mode).apply();
            applyMode(mode);
        }
        currentUrl = url;
        prefs.edit().putString("wan".equals(mode) ? KEY_ADDR_WAN : KEY_ADDR_LAN, url)
                .putString(KEY_ADDR, url).apply();
        addressEdit.setText(url);
        // 记入首页设备列表（名字等网页 /api/info 返回后由 JsBridge.saveDevice 补全）
        saveDevice(url, null, mode);
        applyImmersiveMode(false);
        findViewById(R.id.topBar).setVisibility(View.VISIBLE);  // 扫码完成恢复顶栏
        showWeb();
        webView.loadUrl(url);
    }

    private void applyImmersiveMode(boolean on) {
        // 远程屏幕全屏时连应用内顶栏（返回/刷新）一起隐藏，画面铺满整屏
        findViewById(R.id.topBar).setVisibility(on ? View.GONE : View.VISIBLE);
        View decor = getWindow().getDecorView();
        if (on) {
            decor.setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        } else {
            decor.setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
        }
    }

    private void connect() {
        String url;
        Object selected = deviceSpinner.getSelectedItem();
        if (!"wan".equals(mode)
                && deviceSpinner.getVisibility() == android.view.View.VISIBLE
                && selected != null) {
            url = selected.toString();
        } else {
            url = addressEdit.getText().toString().trim();
        }
        if (TextUtils.isEmpty(url)) {
            Toast.makeText(this, "wan".equals(mode)
                    ? "请粘贴电脑端显示的公网地址" : "请输入电脑地址或先自动发现",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        url = normalizeUrl(url);
        if (url == null) {
            Toast.makeText(this, "地址格式不对，请复制电脑端显示的完整地址",
                    Toast.LENGTH_LONG).show();
            return;
        }
        currentUrl = url;
        prefs.edit().putString("wan".equals(mode) ? KEY_ADDR_WAN : KEY_ADDR_LAN, url)
                .putString(KEY_ADDR, url).apply();
        addressEdit.setText(url);
        Toast.makeText(this, "正在连接 " + url + " …", Toast.LENGTH_SHORT).show();
        // 先探测再进网页面板：连不上就留在首页提示，避免黑屏等待 TCP 超时
        probeAndConnect(java.util.Collections.singletonList(url), true);
    }

    /** 规范化地址：补 http 前缀；裸 IPv6 自动加 [] 与默认端口；去尾部斜杠。 */
    private String normalizeUrl(String input) {
        String url = input.trim();
        if (TextUtils.isEmpty(url)) return null;
        if (url.startsWith("http://") || url.startsWith("https://")) {
            // 已是完整 URL
        } else if (url.contains(":")) {
            // 可能是裸 IPv6（如 2409:8a20:..:9022 或 2409:..:9022:8788）
            int port = 8788;
            String host = url;
            int lastColon = url.lastIndexOf(':');
            String tail = url.substring(lastColon + 1);
            if (tail.matches("\\d{2,5}") && url.indexOf(':') != lastColon) {
                String candidate = url.substring(0, lastColon);
                if (isIpLiteral(candidate)) {
                    host = candidate;
                    try { port = Integer.parseInt(tail); } catch (NumberFormatException ignored) { }
                }
            }
            if (isIpLiteral(host)) {
                if (host.contains("[")) {
                    host = host.replace("[", "").replace("]", "");
                }
                url = "http://[" + host + "]:" + port;
            } else {
                return null;
            }
        } else {
            // 纯 IPv4 或主机名
            url = "http://" + url;
        }
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        return url;
    }

    private boolean isIpLiteral(String host) {
        String h = host.replace("[", "").replace("]", "");
        try {
            InetAddress addr = InetAddress.getByName(h);
            return addr.getHostAddress().equals(h) || h.contains(":");
        } catch (Exception e) {
            return false;
        }
    }

    /** 底部导航：home = 首页设备列表，me = 我的。 */
    private void showNav(String tab) {
        applyImmersiveMode(false);
        webView.stopLoading();
        webView.loadUrl("about:blank");
        webPanel.setVisibility(View.GONE);
        navShell.setVisibility(View.VISIBLE);
        boolean home = "home".equals(tab);
        homePanel.setVisibility(home ? View.VISIBLE : View.GONE);
        mePanel.setVisibility(home ? View.GONE : View.VISIBLE);
        addPanel.setVisibility(View.GONE);
        transferPanel.setVisibility(View.GONE);
        fabBtn.setVisibility(home ? View.VISIBLE : View.GONE);
        navHomeBtn.setTextColor(home ? 0xFF54D6FF : 0xFF8B9AB8);
        navHomeBtn.setTypeface(null, home ? Typeface.BOLD : Typeface.NORMAL);
        navMeBtn.setTextColor(home ? 0xFF8B9AB8 : 0xFF54D6FF);
        navMeBtn.setTypeface(null, home ? Typeface.NORMAL : Typeface.BOLD);
        if (home) {
            renderDevices();
            myVersion.setText("当前版本 v" + appVersion());
        } else {
            refreshCacheSize();
        }
    }

    private void showHome() {
        showNav("home");
    }

    /** 添加设备页（右下角 ＋ 进入）：扫码 / 手动输入 / 自动发现。 */
    private void showAdd() {
        applyImmersiveMode(false);
        webView.stopLoading();
        webView.loadUrl("about:blank");
        webPanel.setVisibility(View.GONE);
        navShell.setVisibility(View.VISIBLE);
        homePanel.setVisibility(View.GONE);
        mePanel.setVisibility(View.GONE);
        addPanel.setVisibility(View.VISIBLE);
        fabBtn.setVisibility(View.GONE);
        navHomeBtn.setTextColor(0xFF8B9AB8);
        navHomeBtn.setTypeface(null, Typeface.NORMAL);
        navMeBtn.setTextColor(0xFF8B9AB8);
        navMeBtn.setTypeface(null, Typeface.NORMAL);
    }

    /** 显示网页控制面板（连接成功后），隐藏整个原生壳。 */
    private void showWeb() {
        navShell.setVisibility(View.GONE);
        webPanel.setVisibility(View.VISIBLE);
    }

    // ==================== 局域网互传 ====================

    /** 启动互传常驻服务（Android 8+ 需前台服务）。 */
    private void startTransferService() {
        try {
            Intent it = new Intent(this, TransferService.class);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(it);
            } else {
                startService(it);
            }
        } catch (Throwable ignore) {
            // 后台限制等场景下稍后进入互传页再试
        }
    }

    /** 进入互传页（从「我的」卡片进入）：展示发现页并自动扫描。 */
    private void showTransfer() {
        applyImmersiveMode(false);
        webView.stopLoading();
        webView.loadUrl("about:blank");
        webPanel.setVisibility(View.GONE);
        navShell.setVisibility(View.VISIBLE);
        homePanel.setVisibility(View.GONE);
        mePanel.setVisibility(View.GONE);
        addPanel.setVisibility(View.GONE);
        transferPanel.setVisibility(View.VISIBLE);
        fabBtn.setVisibility(View.GONE);
        navHomeBtn.setTextColor(0xFF8B9AB8);
        navMeBtn.setTextColor(0xFF8B9AB8);
        startTransferService();
        showTransferHome();
    }

    /** 互传主页：显示雷达 + 设备，进入即自动扫描。 */
    private void showTransferHome() {
        transferHomeView.setVisibility(View.VISIBLE);
        transferActions.setVisibility(View.VISIBLE);
        transferTextView.setVisibility(View.GONE);
        transferHistoryView.setVisibility(View.GONE);
        transferDeleteBar.setVisibility(View.GONE);
        cancelHistoryMulti();
        renderTransferDevices();
        scanTransferDevices();
    }

    /** 雷达脉冲动画：透明圆由小变大循环，模拟扫描波。 */
    private void startRadarAnimation() {
        if (radarPulse == null) return;
        android.view.animation.Animation anim = new android.view.animation.ScaleAnimation(0.35f, 1f, 0.35f, 1f,
                android.view.animation.Animation.RELATIVE_TO_SELF, 0.5f,
                android.view.animation.Animation.RELATIVE_TO_SELF, 0.5f);
        anim.setDuration(1800);
        anim.setRepeatCount(android.view.animation.Animation.INFINITE);
        anim.setInterpolator(new android.view.animation.DecelerateInterpolator());
        radarPulse.startAnimation(anim);
    }

    /** 扫描局域网内同 App 设备（后台线程，结果回主线程渲染）。 */
    private void scanTransferDevices() {
        transferScanHint.setText("正在发现附近的设备…");
        radarProgress.setVisibility(View.VISIBLE);
        startRadarAnimation();
        new Thread(() -> {
            final java.util.List<String> found = TransferService.discover(this);
            main.post(() -> {
                radarProgress.setVisibility(View.GONE);
                selectedTransferDevice = null;
                prefs.edit().putString("transfer_devices", joinDevices(found)).apply();
                renderTransferDevices();
                transferScanHint.setText(found.isEmpty()
                        ? "没有发现设备 · 对方需打开本 App 且在同一 Wi-Fi"
                        : "发现 " + found.size() + " 台设备 · 下拉可再次扫描");
            });
        }, "pd-transfer-scan").start();
    }

    /** 文本投送页：需先选设备。 */
    private void showTransferText() {
        if (selectedTransferDevice == null) {
            toast("请先在附近设备里点选一台设备");
            return;
        }
        transferHomeView.setVisibility(View.GONE);
        transferActions.setVisibility(View.GONE);
        transferHistoryView.setVisibility(View.GONE);
        transferTextView.setVisibility(View.VISIBLE);
        int sep = selectedTransferDevice.lastIndexOf('|');
        transferTextTarget.setText("目标设备：" + selectedTransferDevice.substring(0, sep));
        transferTextStatus.setText("对方确认后，文本会显示在其屏幕上，可一键复制到剪贴板。");
    }

    /** 接收历史页。 */
    private void showTransferHistory() {
        transferHomeView.setVisibility(View.GONE);
        transferActions.setVisibility(View.GONE);
        transferTextView.setVisibility(View.GONE);
        transferHistoryView.setVisibility(View.VISIBLE);
        cancelHistoryMulti();
        renderHistory();
    }

    /** 渲染接收历史：每条显示文件名/大小/类型/时间，文本项点击可再看，文件项点击打开。 */
    private void renderHistory() {
        transferHistoryList.removeAllViews();
        org.json.JSONArray arr = TransferService.loadHistory(this);
        transferHistoryEmpty.setVisibility(arr.length() == 0 ? View.VISIBLE : View.GONE);
        for (int i = arr.length() - 1; i >= 0; i--) {
            final int idx = i;
            final org.json.JSONObject o;
            try { o = arr.getJSONObject(i); } catch (Throwable t) { continue; }
            final String kind = o.optString("k");
            final String name = o.optString("n");
            final String size = o.optString("s");
            final String type = o.optString("y");
            final String path = o.optString("p");
            final String content = o.optString("c");
            final String from = o.optString("f");
            long ms = o.optLong("t");
            final String time = new java.text.SimpleDateFormat("MM-dd HH:mm", Locale.CHINA)
                    .format(new java.util.Date(ms));

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackgroundResource(R.drawable.bg_card);
            int pad = dp(12);
            row.setPadding(pad, pad, pad, pad);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = dp(8);
            row.setLayoutParams(rlp);
            if (historyMultiMode && historySelected.contains(idx)) {
                row.setBackgroundColor(0x1A54D6FF);
            }

            if (historyMultiMode) {
                TextView chk = new TextView(this);
                chk.setText(historySelected.contains(idx) ? "☑" : "☐");
                chk.setTextColor(historySelected.contains(idx) ? 0xFF54D6FF : 0xFF8B9AB8);
                chk.setTextSize(20);
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(dp(34),
                        LinearLayout.LayoutParams.WRAP_CONTENT);
                row.addView(chk, clp);
            }

            LinearLayout info = new LinearLayout(this);
            info.setOrientation(LinearLayout.VERTICAL);
            TextView n = new TextView(this);
            n.setText(("text".equals(kind) ? "文本 · " : "文件 · ") + name);
            n.setTextColor(0xFFDCE7FF);
            n.setTextSize(13);
            n.setSingleLine(true);
            n.setEllipsize(android.text.TextUtils.TruncateAt.END);
            info.addView(n);
            TextView meta = new TextView(this);
            meta.setText(size + "  ·  " + (type.isEmpty() ? "未知类型" : type) + "  ·  " + time
                    + (from.isEmpty() ? "" : "  ·  " + from));
            meta.setTextColor(0xFF8B9AB8);
            meta.setTextSize(11);
            info.addView(meta);
            row.addView(info, new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            row.setOnClickListener(v -> {
                if (historyMultiMode) {
                    if (historySelected.contains(idx)) historySelected.remove(idx);
                    else historySelected.add(idx);
                    renderHistory();
                    updateDeleteBar();
                } else {
                    if ("text".equals(kind)) {
                        showTextViewDialog(content, from);
                    } else {
                        openReceivedFile(path, type);
                    }
                }
            });
            row.setOnLongClickListener(v -> {
                if (!historyMultiMode) {
                    historyMultiMode = true;
                    historySelected.clear();
                    historySelected.add(idx);
                    transferDeleteBar.setVisibility(View.VISIBLE);
                    renderHistory();
                    updateDeleteBar();
                }
                return true;
            });
            transferHistoryList.addView(row);
        }
    }

    private void openReceivedFile(String path, String type) {
        if (path == null || path.isEmpty()) {
            toast("此文件无可用路径");
            return;
        }
        try {
            Uri uri;
            if (path.startsWith("content://")) {
                uri = Uri.parse(path);
            } else {
                uri = androidx.core.content.FileProvider.getUriForFile(this,
                        "com.pocketdesk.app.fileprovider", new java.io.File(path));
            }
            Intent it = new Intent(Intent.ACTION_VIEW);
            it.setDataAndType(uri, type == null || type.isEmpty() ? "*/*" : type);
            it.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(it);
        } catch (Throwable t) {
            toast("没有可用的应用打开该文件");
        }
    }

    private void toggleHistoryMulti() {
        historyMultiMode = !historyMultiMode;
        historySelected.clear();
        transferDeleteBar.setVisibility(historyMultiMode ? View.VISIBLE : View.GONE);
        renderHistory();
        updateDeleteBar();
    }

    private void cancelHistoryMulti() {
        historyMultiMode = false;
        historySelected.clear();
        if (transferDeleteBar != null) transferDeleteBar.setVisibility(View.GONE);
        if (transferHistoryList != null) renderHistory();
    }

    private void updateDeleteBar() {
        if (transferDeleteBtn != null) {
            transferDeleteBtn.setText("删除 (" + historySelected.size() + ")");
        }
    }

    /** 删除选中记录：文件同时删除本地文件，文本仅删记录。 */
    private void deleteSelectedHistory() {
        if (historySelected.isEmpty()) {
            toast("请先选择要删除的项目");
            return;
        }
        org.json.JSONArray arr = TransferService.loadHistory(this);
        int removedFiles = 0;
        java.util.List<Integer> sorted = new java.util.ArrayList<>(historySelected);
        java.util.Collections.sort(sorted, java.util.Collections.reverseOrder());
        for (int idx : sorted) {
            try {
                org.json.JSONObject o = arr.getJSONObject(idx);
                String path = o.optString("p");
                if (!path.isEmpty() && !"text".equals(o.optString("k"))) {
                    try {
                        if (path.startsWith("content://")) {
                            getContentResolver().delete(Uri.parse(path), null, null);
                        } else {
                            java.io.File f = new java.io.File(path);
                            if (f.exists()) f.delete();
                        }
                        removedFiles++;
                    } catch (Throwable ignore) { }
                }
                arr.remove(idx);
            } catch (Throwable ignore) { }
        }
        TransferService.saveHistory(this, arr);
        toast("已删除 " + historySelected.size() + " 条记录" + (removedFiles > 0 ? "（含文件）" : ""));
        cancelHistoryMulti();
    }

    private String joinDevices(java.util.List<String> list) {
        StringBuilder sb = new StringBuilder();
        for (String s : list) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(s);
        }
        return sb.toString();
    }

    private java.util.List<String> splitDevices() {
        java.util.List<String> out = new java.util.ArrayList<>();
        String raw = prefs.getString("transfer_devices", "");
        if (raw == null || raw.isEmpty()) return out;
        for (String s : raw.split("\\n")) {
            if (!s.trim().isEmpty()) out.add(s.trim());
        }
        return out;
    }

    /** 渲染附近设备：圆形头像 + 名称 + 状态，点选高亮作为发送目标。 */
    private void renderTransferDevices() {
        transferDeviceList.removeAllViews();
        java.util.List<String> devices = splitDevices();
        transferDeviceEmpty.setVisibility(devices.isEmpty() ? View.VISIBLE : View.GONE);
        for (String item : devices) {
            int sep = item.lastIndexOf('|');
            if (sep < 0) continue;
            final String name = item.substring(0, sep);
            final String addr = item.substring(sep + 1);
            final String value = item;
            boolean selected = item.equals(selectedTransferDevice);

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackgroundResource(R.drawable.bg_card);
            int pad = dp(12);
            row.setPadding(pad, pad, pad, pad);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(8);
            row.setLayoutParams(lp);

            TextView avatar = new TextView(this);
            avatar.setText(name.isEmpty() ? "设" : name.substring(0, 1));
            avatar.setBackgroundResource(R.drawable.bg_avatar);
            avatar.setGravity(Gravity.CENTER);
            avatar.setTextColor(selected ? 0xFFFFFFFF : 0xFF54D6FF);
            avatar.setTextSize(16);
            avatar.setTypeface(null, Typeface.BOLD);
            int av = dp(44);
            row.addView(avatar, new LinearLayout.LayoutParams(av, av));

            TextView t = new TextView(this);
            t.setText(name + "\n" + addr);
            t.setTextColor(selected ? 0xFF54D6FF : 0xFFDCE7FF);
            t.setTextSize(13);
            t.setLineSpacing(dp(2), 1f);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            tlp.leftMargin = dp(12);
            row.addView(t, tlp);

            TextView mark = new TextView(this);
            mark.setText(selected ? "✓ 已选" : "可用");
            mark.setTextColor(selected ? 0xFF54D6FF : 0xFF8B9AB8);
            mark.setTextSize(12);
            row.addView(mark);
            row.setOnClickListener(v -> {
                if (selectedTransferDevice != null && selectedTransferDevice.equals(value)) {
                    selectedTransferDevice = null;
                } else {
                    selectedTransferDevice = value;
                }
                renderTransferDevices();
            });
            transferDeviceList.addView(row);
        }
    }

    /** 系统文件选择器：选择要发送的文件。 */
    private void pickTransferFile() {
        Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        try {
            startActivityForResult(Intent.createChooser(intent, "选择要发送的文件"), REQ_TRANSFER_FILE);
        } catch (Exception e) {
            toast("没有可用的文件选择器");
        }
    }

    /** 发起发送：POST /offer → 轮询 /status → 对方确认后 POST /upload。 */
    private void sendTransferFile() {
        if (selectedTransferDevice == null) {
            toast("请先扫描并选择一台设备");
            return;
        }
        if (pendingTransferUri == null) {
            toast("请先选择要发送的文件");
            return;
        }
        int sep = selectedTransferDevice.lastIndexOf('|');
        String host = selectedTransferDevice.substring(sep + 1);
        final String base = "http://" + host;
        final Uri uri = pendingTransferUri;
        final String name = pendingTransferName == null ? "file" : pendingTransferName;
        final long size = pendingTransferSize;
        final String from = deviceLabel();
        toast("正在请求 " + name + " 的接收确认…");
        new Thread(() -> {
            String token = null;
            String msg = null;
            boolean ok = false;
            try {
                String offerUrl = base + "/offer?kind=file&fn=" + enc(name)
                        + "&sz=" + enc(humanSize(size)) + "&from=" + enc(from);
                String offerResp = http(offerUrl, null, 0L, 8000);
                org.json.JSONObject jo = new org.json.JSONObject(offerResp);
                token = jo.optString("token", "");
                if (token.isEmpty()) throw new Exception("设备未返回任务号");

                // 等待对方确认（最长 3 分钟）
                long deadline = System.currentTimeMillis() + 180000;
                int state = 0;
                while (System.currentTimeMillis() < deadline) {
                    String st = http(base + "/status?token=" + enc(token), null, 0L, 6000);
                    state = new org.json.JSONObject(st).optInt("state", -1);
                    if (state != 0) break;
                    Thread.sleep(700);
                }
                if (state == -1) {
                    msg = "对方拒绝接收或未在 3 分钟内确认";
                } else if (state == 1) {
                    InputStream stream = getContentResolver().openInputStream(uri);
                    if (stream == null) throw new Exception("无法读取所选文件");
                    String resp = http(base + "/upload?token=" + enc(token) + "&fn=" + enc(name),
                            stream, size, 180000);
                    org.json.JSONObject ur = new org.json.JSONObject(resp);
                    ok = ur.optBoolean("ok", false);
                    msg = ok ? "发送完成：" + name : "发送失败：" + ur.optString("msg", "未知错误");
                }
            } catch (Throwable t) {
                msg = "发送失败：" + (t.getMessage() == null ? t.toString() : t.getMessage());
            }
            final boolean fOk = ok;
            final String fMsg = msg;
            main.post(() -> {
                toast(fMsg == null ? "传输结束" : fMsg);
                if (fOk) {
                    selectedTransferDevice = null;
                    renderTransferDevices();
                }
            });
        }, "pd-transfer-send").start();
    }

    /** 投送文本：offer(kind=text) → 等确认 → upload 文本字节。 */
    private void sendTransferText() {
        if (selectedTransferDevice == null) {
            toast("请先在附近设备里点选一台设备");
            return;
        }
        final String text = transferTextInput.getText().toString();
        if (text.trim().isEmpty()) {
            toast("请输入要投送的文本");
            return;
        }
        int sep = selectedTransferDevice.lastIndexOf('|');
        final String base = "http://" + selectedTransferDevice.substring(sep + 1);
        final String from = deviceLabel();
        transferTextSendBtn.setEnabled(false);
        transferTextStatus.setText("正在请求对方接收…");
        new Thread(() -> {
            String msg = null;
            boolean ok = false;
            try {
                String offerUrl = base + "/offer?kind=text&fn=" + enc("文本")
                        + "&sz=" + enc(text.length() + " 字") + "&from=" + enc(from);
                String offerResp = http(offerUrl, null, 0L, 8000);
                String token = new org.json.JSONObject(offerResp).optString("token", "");
                if (token.isEmpty()) throw new Exception("设备未返回任务号");

                long deadline = System.currentTimeMillis() + 180000;
                int state = 0;
                while (System.currentTimeMillis() < deadline) {
                    String st = http(base + "/status?token=" + enc(token), null, 0L, 6000);
                    state = new org.json.JSONObject(st).optInt("state", -1);
                    if (state != 0) break;
                    Thread.sleep(700);
                }
                if (state == -1) {
                    msg = "对方拒绝接收或未在 3 分钟内确认";
                } else if (state == 1) {
                    byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
                    String resp = http(base + "/upload?token=" + enc(token) + "&kind=text",
                            new java.io.ByteArrayInputStream(bytes), bytes.length, 180000);
                    ok = new org.json.JSONObject(resp).optBoolean("ok", false);
                    msg = ok ? "文本已投送" : "投送失败";
                }
            } catch (Throwable t) {
                msg = "投送失败：" + (t.getMessage() == null ? t.toString() : t.getMessage());
            }
            final String fMsg = msg;
            final boolean fOk = ok;
            main.post(() -> {
                transferTextSendBtn.setEnabled(true);
                transferTextStatus.setText(fMsg == null ? "已结束" : fMsg);
                toast(fMsg == null ? "已结束" : fMsg);
                if (fOk) {
                    transferTextInput.setText("");
                    showTransferHome();
                }
            });
        }, "pd-transfer-text").start();
    }

    private String deviceLabel() {
        String n = android.provider.Settings.Secure.getString(getContentResolver(), "bluetooth_name");
        if (n == null || n.trim().isEmpty()) n = Build.MODEL;
        return n == null ? "手机" : n;
    }

    private static String enc(String s) {
        try { return java.net.URLEncoder.encode(s, "UTF-8"); }
        catch (Exception e) { return s; }
    }

    private static String humanSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.CHINA, "%.1f KB", bytes / 1024.0);
        return String.format(Locale.CHINA, "%.1f MB", bytes / (1024.0 * 1024.0));
    }

    /** 发送 HTTP 请求：body 为 null 时 GET，否则 POST 流式上传。 */
    private String http(String url, InputStream body, long length, int timeout) throws Exception {
        java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
        c.setConnectTimeout(timeout);
        c.setReadTimeout(timeout);
        c.setDoInput(true);
        if (body != null) {
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setFixedLengthStreamingMode(length > 0 ? length : 0);
            c.setRequestProperty("Content-Type", "application/octet-stream");
            try (OutputStream os = c.getOutputStream()) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = body.read(buf)) > 0) os.write(buf, 0, n);
            } finally {
                try { body.close(); } catch (Exception ignore) { }
            }
        } else {
            c.setRequestMethod("GET");
        }
        int code = c.getResponseCode();
        java.io.InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
        StringBuilder sb = new StringBuilder();
        if (is != null) {
            java.io.BufferedReader r = new java.io.BufferedReader(
                    new java.io.InputStreamReader(is, StandardCharsets.UTF_8));
            String line;
            while ((line = r.readLine()) != null) sb.append(line);
            r.close();
        }
        c.disconnect();
        return sb.toString();
    }

    /** 前台收到 /offer 广播：弹出接收确认（AirDrop 风格卡片）。 */
    private void showReceiveDialog(String token, String name, String size, String from, String kind) {
        if (token == null) return;
        boolean isText = "text".equals(kind);
        final String fFrom = from == null || from.isEmpty() ? "未知设备" : from;

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundResource(R.drawable.bg_card);
        int p = dp(20);
        box.setPadding(p, dp(22), p, dp(18));
        box.setGravity(Gravity.CENTER_HORIZONTAL);

        TextView avatar = new TextView(this);
        avatar.setText(fFrom.substring(0, 1));
        avatar.setBackgroundResource(R.drawable.bg_avatar);
        avatar.setGravity(Gravity.CENTER);
        avatar.setTextColor(0xFF54D6FF);
        avatar.setTextSize(20);
        avatar.setTypeface(null, Typeface.BOLD);
        int av = dp(52);
        box.addView(avatar, new LinearLayout.LayoutParams(av, av));

        TextView who = new TextView(this);
        who.setText(fFrom);
        who.setTextColor(0xFFE9F0FF);
        who.setTextSize(15);
        who.setTypeface(null, Typeface.BOLD);
        who.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        wlp.topMargin = dp(10);
        box.addView(who, wlp);

        TextView sub = new TextView(this);
        sub.setText(isText ? "想投送一段文本给你" : "想发送一个文件给你");
        sub.setTextColor(0xFF8B9AB8);
        sub.setTextSize(12);
        sub.setGravity(Gravity.CENTER);
        box.addView(sub);

        TextView body = new TextView(this);
        body.setText(isText
                ? ("「" + (name == null ? "文本" : name) + "」 " + (size == null ? "" : size))
                : ((name == null ? "文件" : name) + "\n" + (size == null ? "" : size)));
        body.setTextColor(0xFFDCE7FF);
        body.setTextSize(14);
        body.setGravity(Gravity.CENTER);
        body.setLineSpacing(dp(4), 1f);
        body.setPadding(0, dp(14), 0, 0);
        box.addView(body, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(20);
        btns.setLayoutParams(blp);
        Button no = new Button(this);
        no.setText("拒绝");
        no.setBackgroundResource(R.drawable.btn_secondary);
        no.setTextColor(0xFFFFFFFF);
        no.setLayoutParams(new LinearLayout.LayoutParams(0, dp(46), 1f));
        btns.addView(no);
        Button yes = new Button(this);
        yes.setText("接收");
        yes.setBackgroundResource(R.drawable.btn_primary);
        yes.setTextColor(0xFF07101E);
        yes.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams ylp = new LinearLayout.LayoutParams(0, dp(46), 1f);
        ylp.leftMargin = dp(12);
        yes.setLayoutParams(ylp);
        btns.addView(yes);
        box.addView(btns);

        AlertDialog dlg = new AlertDialog.Builder(this).setView(box).create();
        styleDialogWindow(dlg);
        no.setOnClickListener(v -> {
            TransferService.respond(token, false);
            dlg.dismiss();
            toast("已拒绝接收");
        });
        yes.setOnClickListener(v -> {
            TransferService.respond(token, true);
            dlg.dismiss();
            toast("已确认接收");
        });
        dlg.setOnCancelListener(d -> TransferService.respond(token, false));
        try { dlg.show(); } catch (Throwable ignore) { }
    }

    /** 收到文本后的查看框：textarea 展示 + 复制到剪贴板。 */
    private void showTextViewDialog(String text, String from) {
        if (text == null) return;
        final String fText = text;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundResource(R.drawable.bg_card);
        int p = dp(20);
        box.setPadding(p, dp(22), p, dp(16));

        TextView title = new TextView(this);
        title.setText("收到的文本 · " + (from == null || from.isEmpty() ? "未知设备" : from));
        title.setTextColor(0xFF54D6FF);
        title.setTextSize(15);
        title.setTypeface(null, Typeface.BOLD);
        box.addView(title);

        TextView content = new TextView(this);
        content.setText(fText);
        content.setTextColor(0xFFDCE7FF);
        content.setTextSize(14);
        content.setLineSpacing(dp(4), 1f);
        content.setTextIsSelectable(true);
        content.setPadding(0, dp(14), 0, 0);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        clp.height = dp(280);
        box.addView(content, clp);

        Button copy = new Button(this);
        copy.setText("复制到剪贴板");
        copy.setBackgroundResource(R.drawable.btn_primary);
        copy.setTextColor(0xFF07101E);
        copy.setTypeface(null, Typeface.BOLD);
        box.addView(copy, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(46)));

        AlertDialog dlg = new AlertDialog.Builder(this).setView(box).create();
        styleDialogWindow(dlg);
        copy.setOnClickListener(v -> {
            copyToClipboard(fText);
            toast("已复制到剪贴板");
        });
        try { dlg.show(); } catch (Throwable ignore) { }
    }

    private void copyToClipboard(String text) {
        try {
            android.content.ClipboardManager cm = (android.content.ClipboardManager)
                    getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(android.content.ClipData.newPlainText("PocketDesk", text));
            }
        } catch (Throwable ignore) { }
    }

    /** 通知点击唤醒应用：解析互传参数并弹确认 / 查看文本。 */
    private void handleTransferIntent(Intent intent) {
        if (intent == null) return;
        String token = intent.getStringExtra("transfer_token");
        if (token != null) {
            showReceiveDialog(token, intent.getStringExtra("transfer_name"),
                    intent.getStringExtra("transfer_size"), intent.getStringExtra("transfer_from"),
                    intent.getStringExtra("transfer_kind"));
            intent.removeExtra("transfer_token");
        } else if (intent.getBooleanExtra("transfer_show_text", false)) {
            // 文本到达通知：从接收历史里取最新一条文本显示
            intent.removeExtra("transfer_show_text");
            String latest = latestReceivedText();
            if (latest != null) showTextViewDialog(latest, "");
        } else if (intent.getBooleanExtra("transfer_open", false)) {
            showTransfer();
        }
    }

    private String latestReceivedText() {
        try {
            org.json.JSONArray arr = TransferService.loadHistory(this);
            for (int i = arr.length() - 1; i >= 0; i--) {
                org.json.JSONObject o = arr.getJSONObject(i);
                if ("text".equals(o.optString("k"))) return o.optString("c");
            }
        } catch (Throwable ignore) { }
        return null;
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleTransferIntent(intent);
    }

    // ---------------- 已保存设备（首页列表） ----------------

    /** 读取设备列表：[{a:地址, n:名称, m:模式, t:最近使用时间}]，按最近使用倒序。 */
    private org.json.JSONArray loadDevices() {
        try {
            return new org.json.JSONArray(prefs.getString(KEY_DEVICES, "[]"));
        } catch (Exception e) {
            return new org.json.JSONArray();
        }
    }

    private void persistDevices(org.json.JSONArray arr) {
        prefs.edit().putString(KEY_DEVICES, arr.toString()).apply();
    }

    /** 保存/更新设备（按地址去重），有新名称或刚使用过的排到最前。 */
    private void saveDevice(String addr, String name, String modeTag) {
        if (TextUtils.isEmpty(addr)) return;
        org.json.JSONArray arr = loadDevices();
        org.json.JSONArray out = new org.json.JSONArray();
        org.json.JSONObject hit = null;
        for (int i = 0; i < arr.length(); i++) {
            try {
                org.json.JSONObject d = arr.getJSONObject(i);
                if (addr.equals(d.optString("a"))) { hit = d; break; }
            } catch (Exception ignored) { }
        }
        if (hit == null) {
            hit = new org.json.JSONObject();
            try {
                hit.put("a", addr);
                hit.put("m", modeTag == null ? (addr.contains("[") ? "wan" : "lan") : modeTag);
            } catch (Exception ignored) { }
        } else {
            try {
                if (modeTag != null) hit.put("m", modeTag);
            } catch (Exception ignored) { }
        }
        try {
            if (!TextUtils.isEmpty(name)) hit.put("n", name);
            hit.put("t", System.currentTimeMillis());
        } catch (Exception ignored) { }
        out.put(hit);
        for (int i = 0; i < arr.length() && out.length() < 20; i++) {
            try {
                org.json.JSONObject d = arr.getJSONObject(i);
                if (!addr.equals(d.optString("a"))) out.put(d);
            } catch (Exception ignored) { }
        }
        persistDevices(out);
        renderDevices();
    }

    private void removeDevice(String addr) {
        org.json.JSONArray arr = loadDevices();
        org.json.JSONArray out = new org.json.JSONArray();
        for (int i = 0; i < arr.length(); i++) {
            try {
                org.json.JSONObject d = arr.getJSONObject(i);
                if (!addr.equals(d.optString("a"))) out.put(d);
            } catch (Exception ignored) { }
        }
        persistDevices(out);
        renderDevices();
    }

    /** 自定义设备名称：写回 n 字段；清空则移除 n，回退到地址主机名。 */
    private void renameDevice(String addr, String newName) {
        org.json.JSONArray arr = loadDevices();
        org.json.JSONArray out = new org.json.JSONArray();
        for (int i = 0; i < arr.length(); i++) {
            try {
                org.json.JSONObject d = arr.getJSONObject(i);
                if (addr.equals(d.optString("a"))) {
                    if (TextUtils.isEmpty(newName)) d.remove("n");
                    else d.put("n", newName.trim());
                }
                out.put(d);
            } catch (Exception ignored) { }
        }
        persistDevices(out);
        renderDevices();
    }

    /** 渲染首页设备卡片；长按删除。 */
    private void renderDevices() {
        if (deviceList == null) return;
        deviceList.removeAllViews();
        org.json.JSONArray arr = loadDevices();
        deviceEmpty.setVisibility(arr.length() == 0 ? View.VISIBLE : View.GONE);
        for (int i = 0; i < arr.length(); i++) {
            try {
                final org.json.JSONObject d = arr.getJSONObject(i);
                final String addr = d.optString("a");
                String name = d.optString("n", "");
                boolean wan = "wan".equals(d.optString("m"));
                if (TextUtils.isEmpty(name)) {
                    // 没拿到电脑名时用地址主机部分兜底
                    String host = Uri.parse(addr).getHost();
                    name = host != null ? host : addr;
                }
                final String displayName = name;

                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setBackgroundResource(R.drawable.bg_card);
                row.setPadding(dp(18), dp(16), dp(14), dp(16));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT);
                lp.topMargin = i == 0 ? 0 : dp(10);
                row.setLayoutParams(lp);

                LinearLayout info = new LinearLayout(this);
                info.setOrientation(LinearLayout.VERTICAL);
                LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                        0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                info.setLayoutParams(ilp);
                row.addView(info);

                TextView title = new TextView(this);
                title.setText(name);
                title.setTextColor(0xFFEAF1FF);
                title.setTextSize(15);
                title.setTypeface(null, Typeface.BOLD);
                title.setSingleLine(true);
                info.addView(title);

                TextView sub = new TextView(this);
                sub.setText((wan ? "公网 · " : "局域网 · ") + addr);
                sub.setTextColor(0xFF8B9AB8);
                sub.setTextSize(11);
                sub.setPadding(0, dp(4), 0, 0);
                sub.setSingleLine(true);
                info.addView(sub);

                TextView go = new TextView(this);
                go.setText("连接 ›");
                go.setTextColor(0xFF54D6FF);
                go.setTextSize(13);
                go.setTypeface(null, Typeface.BOLD);
                row.addView(go);

                row.setOnClickListener(v -> {
                    toast("正在连接 " + displayName + " …");
                    probeAndConnect(java.util.Collections.singletonList(addr), true);
                });
                row.setOnLongClickListener(v -> {
                    showDeviceEditor(addr, displayName);
                    return true;
                });
                deviceList.addView(row);
            } catch (Exception ignored) { }
        }
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private String appVersion() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return "0.0.0";
        }
    }

    // ---------------- 通用：深色主题确认弹窗（统一样式规范） ----------------

    /**
     * 所有自定义弹窗共用的窗口样式：透明背景、限制最大宽度（340dp，屏幕两侧留边）、
     * 高度自适应、屏幕居中。杜绝弹窗撑满全屏。
     */
    private void styleDialogWindow(final AlertDialog dlg) {
        final android.view.Window w = dlg.getWindow();
        if (w == null) return;
        w.setBackgroundDrawableResource(android.R.color.transparent);
        int sideMargin = dp(32);
        int screenW = getResources().getDisplayMetrics().widthPixels;
        final int targetW = Math.min(dp(300), screenW - sideMargin * 2);
        WindowManager.LayoutParams lp = w.getAttributes();
        lp.width = targetW;
        lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
        lp.gravity = Gravity.CENTER;
        w.setAttributes(lp);
        // show 后 AlertDialog 会重排布局，这里再强制一次，确保宽度/居中真正生效
        dlg.setOnShowListener(d -> {
            if (dlg.getWindow() != null) {
                dlg.getWindow().setLayout(targetW, WindowManager.LayoutParams.WRAP_CONTENT);
            }
        });
    }

    /**
     * 应用内统一确认弹窗样式规范：
     * 背景 bg_card（#151f34 + #2a3859 描边 + 18dp 圆角），窗口透明；
     * 标题 16sp 粗体 #E9F0FF，正文 14sp #B9C7E4；
     * 次按钮 btn_secondary「取消」，主按钮 btn_primary「确定」，均深色主题。
     * 所有需要二次确认的操作都应走这里，保证全 App 弹窗视觉一致。
     */
    private void confirmDialog(String title, String message,
                               String positiveText, Runnable onPositive) {
        confirmDialog(title, message, positiveText, "取消", onPositive, null);
    }

    private void confirmDialog(String title, String message,
                               String positiveText, String negativeText,
                               Runnable onPositive, Runnable onNegative) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundResource(R.drawable.bg_card);
        int p = dp(20);
        box.setPadding(p, dp(24), p, dp(18));

        TextView t = new TextView(this);
        t.setText(title);
        t.setTextColor(0xFFE9F0FF);
        t.setTextSize(16);
        t.setTypeface(null, Typeface.BOLD);
        box.addView(t);

        TextView m = new TextView(this);
        m.setText(message);
        m.setTextColor(0xFFB9C7E4);
        m.setTextSize(14);
        m.setLineSpacing(dp(3), 1f);
        m.setPadding(0, dp(12), 0, 0);
        box.addView(m);

        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(22);
        btns.setLayoutParams(blp);

        Button neg = new Button(this);
        neg.setText(negativeText);
        neg.setBackgroundResource(R.drawable.btn_secondary);
        neg.setTextColor(0xFFFFFFFF);
        neg.setLayoutParams(new LinearLayout.LayoutParams(0, dp(46), 1f));
        btns.addView(neg);

        Button pos = new Button(this);
        pos.setText(positiveText);
        pos.setBackgroundResource(R.drawable.btn_primary);
        pos.setTextColor(0xFF07101E);
        pos.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(0, dp(46), 1f);
        plp.leftMargin = dp(12);
        pos.setLayoutParams(plp);
        btns.addView(pos);
        box.addView(btns);

        AlertDialog dlg = new AlertDialog.Builder(this).setView(box).create();
        styleDialogWindow(dlg);
        neg.setOnClickListener(v -> {
            dlg.dismiss();
            if (onNegative != null) onNegative.run();
        });
        pos.setOnClickListener(v -> {
            dlg.dismiss();
            if (onPositive != null) onPositive.run();
        });
        dlg.show();
    }

    /**
     * 「设备设置」弹窗：长按设备卡片弹出，可自定义设备名称（写回 n 字段），
     * 并提供二次确认删除入口。沿用统一深色卡片样式与窗口宽度规范。
     */
    private void showDeviceEditor(final String addr, final String currentName) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundResource(R.drawable.bg_card);
        int p = dp(20);
        box.setPadding(p, dp(24), p, dp(18));

        TextView title = new TextView(this);
        title.setText("设备设置");
        title.setTextColor(0xFFE9F0FF);
        title.setTextSize(16);
        title.setTypeface(null, Typeface.BOLD);
        box.addView(title);

        TextView sub = new TextView(this);
        sub.setText(addr);
        sub.setTextColor(0xFF8B9AB8);
        sub.setTextSize(12);
        sub.setSingleLine(true);
        sub.setPadding(0, dp(6), 0, 0);
        box.addView(sub);

        TextView label = new TextView(this);
        label.setText("设备名称");
        label.setTextColor(0xFFB9C7E4);
        label.setTextSize(13);
        label.setPadding(0, dp(16), 0, 0);
        box.addView(label);

        final EditText input = new EditText(this);
        input.setText(currentName == null ? "" : currentName);
        input.setSingleLine(true);
        input.setTextColor(0xFFE9F0FF);
        input.setHintTextColor(0xFF6C7B98);
        input.setHint("输入自定义名称");
        input.setTextSize(15);
        input.setBackgroundResource(R.drawable.bg_field);
        int ip = dp(14);
        input.setPadding(ip, dp(12), ip, dp(12));
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        ilp.topMargin = dp(8);
        input.setLayoutParams(ilp);
        box.addView(input);

        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(22);
        btns.setLayoutParams(blp);

        Button del = new Button(this);
        del.setText("删除");
        del.setBackgroundResource(R.drawable.btn_secondary);
        del.setTextColor(0xFFFF7A8A);
        del.setLayoutParams(new LinearLayout.LayoutParams(0, dp(46), 1f));
        btns.addView(del);

        Button save = new Button(this);
        save.setText("保存");
        save.setBackgroundResource(R.drawable.btn_primary);
        save.setTextColor(0xFF07101E);
        save.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, dp(46), 1f);
        slp.leftMargin = dp(12);
        save.setLayoutParams(slp);
        btns.addView(save);
        box.addView(btns);

        final AlertDialog dlg = new AlertDialog.Builder(this).setView(box).create();
        styleDialogWindow(dlg);

        save.setOnClickListener(v -> {
            String nn = input.getText().toString().trim();
            dlg.dismiss();
            renameDevice(addr, nn);
            toast(TextUtils.isEmpty(nn) ? "已恢复默认名称" : "已保存名称「" + nn + "」");
        });
        del.setOnClickListener(v -> {
            dlg.dismiss();
            confirmDialog("删除设备",
                    "不再保存「" + currentName + "」？\n" + addr,
                    "删除", () -> removeDevice(addr));
        });
        dlg.show();
        // 弹窗弹出后自动聚焦名称输入框，方便直接改名
        input.requestFocus();
        if (dlg.getWindow() != null) {
            dlg.getWindow().setSoftInputMode(
                    WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
                            | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
    }

    // ---------------- 我的：缓存统计与清理 ----------------

    /** 统计应用缓存大小：仅内部/外部 cache 目录，不含互传文件与历史记录。 */
    private long cacheSizeBytes() {
        long total = 0;
        total += folderSize(getCacheDir());
        File ext = getExternalCacheDir();
        if (ext != null) total += folderSize(ext);
        return total;
    }

    private long folderSize(File dir) {
        if (dir == null || !dir.exists() || !dir.isDirectory()) return 0;
        long size = 0;
        File[] children = dir.listFiles();
        if (children == null) return 0;
        for (File f : children) {
            if (f.isDirectory()) size += folderSize(f);
            else if (f.isFile()) size += f.length();
        }
        return size;
    }

    private String formatBytes(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024L * 1024) return String.format(Locale.CHINA, "%.1f KB", bytes / 1024.0);
        if (bytes < 1024L * 1024 * 1024)
            return String.format(Locale.CHINA, "%.1f MB", bytes / (1024.0 * 1024.0));
        return String.format(Locale.CHINA, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0));
    }

    private void refreshCacheSize() {
        if (cacheSizeText == null) return;
        try {
            cacheSizeText.setText("当前缓存 " + formatBytes(cacheSizeBytes()));
        } catch (Throwable t) {
            cacheSizeText.setText("当前缓存 —");
        }
    }

    /** 清理缓存二次确认：使用系统原生 Material 风格对话框。 */
    private void confirmClearCache() {
        String size;
        try {
            size = formatBytes(cacheSizeBytes());
        } catch (Throwable t) {
            size = "若干";
        }
        confirmDialog("清理缓存",
                "将清理应用缓存（" + size + "）\n\n"
                        + "互传文件与接收历史不会删除，请放心清理。",
                "清理", this::doClearCache);
    }

    /** 执行清理：仅删除 cache 目录与 WebView 缓存，绝不触碰互传文件/历史。 */
    private void doClearCache() {
        final long before = cacheSizeBytes();
        try {
            deleteContents(getCacheDir());
            File ext = getExternalCacheDir();
            if (ext != null) deleteContents(ext);
            try { webView.clearCache(true); } catch (Throwable ignore) { }
        } catch (Throwable t) {
            // 单文件占用失败不中断整体清理
        }
        final long after = cacheSizeBytes();
        toast("已清理 " + formatBytes(Math.max(0, before - after)) + " 缓存");
        refreshCacheSize();
    }

    private void deleteContents(File dir) {
        if (dir == null || !dir.exists() || !dir.isDirectory()) return;
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File f : children) deleteRecursively(f);
    }

    private void deleteRecursively(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) for (File c : children) deleteRecursively(c);
        }
        try { f.delete(); } catch (Throwable ignore) { }
    }

    // ---------------- 我的：GitHub 版本检查与更新 ----------------

    private int verCmp(String a, String b) {
        String[] pa = String.valueOf(a).split("\\.");
        String[] pb = String.valueOf(b).split("\\.");
        for (int i = 0; i < 3; i++) {
            int x = i < pa.length ? parseIntSafe(pa[i]) : 0;
            int y = i < pb.length ? parseIntSafe(pb[i]) : 0;
            if (x != y) return x - y;
        }
        return 0;
    }

    private int parseIntSafe(String s) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Exception e) {
            return 0;
        }
    }

    /** 查 GitHub 最新 Release；manual=true 时各种结果都给提示。 */
    private void checkGithubUpdate(final boolean manual) {
        if (ghChecking) {
            if (manual) toast("正在检查更新，请稍候…");
            return;
        }
        ghChecking = true;
        final String cur = appVersion();
        if (manual) {
            versionAction.setText("检查中…");
            toast("正在检查更新…");
        }
        new Thread(() -> {
            String ver = null, notes = null, apkUrl = null, err = null;
            try {
                java.net.HttpURLConnection c =
                        (java.net.HttpURLConnection) new java.net.URL(GH_RELEASE_API).openConnection();
                c.setConnectTimeout(8000);
                c.setReadTimeout(8000);
                c.setRequestProperty("Accept", "application/vnd.github+json");
                c.setRequestProperty("User-Agent", "PocketDesk-Android");
                int code = c.getResponseCode();
                if (code == 200) {
                    java.io.BufferedReader r = new java.io.BufferedReader(
                            new java.io.InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8));
                    StringBuilder sb = new StringBuilder();
                    String line;
                    while ((line = r.readLine()) != null) sb.append(line);
                    r.close();
                    org.json.JSONObject o = new org.json.JSONObject(sb.toString());
                    ver = o.optString("tag_name", "").replaceFirst("^[vV]", "");
                    notes = o.optString("body", "");
                    org.json.JSONArray assets = o.optJSONArray("assets");
                    if (assets != null) {
                        for (int i = 0; i < assets.length(); i++) {
                            org.json.JSONObject a = assets.getJSONObject(i);
                            if (String.valueOf(a.optString("name")).endsWith("-android.apk")) {
                                apkUrl = a.optString("browser_download_url");
                                break;
                            }
                        }
                    }
                } else {
                    err = code == 403 ? "GitHub 接口限流" : "GitHub 返回 " + code;
                }
                c.disconnect();
            } catch (Exception e) {
                err = e.getMessage();
            }
            if (ver == null) {
                // API 失败（限流/断网抖动）时走 releases.atom 兜底
                String[] alt = fetchAtomRelease();
                if (alt != null) {
                    ver = alt[0];
                    notes = alt[1];
                    apkUrl = alt[2];
                    err = null;
                }
            }
            final String fVer = ver, fNotes = notes, fApk = apkUrl, fErr = err;
            main.post(() -> {
                ghChecking = false;
                versionAction.setText("检查更新");
                if (fVer == null) {
                    if (manual) {
                        String hint = "网络不可用";
                        if (fErr != null && fErr.contains("限流")) {
                            hint = "GitHub 接口限流，可到发布页直接查看";
                        } else if (fErr != null && !fErr.isEmpty()) {
                            hint = fErr;
                        }
                        toast("检查更新失败：" + hint);
                    }
                    return;
                }
                if (verCmp(cur, fVer) >= 0) {
                    if (manual) toast("已是最新版本 v" + cur);
                    return;
                }
                if (fApk == null) {
                    if (manual) toast("新版本 v" + fVer + " 暂无 APK 包，请到 GitHub 发布页下载");
                    return;
                }
                showUpdateDialog(fVer, fApk, fNotes);
            });
        }, "pd-gh-update").start();
    }

    /** 解析 releases.atom 第一条 entry：返回 [版本, 说明, APK 直链]，失败返回 null。 */
    private String[] fetchAtomRelease() {
        try {
            java.net.HttpURLConnection c =
                    (java.net.HttpURLConnection) new java.net.URL(GH_RELEASE_ATOM).openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(8000);
            c.setRequestProperty("User-Agent", "PocketDesk-Android");
            String ver = null;
            String notes = "";
            if (c.getResponseCode() == 200) {
                java.io.BufferedReader r = new java.io.BufferedReader(
                        new java.io.InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8));
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = r.readLine()) != null) sb.append(line);
                r.close();
                String xml = sb.toString();
                java.util.regex.Matcher m = java.util.regex.Pattern
                        .compile("releases/tag/(v[0-9]+(?:\\.[0-9]+)+)").matcher(xml);
                if (m.find()) {
                    ver = m.group(1).replaceFirst("^[vV]", "");
                    java.util.regex.Matcher cm = java.util.regex.Pattern
                            .compile("<content[^>]*>([\\s\\S]*?)</content>").matcher(xml);
                    if (cm.find()) {
                        notes = cm.group(1)
                                .replace("&lt;", "<").replace("&gt;", ">")
                                .replace("&quot;", "\"").replace("&#39;", "'")
                                .replace("&amp;", "&")
                                .replaceAll("<[^>]+>", "\n")
                                .replaceAll("\\n{2,}", "\n").trim();
                    }
                }
            }
            c.disconnect();
            if (ver == null) {
                return null;
            }
            // APK 直链按 CI 命名规则拼接，HEAD 确认存在再用
            String guess = "https://github.com/jycao2/pocketdesk/releases/download/v"
                    + ver + "/PocketDesk-v" + ver + "-android.apk";
            return new String[]{ver, notes, urlExists(guess) ? guess : null};
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean urlExists(String u) {
        try {
            java.net.HttpURLConnection c =
                    (java.net.HttpURLConnection) new java.net.URL(u).openConnection();
            c.setConnectTimeout(6000);
            c.setReadTimeout(6000);
            c.setRequestMethod("HEAD");
            c.setRequestProperty("User-Agent", "PocketDesk-Android");
            int code = c.getResponseCode();
            c.disconnect();
            return code == 200;
        } catch (Exception e) {
            return false;
        }
    }

    /** 发现新版本的深色弹窗：更新说明可滚动，点「立即更新」走系统下载器。 */
    private void showUpdateDialog(String ver, String apkUrl, String notes) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundResource(R.drawable.bg_card);
        int p = dp(20);
        box.setPadding(p, dp(22), p, dp(16));

        TextView title = new TextView(this);
        title.setText("发现新版本 v" + ver);
        title.setTextColor(0xFFEAF1FF);
        title.setTextSize(17);
        title.setTypeface(null, Typeface.BOLD);
        box.addView(title);

        TextView sub = new TextView(this);
        sub.setText("当前 v" + appVersion() + " → 新版本 v" + ver);
        sub.setTextColor(0xFF8B9AB8);
        sub.setTextSize(13);
        sub.setPadding(0, dp(8), 0, 0);
        box.addView(sub);

        ScrollView sv = new ScrollView(this);
        LinearLayout.LayoutParams svlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(240));
        svlp.topMargin = dp(14);
        sv.setLayoutParams(svlp);
        TextView body = new TextView(this);
        body.setText(TextUtils.isEmpty(notes) ? "本次更新暂无说明。" : notes);
        body.setTextColor(0xFFC6D3EE);
        body.setTextSize(13);
        body.setLineSpacing(dp(3), 1f);
        sv.addView(body);
        box.addView(sv);

        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(18);
        btns.setLayoutParams(blp);

        Button later = new Button(this);
        later.setText("稍后再说");
        later.setBackgroundResource(R.drawable.btn_secondary);
        later.setTextColor(0xFFFFFFFF);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                0, dp(46), 1f);
        later.setLayoutParams(llp);
        btns.addView(later);

        Button go = new Button(this);
        go.setText("立即更新");
        go.setBackgroundResource(R.drawable.btn_primary);
        go.setTextColor(0xFF07101E);
        go.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(
                0, dp(46), 1f);
        glp.leftMargin = dp(12);
        go.setLayoutParams(glp);
        btns.addView(go);

        box.addView(btns);

        final AlertDialog dlg = new AlertDialog.Builder(this)
                .setView(box)
                .create();
        styleDialogWindow(dlg);
        later.setOnClickListener(v -> dlg.dismiss());
        go.setOnClickListener(v -> {
            dlg.dismiss();
            startUpdateDownload(apkUrl);
        });
        dlg.show();
    }

    private void discover() {
        Button btn = findViewById(R.id.discoverBtn);
        btn.setEnabled(false);
        discoverProgress.setVisibility(android.view.View.VISIBLE);
        deviceSpinner.setVisibility(android.view.View.GONE);
        statusText.setText("正在搜索局域网中的电脑…");

        new Thread(() -> {
            List<String> found = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            DatagramSocket socket = null;
            try {
                socket = new DatagramSocket(0);
                socket.setBroadcast(true);
                socket.setSoTimeout(400);
                byte[] data = MAGIC.getBytes(StandardCharsets.UTF_8);
                DatagramPacket packet = new DatagramPacket(data, data.length,
                        InetAddress.getByName("255.255.255.255"), DISCOVERY_PORT);
                socket.send(packet);

                long deadline = System.currentTimeMillis() + 3000;
                byte[] buf = new byte[2048];
                Pattern portPattern = Pattern.compile("\"port\"\\s*:\\s*(\\d+)");
                Pattern ipsPattern = Pattern.compile("\"ips\"\\s*:\\s*\\[([^\\]]*)\\]");
                Pattern ipPattern = Pattern.compile("\"(\\d+\\.\\d+\\.\\d+\\.\\d+)\"");
                while (System.currentTimeMillis() < deadline) {
                    try {
                        DatagramPacket reply = new DatagramPacket(buf, buf.length);
                        socket.receive(reply);
                        String json = new String(reply.getData(), 0, reply.getLength(), StandardCharsets.UTF_8);
                        if (!json.contains("PocketDesk")) continue;
                        int port = 8788;
                        Matcher m = portPattern.matcher(json);
                        if (m.find()) {
                            try { port = Integer.parseInt(m.group(1)); } catch (NumberFormatException ignored) { }
                        }
                        List<String> ips = new ArrayList<>();
                        Matcher im = ipsPattern.matcher(json);
                        if (im.find()) {
                            Matcher sm = ipPattern.matcher(im.group(1));
                            while (sm.find()) ips.add(sm.group(1));
                        }
                        if (ips.isEmpty()) ips.add(reply.getAddress().getHostAddress());
                        for (String ip : ips) {
                            if (ip.startsWith("127.") || ip.startsWith("169.254.") || ip.startsWith("198.18.")) continue;
                            String url = "http://" + ip + ":" + port;
                            if (seen.add(url)) found.add(url);
                        }
                    } catch (SocketTimeoutException ignored) {
                        // 继续等待应答
                    }
                }
            } catch (IOException e) {
                main.post(() -> statusText.setText("搜索失败：" + e.getMessage()));
            } finally {
                if (socket != null) socket.close();
            }

            final List<String> result = found;
            main.post(() -> {
                btn.setEnabled(true);
                discoverProgress.setVisibility(android.view.View.GONE);
                if (result.isEmpty()) {
                    statusText.setText("没有找到电脑。请确认电脑端服务已启动，\n且手机与电脑在同一 Wi-Fi；也可手动输入地址。");
                    Toast.makeText(MainActivity.this, "未发现电脑，请手动输入地址", Toast.LENGTH_LONG).show();
                } else {
                    ArrayAdapter<String> adapter = new ArrayAdapter<>(MainActivity.this,
                            R.layout.spinner_item, result);
                    adapter.setDropDownViewResource(R.layout.spinner_dropdown_item);
                    deviceSpinner.setAdapter(adapter);
                    deviceSpinner.setBackground(getResources().getDrawable(R.drawable.bg_field));
                    deviceSpinner.setPopupBackgroundResource(R.drawable.bg_dropdown);
                    deviceSpinner.setVisibility(android.view.View.VISIBLE);
                    statusText.setText("找到 " + result.size() + " 台电脑，选中后点「连接电脑」");
                    statusText.setTextColor(0xFFFFFFFF);
                    Toast.makeText(MainActivity.this, "发现 " + result.size() + " 台电脑", Toast.LENGTH_SHORT).show();
                }
            });
        }, "pocketdesk-discover").start();
    }

    @Override
    public void onBackPressed() {
        if (webPanel.getVisibility() == View.VISIBLE) {
            webView.evaluateJavascript(
                    "(function(){try{return window.pocketDeskBack&&window.pocketDeskBack()?1:0}"
                            + "catch(e){return 0}})()",
                    value -> {
                        if (!"1".equals(value)) main.post(this::showHome);
                    });
        } else if (transferPanel.getVisibility() == View.VISIBLE) {
            if (transferTextView.getVisibility() == View.VISIBLE
                    || transferHistoryView.getVisibility() == View.VISIBLE) {
                showTransferHome();
            } else {
                showNav("me");
            }
        } else if (addPanel.getVisibility() == View.VISIBLE) {
            showHome();
        } else if (mePanel.getVisibility() == View.VISIBLE) {
            showHome();
        } else {
            super.onBackPressed();
        }
    }
}
