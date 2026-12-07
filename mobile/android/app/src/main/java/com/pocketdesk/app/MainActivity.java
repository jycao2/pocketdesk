package com.pocketdesk.app;

import android.app.Activity;
import android.app.DownloadManager;
import android.content.BroadcastReceiver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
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
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;

import java.io.File;
import java.io.IOException;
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
    private static final String SCAN_PAGE = "file:///android_asset/scanner.html";

    private SharedPreferences prefs;
    private final Handler main = new Handler(Looper.getMainLooper());

    private LinearLayout homePanel;
    private LinearLayout webPanel;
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

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        prefs = getSharedPreferences(PREF, MODE_PRIVATE);
        homePanel = findViewById(R.id.homePanel);
        webPanel = findViewById(R.id.webPanel);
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
        applyMode(prefs.getString(KEY_MODE, "lan"));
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
            statusText.setText("公网模式：手机需使用移动流量（支持 IPv6），\n电脑端服务保持运行。");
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
            try {
                return getPackageManager()
                        .getPackageInfo(getPackageName(), 0).versionName;
            } catch (PackageManager.NameNotFoundException e) {
                return "0.0.0";
            }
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

        /** 扫码页取消 */
        @JavascriptInterface
        public void closeScanner() {
            main.post(() -> showHome());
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

    /** 从代理地址的 asset 参数里取原始 APK 文件名，取不到就用默认名。 */
    private String desiredFileName(String url) {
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
    }

    @Override
    protected void onDestroy() {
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
        homePanel.setVisibility(android.view.View.GONE);
        webPanel.setVisibility(android.view.View.VISIBLE);
        findViewById(R.id.topBar).setVisibility(android.view.View.GONE);  // 扫码页不需要顶栏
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

    /** 按地址类型自动切模式并加载页面。 */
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
        applyImmersiveMode(false);
        findViewById(R.id.topBar).setVisibility(android.view.View.VISIBLE);  // 扫码完成恢复顶栏
        homePanel.setVisibility(android.view.View.GONE);
        webPanel.setVisibility(android.view.View.VISIBLE);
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

    private void showHome() {
        applyImmersiveMode(false);
        webView.stopLoading();
        webView.loadUrl("about:blank");  // 离开扫码页时释放摄像头
        webPanel.setVisibility(android.view.View.GONE);
        homePanel.setVisibility(android.view.View.VISIBLE);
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
        if (webPanel.getVisibility() == android.view.View.VISIBLE) {
            webView.evaluateJavascript(
                    "(function(){try{return window.pocketDeskBack&&window.pocketDeskBack()?1:0}"
                            + "catch(e){return 0}})()",
                    value -> {
                        if (!"1".equals(value)) main.post(this::showHome);
                    });
        } else {
            super.onBackPressed();
        }
    }
}
