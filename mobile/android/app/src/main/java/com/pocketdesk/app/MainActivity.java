package com.pocketdesk.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ContentValues;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.PackageInstaller;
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
import android.view.inputmethod.InputMethodManager;
import android.webkit.DownloadListener;
import android.webkit.ConsoleMessage;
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
    private static final int REQ_NOTIF_PERM = 7005;
    private static final String SCAN_PAGE = "file:///android_asset/scanner.html";

    private SharedPreferences prefs;
    private final Handler main = new Handler(Looper.getMainLooper());
    /** 当前前台实例：安装结果广播需要由 Activity 拉起系统确认界面（后台启动 Activity 会被拦）。 */
    private static java.lang.ref.WeakReference<MainActivity> sInstance =
            new java.lang.ref.WeakReference<>(null);

    private LinearLayout navShell;
    private ScrollView homePanel;
    private ScrollView mePanel;
    private ScrollView addPanel;
    private LinearLayout deviceList;
    private TextView deviceEmpty;
    /** 已保存设备的在线状态缓存：1=在线 2=离线；无记录=检测中。 */
    private final java.util.Map<String, Integer> onlineState =
            new java.util.concurrent.ConcurrentHashMap<>();
    /** 正在探测中的地址，避免同一台机器并发打好几个请求。 */
    private final java.util.Set<String> onlineProbing = java.util.Collections.newSetFromMap(
            new java.util.concurrent.ConcurrentHashMap<String, Boolean>());
    private boolean homeProbing = false;
    private TextView fabBtn;
    private Button navHomeBtn;
    private Button navMeBtn;
    private TextView myVersion;
    private TextView betaTag;
    private TextView betaTagHome;
    private TextView homeSubtitle;
    private TextView versionAction;
    private TextView cacheSizeText;
    private TextView logSizeText;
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
    /** 本次扫描到的设备（不回放历史缓存：对方不在了就不该继续显示）。 */
    private final java.util.List<String> scannedDevices = new java.util.ArrayList<>();
    private boolean transferScanning = false;
    private Uri pendingTransferUri = null;
    private String pendingTransferName = null;
    private long pendingTransferSize = 0;
    private boolean historyMultiMode = false;
    private final java.util.Set<Integer> historySelected = new java.util.HashSet<>();
    private boolean transferReceiverRegistered = false;
    /** 当前展示中的「是否接收」弹窗：离开应用时统一回绝。 */
    private AlertDialog receiveDialog;
    /** 正在显示环形进度的互传卡片（接收方）。 */
    private TransferCard progressCard;
    private String progressToken;
    /** 接收方还没点「接收」的请求 token：对方取消 / 回到前台重弹时用来对号。 */
    private String waitingOfferToken;
    /** 接收方自己点了「取消接收」的 token：收尾回调据此不再报「失败」。 */
    private String receiveCancelToken;
    /** 发送方弹窗（等待确认 / 传输中）。 */
    private TransferCard sendCard;
    /** 接收进度出口：TransferService 在 HTTP 线程回调，这里 post 回主线程画环。 */
    private final TransferService.TransferProgress progressSink = new TransferService.TransferProgress() {
        @Override
        public void onProgress(String token, final long done, final long total) {
            if (progressCard == null || !token.equals(progressToken)) return;
            main.post(() -> {
                if (progressCard != null && token.equals(progressToken)) progressCard.progress(done, total);
            });
        }

        @Override
        public void onFinish(String token, final boolean ok, final String path) {
            if (progressCard == null || !token.equals(progressToken)) return;
            // 用户自己点了「取消接收」：界面已经显示「已取消」，别再被失败态盖掉
            if (token.equals(receiveCancelToken)) {
                receiveCancelToken = null;
                TransferService.setProgressSink(null);
                return;
            }
            main.post(() -> {
                if (progressCard == null || !token.equals(progressToken)) return;
                if (ok) {
                    // saveFile 返回的是 content:// 或绝对路径，直接摆给用户很难看，统一说人话
                    progressCard.finishOk("已保存到「下载 / PocketDesk」");
                    toast("文件已接收");
                } else {
                    progressCard.finishFail("文件没有完整收到，请让对方重新发送");
                }
            });
            TransferService.setProgressSink(null);
        }
    };
    private final BroadcastReceiver transferOfferReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            try {
                String action = intent.getAction();
                if ("com.pocketdesk.TRANSFER_CANCEL".equals(action)) {
                    onPeerCancelled(intent.getStringExtra("token"));
                    return;
                }
                showReceiveDialog(intent.getStringExtra("token"),
                        intent.getStringExtra("name"), intent.getStringExtra("size"),
                        intent.getStringExtra("from"), intent.getStringExtra("kind"));
            } catch (Throwable t) {
                Logs.e("Transfer", "处理接收请求失败", t);
            }
        }
    };

    /** 发送方点了取消：把还在等确认的卡片收掉，别让人对着空气点「接收」。 */
    private void onPeerCancelled(String token) {
        if (token == null) return;
        if (token.equals(waitingOfferToken)) {
            waitingOfferToken = null;
            if (receiveDialog != null && receiveDialog.isShowing()) {
                receiveDialog.dismiss();
                receiveDialog = null;
            }
            toast("对方取消了发送");
            Logs.i("Transfer", "对方取消投送，已收起接收卡片 token=" + token);
        }
    }

    /** 回到前台时补弹上次没处理的接收请求（含离开应用期间收到的）。 */
    private void showPendingOfferIfAny() {
        if (!appVisible) return;
        if (progressCard != null && progressCard.isShowing()) return;
        if (sendCard != null && sendCard.isShowing()) return;
        if (waitingOfferToken != null) return;
        java.util.List<String[]> list = TransferService.pendingOffers();
        if (list.isEmpty()) return;
        String[] o = list.get(list.size() - 1);   // 只弹最新一条，其余的等这条处理完再说
        Logs.i("Transfer", "回到前台补弹接收请求 token=" + o[0] + " name=" + o[2]);
        showReceiveDialog(o[0], o[2], o[3], o[4], o[1]);
    }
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
    /** WebView 当前是否正承载电脑控制面板（而非扫码页/空白页）。
     * 为 true 时切到首页等原生页只隐藏、不销毁，保住 WebSocket 不断连。 */
    private boolean webAlive = false;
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
        sInstance = new java.lang.ref.WeakReference<>(this);
        // 日志要先于任何业务初始化：崩溃处理器 + 日志目录
        Logs.init(this);
        Logs.i("App", "启动 v" + appVersionLabel()
                + "，机型 " + Build.MANUFACTURER + " " + Build.MODEL
                + "，Android " + Build.VERSION.RELEASE + "（API " + Build.VERSION.SDK_INT + "）");
        setContentView(R.layout.activity_main);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        prefs = getSharedPreferences(PREF, MODE_PRIVATE);
        requestNotifPermissionOnce();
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
        betaTag = findViewById(R.id.betaTag);
        betaTagHome = findViewById(R.id.betaTagHome);
        homeSubtitle = findViewById(R.id.homeSubtitle);
        versionAction = findViewById(R.id.versionAction);
        cacheSizeText = findViewById(R.id.cacheSizeText);
        logSizeText = findViewById(R.id.logSizeText);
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
        findViewById(R.id.logRow).setOnClickListener(v -> showLogPanel());
        applyBetaMarks();
        // 局域网互传（AirDrop 风格）
        findViewById(R.id.transferRow).setOnClickListener(v -> showTransfer());
        // 点雷达中间的「我」= 重新扫描；按下给一点缩放反馈，让人知道这里能点
        View radarBox = findViewById(R.id.radarBox);
        radarBox.setOnClickListener(v -> {
            if (transferScanning) {
                toast("正在扫描，稍等一下");
                return;
            }
            scanTransferDevices();
        });
        radarBox.setOnTouchListener((v, e) -> {
            if (e.getAction() == android.view.MotionEvent.ACTION_DOWN) {
                v.animate().scaleX(0.94f).scaleY(0.94f).setDuration(110).start();
            } else if (e.getAction() == android.view.MotionEvent.ACTION_UP
                    || e.getAction() == android.view.MotionEvent.ACTION_CANCEL) {
                v.animate().scaleX(1f).scaleY(1f).setDuration(110).start();
            }
            return false;
        });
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
        // 上次异常退出的话，给个可复制的日志框（互传闪退这类问题靠它定位）
        main.postDelayed(this::showCrashLogIfAny, 800);
    }

    /**
     * 上次异常退出：把堆栈展示出来，可复制，也可直接导出全部日志去分享。
     * 标记在读取后清除，不会每次启动都弹；日志本身按滚动策略保留，不会被删掉。
     */
    private void showCrashLogIfAny() {
        try {
            if (!Logs.hasPendingCrash()) return;
            final String log = Logs.consumePendingCrash();
            if (log == null || log.isEmpty()) return;

            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setBackgroundResource(R.drawable.bg_card);
            int p = dp(20);
            box.setPadding(p, dp(20), p, dp(16));

            TextView title = new TextView(this);
            title.setText("上次运行时异常退出");
            title.setTextColor(0xFFFFCB6B);
            title.setTextSize(15);
            title.setTypeface(null, Typeface.BOLD);
            box.addView(title);

            TextView tip = new TextView(this);
            tip.setText("已记录崩溃日志。导出后发给开发者，或直接在「我的 → 运行日志」里导出全部记录。");
            tip.setTextColor(0xFF8B9AB8);
            tip.setTextSize(12);
            tip.setPadding(0, dp(8), 0, dp(10));
            box.addView(tip);

            ScrollView sv = new ScrollView(this);
            TextView content = new TextView(this);
            content.setText(log.length() > 4000
                    ? log.substring(0, 4000) + "\n…（完整日志请点「导出」）"
                    : log);
            content.setTextColor(0xFFDCE7FF);
            content.setTextSize(10);
            content.setTypeface(Typeface.MONOSPACE);
            content.setTextIsSelectable(true);
            sv.addView(content);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(240));
            box.addView(sv, slp);

            LinearLayout btns = new LinearLayout(this);
            btns.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            blp.topMargin = dp(14);
            box.addView(btns, blp);

            final AlertDialog dlg = new AlertDialog.Builder(this).setView(box).create();
            styleDialogWindow(dlg);

            Button close = new Button(this);
            close.setText("关闭");
            close.setTextSize(13);
            close.setBackgroundResource(R.drawable.btn_secondary);
            close.setTextColor(0xFFFFFFFF);
            close.setLayoutParams(new LinearLayout.LayoutParams(0, dp(44), 1f));
            btns.addView(close);

            Button copy = new Button(this);
            copy.setText("复制");
            copy.setTextSize(13);
            copy.setBackgroundResource(R.drawable.btn_secondary);
            copy.setTextColor(0xFFFFFFFF);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, dp(44), 1f);
            clp.leftMargin = dp(8);
            copy.setLayoutParams(clp);
            btns.addView(copy);

            Button export = new Button(this);
            export.setText("导出");
            export.setTextSize(13);
            export.setBackgroundResource(R.drawable.btn_primary);
            export.setTextColor(0xFF07101E);
            export.setTypeface(null, Typeface.BOLD);
            LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(0, dp(44), 1f);
            elp.leftMargin = dp(8);
            export.setLayoutParams(elp);
            btns.addView(export);

            close.setOnClickListener(v -> dlg.dismiss());
            copy.setOnClickListener(v -> {
                copyToClipboard(log);
                toast("已复制崩溃日志");
                dlg.dismiss();
            });
            export.setOnClickListener(v -> {
                dlg.dismiss();
                saveLogToPhone();
            });
            dlg.setOnDismissListener(d -> crashDialogVisible = false);
            crashDialogVisible = true;
            try { dlg.show(); } catch (Throwable ignore) { }
        } catch (Throwable ignore) { }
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
            addressEdit.setHint("粘贴公网地址，如 http://[2409:..]:18788");
            statusText.setText("首次连接需在电脑窗口查看 6 位配对码。\n公网模式：手机使用移动流量（需支持 IPv6），电脑端服务保持运行。");
        } else {
            modeHint.setText("电脑和手机连同一个 Wi-Fi，点「自动发现」即可找到电脑。");
            addressEdit.setHint("例如 http://192.168.1.10:18788");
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
                webAlive = false;  // 已被错误页覆盖，下次点设备需重新加载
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
                webAlive = false;  // 已被错误页覆盖，下次点设备需重新加载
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
            public boolean onConsoleMessage(ConsoleMessage msg) {
                // 网页 JS 报错也记一份：电脑页白屏/脚本崩时能直接看到原因
                try {
                    if (msg != null && msg.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                        Logs.e("Web", msg.message() + "  @" + msg.sourceId() + ":" + msg.lineNumber());
                    }
                } catch (Throwable ignore) { }
                return false;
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

        /** 全屏输入条：显式弹/收软键盘（沉浸式下部分机型点输入框不弹键盘）。 */
        @JavascriptInterface
        public void keyboard(final boolean show) {
            main.post(() -> {
                try {
                    InputMethodManager imm = (InputMethodManager)
                            getSystemService(Context.INPUT_METHOD_SERVICE);
                    if (imm == null) return;
                    if (show) {
                        webView.requestFocus();
                        imm.showSoftInput(webView, InputMethodManager.SHOW_IMPLICIT);
                    } else {
                        imm.hideSoftInputFromWindow(webView.getWindowToken(), 0);
                    }
                } catch (Throwable ignore) { }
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
    /** 下载完成事件只处理一次：广播与轮询两条通道都会调 handleUpdateDownload。 */
    private boolean updateHandled = false;
    /** 当前 Activity 是否在前台：前台直接弹安装，后台发通知（Android 10+ 不允许后台启动界面）。 */
    private boolean appVisible = false;
    /** 已下载待安装的更新包：回到前台自动续装。 */
    private File pendingInstall = null;
    private Runnable updatePollTask = null;
    private long updateStartAt = 0;
    /** 崩溃弹窗是否正在显示：避免启动时的「已下载更新」提示叠在上面。 */
    private boolean crashDialogVisible = false;
    /** 启动后只检查一次「下载好但没装」的更新包。 */
    private boolean checkedDownloadedUpdate = false;

    private static final String CHANNEL_UPDATE = "pocketdesk_update";

    private final BroadcastReceiver updateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            // 广播里抛出的任何异常都会直接干掉进程（用户侧表现就是「点更新后闪退」），全部兜住
            try {
                long id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1);
                Logs.i("Update", "下载完成广播 id=" + id);
                handleUpdateDownload(id);
            } catch (Throwable t) {
                Logs.e("Update", "下载完成处理失败", t);
                toast("更新包处理失败：" + t.getMessage());
            }
        }
    };

    private File pendingApk = null;

    /**
     * 查询下载状态：跑完就安装（前台）或发通知（后台），还在下就等。
     * 广播和轮询都走这里，updateHandled 保证只执行一次。
     */
    private void handleUpdateDownload(long id) {
        if (id < 0 || id != updateDownloadId || updateHandled) {
            return;
        }
        DownloadManager dm = (DownloadManager) getSystemService(DOWNLOAD_SERVICE);
        if (dm == null) {
            toast("系统下载服务不可用，请稍后重试");
            return;
        }
        int status = -1;
        int reasonCode = 0;
        String localUri = null;
        Cursor c = null;
        try {
            c = dm.query(new DownloadManager.Query().setFilterById(id));
            if (c != null && c.moveToFirst()) {
                status = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
                reasonCode = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON));
                localUri = c.getString(c.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI));
            }
        } catch (Throwable t) {
            Logs.e("Update", "查询下载状态失败", t);
        } finally {
            if (c != null) try { c.close(); } catch (Throwable ignore) { }
        }

        if (status == DownloadManager.STATUS_PENDING
                || status == DownloadManager.STATUS_RUNNING
                || status == DownloadManager.STATUS_PAUSED) {
            return;   // 还在下载，轮询继续等
        }
        updateHandled = true;
        stopUpdatePolling();

        if (status == DownloadManager.STATUS_SUCCESSFUL) {
            File apk = resolveDownloadedApk(localUri);
            if (apk != null && apk.exists() && apk.length() > 0) {
                onUpdateDownloaded(apk);
            } else {
                Logs.e("Update", "下载标记成功但文件不存在，uri=" + localUri);
                toast("更新包下载完成但文件缺失，请重新检查更新");
            }
        } else {
            String reason = status < 0 ? "未获取到下载状态" : "错误码 " + reasonCode;
            Logs.e("Update", "下载失败 status=" + status + " reason=" + reason);
            toast("更新包下载失败（" + reason + "），请稍后重试");
        }
    }

    /** 用 DownloadManager 返回的真实路径定位 APK，取不到再退回约定目录。 */
    private File resolveDownloadedApk(String localUri) {
        try {
            if (localUri != null) {
                Uri u = Uri.parse(localUri);
                if ("file".equals(u.getScheme()) && u.getPath() != null) {
                    File f = new File(u.getPath());
                    if (f.exists()) return f;
                }
            }
        } catch (Throwable ignore) { }
        File dir = getExternalFilesDir("update");
        return new File(dir == null ? getFilesDir() : dir,
                updateFileName == null ? "PocketDesk-update.apk" : updateFileName);
    }

    /** 下载完成：前台直接弹安装器；后台发通知，点一下即可安装（回到前台也会自动弹）。 */
    private void onUpdateDownloaded(File apk) {
        Logs.i("Update", "下载完成 apk=" + apk.getAbsolutePath() + " size=" + apk.length());
        if (appVisible) {
            toast("更新包下载完成，正在打开安装…");
            installApk(apk);
        } else {
            pendingInstall = apk;
            notifyUpdateReady(apk);
        }
    }

    /** 后台下载完成通知：Android 10+ 禁止后台启动界面，用通知让用户点一下进前台安装。 */
    private void notifyUpdateReady(File apk) {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                NotificationChannel ch = new NotificationChannel(CHANNEL_UPDATE, "应用更新",
                        NotificationManager.IMPORTANCE_HIGH);
                ch.setDescription("新版本下载完成提醒");
                nm.createNotificationChannel(ch);
            }
            Intent it = new Intent(this, MainActivity.class);
            it.putExtra("install_apk", apk.getAbsolutePath());
            it.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                flags |= PendingIntent.FLAG_IMMUTABLE;
            }
            PendingIntent pi = PendingIntent.getActivity(this, 7101, it, flags);
            Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new Notification.Builder(this, CHANNEL_UPDATE)
                    : new Notification.Builder(this);
            b.setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setContentTitle("PocketDesk 更新已下载")
                    .setContentText("点击安装新版本")
                    .setAutoCancel(true)
                    .setContentIntent(pi)
                    .setPriority(Notification.PRIORITY_HIGH);
            nm.notify(7101, b.build());
            Logs.i("Update", "后台完成，已发安装提醒通知");
        } catch (Throwable t) {
            Logs.e("Update", "发送更新通知失败", t);
        }
    }

    /** 广播可能被 ROM 拦（DownloadManager 是另一个进程），再加一层轮询兜底。 */
    private void startUpdatePolling() {
        stopUpdatePolling();
        updateStartAt = System.currentTimeMillis();
        updatePollTask = new Runnable() {
            @Override
            public void run() {
                if (updateDownloadId < 0 || updateHandled) return;
                if (System.currentTimeMillis() - updateStartAt > 20L * 60 * 1000) {
                    Logs.w("Update", "等待下载完成超时，停止轮询");
                    updatePollTask = null;
                    return;
                }
                try {
                    handleUpdateDownload(updateDownloadId);
                } catch (Throwable t) {
                    Logs.e("Update", "轮询下载状态失败", t);
                }
                if (!updateHandled && updatePollTask != null) {
                    main.postDelayed(updatePollTask, 1500);
                }
            }
        };
        main.postDelayed(updatePollTask, 1500);
    }

    private void stopUpdatePolling() {
        if (updatePollTask != null) {
            main.removeCallbacks(updatePollTask);
            updatePollTask = null;
        }
    }

    /** 通过系统 DownloadManager 下载更新包（通知栏自带进度条）。任何异常都只提示，不闪退。 */
    private void startUpdateDownload(String url) {
        Logs.i("Update", "开始下载 url=" + url);
        try {
            String abs = absolutize(url);
            if (abs == null) {
                Logs.e("Update", "地址无效 url=" + url
                        + " webView=" + (webView == null ? "null" : webView.getUrl()));
                toast("更新地址无效，请重试");
                return;
            }
            registerUpdateReceiver();
            String fileName = desiredFileName(abs);
            updateFileName = fileName;
            updateHandled = false;
            pendingInstall = null;
            DownloadManager dm = (DownloadManager) getSystemService(DOWNLOAD_SERVICE);
            if (dm == null) {
                toast("系统下载服务不可用，请稍后重试");
                return;
            }
            // 目标文件已存在时 DownloadManager 会直接失败（ERROR_FILE_ALREADY_EXISTS），先删掉
            File dir = getExternalFilesDir("update");
            File target = new File(dir == null ? getFilesDir() : dir, fileName);
            if (target.exists()) {
                Logs.i("Update", "已存在同名安装包，先删除：" + target.getAbsolutePath());
                target.delete();
            }
            DownloadManager.Request req = new DownloadManager.Request(Uri.parse(abs));
            req.setTitle("PocketDesk 更新包");
            req.setDescription("下载完成后将自动提示安装");
            req.setMimeType("application/vnd.android.package-archive");
            req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            req.setDestinationInExternalFilesDir(this, "update", fileName);
            updateDownloadId = dm.enqueue(req);
            Logs.i("Update", "任务已创建 id=" + updateDownloadId + " file=" + fileName);
            toast("开始下载更新，可在通知栏查看进度");
            startUpdatePolling();
        } catch (Throwable t) {
            updateDownloadId = -1;
            updateHandled = true;
            Logs.e("Update", "创建下载任务失败", t);
            toast("下载任务创建失败：" + t.getMessage());
        }
    }

    private void registerUpdateReceiver() {
        if (updateReceiverRegistered) {
            return;
        }
        try {
            // 必须 EXPORTED：DownloadManager 由系统另一个进程发广播，
            // NOT_EXPORTED 在部分 ROM 上收不到，表现为「下载完了不弹安装」。
            ContextCompat.registerReceiver(this, updateReceiver,
                    new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE),
                    ContextCompat.RECEIVER_EXPORTED);
            updateReceiverRegistered = true;
        } catch (Throwable t) {
            // 注册失败也不致命：轮询通道仍会完成安装
            Logs.e("Update", "注册下载完成广播失败", t);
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

    /**
     * 安装更新包。缺「安装未知应用」权限时先引导去开启，返回后自动续装。
     *
     * 优先走 PackageInstaller 会话安装：MIUI 等国产 ROM 对「用 content:// 拉起安装器」支持很差，
     * 会静默返回、界面根本不弹（用户侧表现就是「下载完了没反应」）；把 APK 流进系统会话由系统
     * 自己弹确认框，兼容性最好。会话失败再退回 ACTION_VIEW 兜底。
     */
    private void installApk(final File apk) {
        try {
            if (apk == null || !apk.exists() || apk.length() == 0) {
                Logs.e("Update", "安装包不存在：" + (apk == null ? "null" : apk.getAbsolutePath()));
                toast("安装包不存在，请重新下载");
                return;
            }
            if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
                pendingApk = apk;
                Logs.w("Update", "缺少「安装未知应用」权限，跳设置页引导");
                toast("请允许 PocketDesk 安装应用，返回后会自动继续安装");
                try {
                    startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:" + getPackageName())));
                } catch (Exception ignore) {
                    // 个别 ROM 没有该设置页，忽略即可
                }
                return;
            }
        } catch (Throwable t) {
            Logs.e("Update", "安装前检查失败", t);
        }
        toast("正在准备安装，稍候…");
        if (installViaIntent(apk)) return;
        // 兜底：把 APK 写进系统安装会话（个别 ROM 不认 content:// 时用这条路）
        Logs.w("Update", "ACTION_VIEW 不可用，改用系统会话安装");
        new Thread(() -> {
            final String err = installViaSession(apk);
            if (err != null) {
                main.post(() -> toast("无法启动安装：" + err + "（可在通知栏点开下载好的安装包）"));
            }
        }, "pd-install").start();
    }

    /** 把 APK 写进系统安装会话，由系统弹确认框。返回 null 表示提交成功。 */
    private String installViaSession(File apk) {
        PackageInstaller.Session session = null;
        try {
            PackageInstaller installer = getPackageManager().getPackageInstaller();
            PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(
                    PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            params.setAppPackageName(getPackageName());
            int sessionId = installer.createSession(params);
            session = installer.openSession(sessionId);
            InputStream in = new java.io.FileInputStream(apk);
            OutputStream out = session.openWrite("base.apk", 0, apk.length());
            try {
                byte[] buf = new byte[65536];
                int n;
                long total = 0;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    total += n;
                }
                session.fsync(out);
                Logs.i("Update", "安装会话写入完成 " + total + " 字节 → id=" + sessionId);
            } finally {
                try { out.close(); } catch (Throwable ignore) { }
                try { in.close(); } catch (Throwable ignore) { }
            }
            Intent cb = new Intent(this, InstallResultReceiver.class);
            cb.setAction(InstallResultReceiver.ACTION);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                // 系统要往结果 Intent 里塞 status，必须是可变 PendingIntent
                flags |= PendingIntent.FLAG_MUTABLE;
            }
            PendingIntent pi = PendingIntent.getBroadcast(this, sessionId, cb, flags);
            session.commit(pi.getIntentSender());
            Logs.i("Update", "安装会话已提交，等待系统确认");
            return null;
        } catch (Throwable t) {
            Logs.e("Update", "会话安装异常", t);
            String msg = t.getMessage();
            return t.getClass().getSimpleName() + (msg == null ? "" : ": " + msg);
        } finally {
            if (session != null) {
                try { session.close(); } catch (Throwable ignore) { }
            }
        }
    }

    /**
     * 供安装结果广播回调：由前台 Activity 拉起系统「安装确认」界面。
     * 直接在被调用的 Context 里 startActivity 会被 Android 10+ 的后台启动限制拦掉，
     * 系统随即把它当成「用户拒绝」，所以必须走当前可见的 Activity。
     */
    static void launchInstallConfirm(Context ctx, Intent confirm) {
        if (confirm == null) return;
        final MainActivity a = sInstance == null ? null : sInstance.get();
        if (a != null && !a.isFinishing()) {
            a.runOnUiThread(() -> {
                try {
                    a.startActivity(confirm);
                    Logs.i("Update", "已拉起安装确认界面");
                } catch (Throwable t) {
                    Logs.e("Update", "拉起安装确认界面失败", t);
                }
            });
            return;
        }
        try {
            confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(confirm);
            Logs.i("Update", "后台拉起安装确认界面");
        } catch (Throwable t) {
            Logs.e("Update", "后台拉起安装确认界面失败", t);
        }
    }

    /**
     * 启动时扫一遍 update/ 目录：如果躺着比当前版本新的 APK（下载完成时进程被系统杀了、
     * 用户没点安装等情况），直接弹窗让用户装，不用重新下载。
     */
    private void checkDownloadedUpdate() {
        if (crashDialogVisible) {
            main.postDelayed(this::checkDownloadedUpdate, 2000);
            return;
        }
        try {
            File dir = getExternalFilesDir("update");
            File[] files = dir == null ? null : dir.listFiles();
            if (files == null) return;
            PackageManager pm = getPackageManager();
            String cur = appVersion();
            File best = null;
            String bestVer = null;
            for (File f : files) {
                if (f == null || !f.isFile() || f.length() == 0) continue;
                if (!f.getName().toLowerCase(Locale.US).endsWith(".apk")) continue;
                android.content.pm.PackageInfo pi = pm.getPackageArchiveInfo(f.getAbsolutePath(), 0);
                if (pi == null || pi.versionName == null) continue;
                String v = pi.versionName.replaceFirst("-.*$", "");
                if (verCmp(v, cur) <= 0) continue;
                if (bestVer == null
                        || verCmp(v, bestVer.replaceFirst("-.*$", "")) > 0) {
                    best = f;
                    bestVer = pi.versionName;
                }
            }
            if (best == null) return;
            Logs.i("Update", "发现已下载未安装的更新包：" + best.getName() + " v" + bestVer);
            final File apk = best;
            confirmDialog("发现已下载的更新包",
                    "v" + bestVer + " 已经下载好了，现在安装吗？\n\n"
                            + "安装时系统会弹安全提醒，按提示点「继续安装 / 继续更新」即可。",
                    "安装", () -> installApk(apk));
        } catch (Throwable t) {
            Logs.e("Update", "检查已下载更新包失败", t);
        }
    }

    /** 兜底安装方式：ACTION_VIEW + FileProvider（AOSP 原生系统可用）。 */
    private boolean installViaIntent(File apk) {
        try {
            Uri uri = FileProvider.getUriForFile(this, "com.pocketdesk.app.fileprovider", apk);
            // 国产 ROM 的安装器在独立进程里读文件，光靠 Intent 的临时授权读不到：
            // 小米上表现为「安装界面一闪就没了/根本不弹」，必须显式授权给安装器包名。
            String[] installers = {"com.miui.packageinstaller", "com.android.packageinstaller",
                    "com.google.android.packageinstaller"};
            for (String pkg : installers) {
                try {
                    grantUriPermission(pkg, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } catch (Throwable ignore) { }
            }
            Intent it = new Intent(Intent.ACTION_VIEW);
            it.setDataAndType(uri, "application/vnd.android.package-archive");
            it.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            it.setClipData(android.content.ClipData.newRawUri("apk", uri));
            startActivity(it);
            Logs.i("Update", "已拉起系统安装器（ACTION_VIEW）：" + apk.getName());
            return true;
        } catch (Throwable t) {
            Logs.e("Update", "ACTION_VIEW 拉起安装器失败", t);
            return false;
        }
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
    }

    @Override
    protected void onResume() {
        super.onResume();
        appVisible = true;
        boolean justInstalled = false;
        if (pendingApk != null && Build.VERSION.SDK_INT >= 26
                && getPackageManager().canRequestPackageInstalls()) {
            File apk = pendingApk;
            pendingApk = null;
            pendingInstall = null;
            justInstalled = true;
            installApk(apk);
        } else if (pendingInstall != null) {
            // 下载在后台完成过：一回到前台就弹安装器，不用等用户点通知
            File apk = pendingInstall;
            pendingInstall = null;
            if (apk.exists()) {
                justInstalled = true;
                main.postDelayed(() -> installApk(apk), 300);
            }
        }
        // 已经在装就别再弹「发现已下载的更新包」
        if (!checkedDownloadedUpdate && !justInstalled) {
            checkedDownloadedUpdate = true;
            main.postDelayed(this::checkDownloadedUpdate, 1800);
        }
        registerTransferReceiver();
        registerTransferTextReceiver();
        // 回到前台：把接收服务拉活；上次没来得及处理的投送请求补弹出来
        // （以前离开应用就一律回绝，对方发了文件这边回来什么都看不到）
        TransferService.ensureAlive(this);
        main.postDelayed(this::showPendingOfferIfAny, 500);
        // 回到前台：首页正在显示就立刻刷新一遍在线状态（可能刚开机/刚断网）
        if (homePanel != null && homePanel.getVisibility() == View.VISIBLE
                && navShell != null && navShell.getVisibility() == View.VISIBLE) {
            startHomeProbe();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        appVisible = false;
    }

    /**
     * 离开应用（回桌面、切到别的 App、按返回退出）时：
     * 已经开始 / 还没确认的接收请求都**保留**，等用户回来再弹。
     * 以前这里一律回绝，导致「对方明明发了、我回来什么都没有」；
     * 现在发送方那边有「取消发送」，不会白等，也不需要这边替他取消。
     */
    @Override
    protected void onStop() {
        super.onStop();
        stopHomeProbe();   // 退到后台不再轮询在线状态，省电
    }

    private void registerTransferReceiver() {
        if (transferReceiverRegistered) return;
        try {
            IntentFilter f = new IntentFilter("com.pocketdesk.TRANSFER_OFFER");
            f.addAction("com.pocketdesk.TRANSFER_CANCEL");
            ContextCompat.registerReceiver(this, transferOfferReceiver, f,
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
        if (sInstance.get() == this) sInstance.clear();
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

    /**
     * Android 13+ 通知需要运行时授权，否则互传接收提醒、更新完成提醒都静默丢弃。
     * 每次安装只主动问一次，拒绝后不再骚扰（用户可自行去系统设置开启）。
     */
    private void requestNotifPermissionOnce() {
        if (Build.VERSION.SDK_INT < 33) return;
        try {
            if (ContextCompat.checkSelfPermission(this, "android.permission.POST_NOTIFICATIONS")
                    == PackageManager.PERMISSION_GRANTED) {
                return;
            }
            if (prefs.getBoolean("notif_asked", false)) return;
            prefs.edit().putBoolean("notif_asked", true).apply();
            ActivityCompat.requestPermissions(this,
                    new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIF_PERM);
        } catch (Throwable ignore) {
            // 个别 ROM 不支持该权限常量，忽略即可
        }
    }

    private void openScanner() {
        // 扫码页复用同一个 WebView，先结束当前控制面板会话
        webAlive = false;
        currentUrl = "";
        navShell.setVisibility(View.GONE);
        webPanel.setVisibility(View.VISIBLE);
        findViewById(R.id.topBar).setVisibility(View.GONE);  // 扫码页不需要顶栏
        webView.stopLoading();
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
        } else if (requestCode == REQ_NOTIF_PERM) {
            boolean granted = grantResults.length > 0
                    && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED;
            Logs.i("App", "通知权限" + (granted ? "已授权" : "被拒绝"));
            if (!granted) {
                Toast.makeText(this,
                        "未开启通知：互传接收与更新提醒可能收不到，可在系统设置里开启",
                        Toast.LENGTH_LONG).show();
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
        // 已连着且目标就是当前电脑：直接切回控制页，不探测、不重载、不断 WebSocket
        if (webAlive && candidates.size() == 1 && candidates.get(0).equals(currentUrl)) {
            showWeb();
            return;
        }
        new Thread(() -> {
            String hit = null;
            for (String u : candidates) {
                if (reachable(u)) { hit = u; break; }
            }
            final String chosen = hit;
            final String fallback = candidates.get(0);
            Logs.i("Net", "连接探测：" + (chosen == null
                    ? "全部不可达 " + candidates : "命中 " + chosen));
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
            android.util.Log.i("PocketDesk", "probe " + url + " -> HTTP " + code);
            return code >= 200 && code < 500;
        } catch (Exception e) {
            // 保留异常类型，便于用户反馈「连不上」时定位（超时 / 明文被禁 / 网络不可达）
            Logs.w("Net", "探测失败 " + url + "：" + e.getClass().getSimpleName()
                    + (e.getMessage() == null ? "" : ": " + e.getMessage()));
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
        boolean sameAlive = webAlive && url.equals(currentUrl);
        currentUrl = url;
        prefs.edit().putString("wan".equals(mode) ? KEY_ADDR_WAN : KEY_ADDR_LAN, url)
                .putString(KEY_ADDR, url).apply();
        addressEdit.setText(url);
        // 记入首页设备列表（名字等网页 /api/info 返回后由 JsBridge.saveDevice 补全）
        saveDevice(url, null, mode);
        applyImmersiveMode(false);
        findViewById(R.id.topBar).setVisibility(View.VISIBLE);  // 扫码完成恢复顶栏
        if (sameAlive) {
            // 同一台电脑的控制页还活着：只恢复显示，不重载
            showWeb();
            return;
        }
        webAlive = true;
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
        java.util.List<String> candidates = new java.util.ArrayList<>();
        candidates.add(url);
        // 用户只输了 IP（没带端口）时，端口是我们猜的：新旧默认口都试一遍，
        // 免得新装电脑换了默认口、旧版 App 还死盯着 8788。
        if (urlPortImplied) {
            String legacy = withPort(url, LEGACY_PORT);
            if (legacy != null && !legacy.equals(url)) candidates.add(legacy);
        }
        probeAndConnect(candidates, true);
    }

    /** 把 URL 末尾的端口换成指定值；解析失败返回 null。 */
    private String withPort(String url, int port) {
        if (url == null) return null;
        int scheme = url.indexOf("://");
        int start = scheme >= 0 ? scheme + 3 : 0;
        int pathAt = url.indexOf('/', start);
        String head = pathAt > 0 ? url.substring(0, pathAt) : url;
        String tail = pathAt > 0 ? url.substring(pathAt) : "";
        if (head.startsWith("http://[") || head.startsWith("https://[")) {
            int close = head.lastIndexOf(']');
            if (close < 0) return null;
            return head.substring(0, close + 1) + ":" + port + tail;
        }
        int colon = head.lastIndexOf(':');
        if (colon <= scheme + 2) return null;   // 没有端口或只是协议冒号
        return head.substring(0, colon) + ":" + port + tail;
    }

    /** 电脑端默认端口（v1.0.47 起 18788；8788 是旧默认口，仅作兼容兜底）。 */
    private static final int DEFAULT_PORT = 18788;
    private static final int LEGACY_PORT = 8788;
    /** 输入里没带端口、端口是猜的：探测时允许再试旧默认口。 */
    private boolean urlPortImplied;

    /** 规范化地址：补 http 前缀；裸 IPv6 自动加 [] 与默认端口；去尾部斜杠。 */
    private String normalizeUrl(String input) {
        String url = input.trim();
        urlPortImplied = false;
        if (TextUtils.isEmpty(url)) return null;
        if (url.startsWith("http://") || url.startsWith("https://")) {
            // 已是完整 URL
        } else if (url.contains(":")) {
            // 可能是裸 IPv6（如 2409:8a20:..:9022 或 2409:..:9022:8788）
            int port = DEFAULT_PORT;
            boolean implied = true;
            String host = url;
            int lastColon = url.lastIndexOf(':');
            String tail = url.substring(lastColon + 1);
            if (tail.matches("\\d{2,5}") && url.indexOf(':') != lastColon) {
                String candidate = url.substring(0, lastColon);
                if (isIpLiteral(candidate)) {
                    host = candidate;
                    try { port = Integer.parseInt(tail); implied = false; }
                    catch (NumberFormatException ignored) { }
                }
            }
            urlPortImplied = implied;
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
            String afterScheme = url.substring("http://".length());
            int slash = afterScheme.indexOf('/');
            String hostPart = slash > 0 ? afterScheme.substring(0, slash) : afterScheme;
            if (hostPart.lastIndexOf(':') < 0) {
                // 没带端口：补默认口，并允许探测时再试旧默认口
                url = "http://" + hostPart + ":" + DEFAULT_PORT
                        + (slash > 0 ? afterScheme.substring(slash) : "");
                urlPortImplied = true;
            }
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
        hideWebKeepAlive();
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
            startHomeProbe();
            myVersion.setText("当前版本 v" + versionForDisplay());
            betaTag.setVisibility(isBetaBuild() ? View.VISIBLE : View.GONE);
        } else {
            stopHomeProbe();
            refreshCacheSize();
            refreshLogInfo();
        }
    }

    private void showHome() {
        showNav("home");
    }

    /** 添加设备页（右下角 ＋ 进入）：扫码 / 手动输入 / 自动发现。 */
    private void showAdd() {
        applyImmersiveMode(false);
        hideWebKeepAlive();
        navShell.setVisibility(View.VISIBLE);
        homePanel.setVisibility(View.GONE);
        mePanel.setVisibility(View.GONE);
        addPanel.setVisibility(View.VISIBLE);
        fabBtn.setVisibility(View.GONE);
        stopHomeProbe();
        navHomeBtn.setTextColor(0xFF8B9AB8);
        navHomeBtn.setTypeface(null, Typeface.NORMAL);
        navMeBtn.setTextColor(0xFF8B9AB8);
        navMeBtn.setTypeface(null, Typeface.NORMAL);
    }

    /** 显示网页控制面板（连接成功后），隐藏整个原生壳。 */
    private void showWeb() {
        stopHomeProbe();
        navShell.setVisibility(View.GONE);
        webPanel.setVisibility(View.VISIBLE);
        applyImmersiveMode(false);
        // 隐藏期间若 WebSocket 被系统回收，立刻唤醒网页重连，不等 2.5 秒定时重试
        webView.evaluateJavascript(
                "(function(){try{if(window.pocketDeskWake)window.pocketDeskWake();}catch(e){}})()",
                null);
    }

    /** 切到原生页时隐藏控制网页：已连着电脑就保留 WebView 与 WebSocket，
     * 只有扫码页/空白页才真正销毁，避免「一返回首页就断连」。 */
    private void hideWebKeepAlive() {
        if (!webAlive) {
            webView.stopLoading();
            webView.loadUrl("about:blank");
        }
        webPanel.setVisibility(View.GONE);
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
        hideWebKeepAlive();
        navShell.setVisibility(View.VISIBLE);
        homePanel.setVisibility(View.GONE);
        mePanel.setVisibility(View.GONE);
        addPanel.setVisibility(View.GONE);
        transferPanel.setVisibility(View.VISIBLE);
        fabBtn.setVisibility(View.GONE);
        stopHomeProbe();
        navHomeBtn.setTextColor(0xFF8B9AB8);
        navMeBtn.setTextColor(0xFF8B9AB8);
        // 每次从「我的」进来都当新的一次：设备列表清空，只显示这一轮扫到的
        scannedDevices.clear();
        selectedTransferDevice = null;
        startTransferService();
        // 服务可能假死（端口还在、线程已停）：进页面时顺手做一次自检并拉起
        TransferService.ensureAlive(this);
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

    /** 雷达脉冲动画：透明圆由小变大循环，模拟扫描波。只在扫描中跑。 */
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

    /** 扫描结束回到静态：脉冲圈停住并复位，不转的时候不该还在动。 */
    private void stopRadarAnimation() {
        if (radarPulse == null) return;
        radarPulse.clearAnimation();
        radarPulse.setScaleX(1f);
        radarPulse.setScaleY(1f);
    }

    /** 扫描局域网内同 App 设备（后台线程，结果回主线程渲染）。 */
    private void scanTransferDevices() {
        if (transferScanning) return;
        transferScanning = true;
        transferScanHint.setText("正在发现附近的设备…");
        renderTransferDevices();   // 顺势把「没有发现设备」那句话收起来
        radarProgress.setVisibility(View.VISIBLE);
        startRadarAnimation();
        new Thread(() -> {
            final java.util.List<String> found = TransferService.discover(this);
            main.post(() -> {
                transferScanning = false;
                radarProgress.setVisibility(View.GONE);
                stopRadarAnimation();
                // 只显示这次真正扫到的：上次遗留的设备不再回放，
                // 免得点了一台其实已经退出/关机的机器，白等一场
                scannedDevices.clear();
                scannedDevices.addAll(found);
                // 仅作为下次扫描的单播目标（广播被 AP 隔离时也能找到），界面不再显示这份缓存
                if (!found.isEmpty()) {
                    StringBuilder sb = new StringBuilder();
                    for (String s : found) {
                        if (sb.length() > 0) sb.append('\n');
                        sb.append(s);
                    }
                    prefs.edit().putString("transfer_devices", sb.toString()).apply();
                }
                if (selectedTransferDevice != null && !found.contains(selectedTransferDevice)) {
                    selectedTransferDevice = null;
                }
                renderTransferDevices();
                if (!found.isEmpty()) {
                    transferScanHint.setText("发现 " + found.size() + " 台设备 · 点上面的「我」可再扫一次");
                } else if (!TransferService.responderHealthy()) {
                    transferScanHint.setText("本机接收服务未就绪，正在自动重建 · 点上面的「我」重扫");
                } else {
                    transferScanHint.setText("没扫到设备 · 让对方打开本 App 并连同一 Wi-Fi，点上面的「我」再扫");
                }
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

    /** 接收记录的类型徽标：返回 {显示名, 图标字, 颜色}。 */
    private String[] typeMeta(String kind, String type) {
        if ("text".equals(kind)) return new String[]{"文本", "文", "#54D6FF"};
        String t = type == null ? "" : type.toLowerCase(Locale.US);
        if (t.startsWith("image/")) return new String[]{"图片", "图", "#7C6CFF"};
        if (t.startsWith("video/")) return new String[]{"视频", "视", "#F472B6"};
        if (t.startsWith("audio/")) return new String[]{"音频", "音", "#4ADE80"};
        if (t.contains("pdf")) return new String[]{"PDF", "P", "#FB7185"};
        if (t.contains("zip") || t.contains("rar") || t.contains("7z")
                || t.contains("tar") || t.contains("compress")) {
            return new String[]{"压缩包", "压", "#FBBF24"};
        }
        if (t.contains("vnd.android.package")) return new String[]{"安装包", "包", "#4ADE80"};
        if (t.startsWith("text/")) return new String[]{"文档", "文", "#54D6FF"};
        return new String[]{"文件", "件", "#8B9AB8"};
    }

    /**
     * 渲染接收历史（三行式卡片）：
     * ① 文件名（文本项直接显示内容摘要）② 类型 · 大小 ③ 时间 · 来源设备。
     * 长按进入多选，选中态用圆角描边背景（不再刷成直角纯色块）。
     */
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
            final boolean isText = "text".equals(kind);
            String[] meta = typeMeta(kind, type);
            boolean picked = historyMultiMode && historySelected.contains(idx);

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackgroundResource(picked
                    ? R.drawable.bg_card_selected : R.drawable.bg_card);
            row.setPadding(dp(14), dp(13), dp(13), dp(13));
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = dp(9);
            row.setLayoutParams(rlp);

            // 多选：左侧勾选圆环
            if (historyMultiMode) {
                TextView chk = new TextView(this);
                chk.setGravity(Gravity.CENTER);
                chk.setTextSize(12);
                chk.setTypeface(null, Typeface.BOLD);
                if (picked) {
                    chk.setText("✓");
                    chk.setTextColor(0xFF07101E);
                    chk.setBackgroundResource(R.drawable.bg_check_on);
                } else {
                    chk.setText("");
                    chk.setBackgroundResource(R.drawable.bg_check_empty);
                }
                int cs = dp(22);
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(cs, cs);
                clp.rightMargin = dp(11);
                row.addView(chk, clp);
            }

            // 类型徽标
            TextView ico = new TextView(this);
            ico.setText(meta[1]);
            ico.setTextColor(android.graphics.Color.parseColor(meta[2]));
            ico.setTextSize(meta[1].length() > 1 ? 11 : 15);
            ico.setTypeface(null, Typeface.BOLD);
            ico.setGravity(Gravity.CENTER);
            ico.setBackgroundResource(R.drawable.bg_type_icon);
            int isz = dp(42);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(isz, isz);
            ilp.rightMargin = dp(12);
            row.addView(ico, ilp);

            LinearLayout info = new LinearLayout(this);
            info.setOrientation(LinearLayout.VERTICAL);
            row.addView(info, new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            // ① 标题：文件用文件名，文本直接用内容摘要（一眼能看懂收到了什么）
            String title = name;
            if (isText) {
                String preview = content == null ? "" : content.replace('\n', ' ').trim();
                title = preview.isEmpty() ? "（空文本）" : preview;
            }
            TextView t1 = new TextView(this);
            t1.setText(title);
            t1.setTextColor(0xFFE4EDFF);
            t1.setTextSize(14);
            t1.setTypeface(null, Typeface.BOLD);
            t1.setSingleLine(true);
            t1.setMaxLines(1);
            t1.setEllipsize(TextUtils.TruncateAt.END);
            info.addView(t1);

            // ② 类型 · 大小
            TextView t2 = new TextView(this);
            t2.setText(meta[0] + " · " + (TextUtils.isEmpty(size) ? "—" : size));
            t2.setTextColor(0xFF8B9AB8);
            t2.setTextSize(11.5f);
            t2.setSingleLine(true);
            t2.setPadding(0, dp(4), 0, 0);
            info.addView(t2);

            // ③ 时间 · 来源
            TextView t3 = new TextView(this);
            t3.setText(time + (TextUtils.isEmpty(from) ? "" : " · 来自 " + from));
            t3.setTextColor(0xFF6C7B98);
            t3.setTextSize(11);
            t3.setSingleLine(true);
            t3.setEllipsize(TextUtils.TruncateAt.END);
            t3.setPadding(0, dp(3), 0, 0);
            info.addView(t3);

            TextView act = new TextView(this);
            act.setText(isText ? "查看 ›" : "打开 ›");
            act.setTextColor(0xFF54D6FF);
            act.setTextSize(11.5f);
            act.setPadding(dp(10), 0, 0, 0);
            act.setVisibility(historyMultiMode ? View.GONE : View.VISIBLE);  // 多选时只看勾选
            row.addView(act);

            row.setOnClickListener(v -> {
                if (historyMultiMode) {
                    if (historySelected.contains(idx)) historySelected.remove(idx);
                    else historySelected.add(idx);
                    renderHistory();
                    updateDeleteBar();
                } else {
                    if (isText) {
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

    /** 附近设备：只认本次扫描到的，不再回放上次的缓存设备。 */
    private java.util.List<String> splitDevices() {
        return new java.util.ArrayList<>(scannedDevices);
    }

    /** 渲染附近设备：圆形头像 + 名称 + 状态，点选高亮作为发送目标。 */
    private void renderTransferDevices() {
        transferDeviceList.removeAllViews();
        java.util.List<String> devices = splitDevices();
        // 扫描中先不喊「没有发现设备」，等这一轮出结果再说
        transferDeviceEmpty.setVisibility(devices.isEmpty() && !transferScanning ? View.VISIBLE : View.GONE);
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
        final String peer = selectedTransferDevice.substring(0, sep);
        final String base = "http://" + host;
        final Uri uri = pendingTransferUri;
        final String name = pendingTransferName == null ? "file" : pendingTransferName;
        final long size = pendingTransferSize;
        final String from = deviceLabel();

        // 发送方也用同一张卡片：等对方确认时转圈，确认后按已发字节涨环
        final java.util.concurrent.atomic.AtomicBoolean cancelled =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        final TransferCard card = new TransferCard(this, peer, peer, "等待对方接收…", false);
        card.setBody(name + "\n" + humanSize(size));
        card.enterWaiting("取消发送", () -> {
            cancelled.set(true);
            card.setHint("正在取消…");
            Logs.i("Transfer", "用户取消发送 " + name);
        });
        card.setDismissAction(() -> {
            if (sendCard == card) sendCard = null;
        });
        sendCard = card;
        card.show();

        new Thread(() -> {
            String token = null;
            String msg = null;
            boolean ok = false;
            boolean wasCancelled = false;
            try {
                String offerUrl = base + "/offer?kind=file&fn=" + enc(name)
                        + "&sz=" + enc(humanSize(size)) + "&from=" + enc(from);
                // 对方服务可能正在重建监听：失败再来一次，别一碰就报错
                String offerResp = null;
                Throwable offerErr = null;
                for (int attempt = 1; attempt <= 2 && !cancelled.get(); attempt++) {
                    try {
                        offerResp = http(offerUrl, null, 0L, 8000);
                        offerErr = null;
                        break;
                    } catch (Throwable t) {
                        offerErr = t;
                        if (attempt < 2) {
                            Logs.e("Transfer", "投送请求失败，1 秒后重试（第 " + attempt + " 次）", t);
                            try { Thread.sleep(1000); } catch (InterruptedException ignore) { }
                        }
                    }
                }
                if (cancelled.get()) {
                    wasCancelled = true;
                } else {
                    if (offerResp == null) {
                        throw offerErr != null ? offerErr : new Exception("对方没有响应");
                    }
                    org.json.JSONObject jo = new org.json.JSONObject(offerResp);
                    token = jo.optString("token", "");
                    if (token.isEmpty()) throw new Exception("设备未返回任务号");
                    Logs.i("Transfer", "已发出投送请求 token=" + token + " 目标=" + peer);

                    // 等待对方确认（最长 3 分钟）；期间随时可以点「取消发送」
                    long deadline = System.currentTimeMillis() + 180000;
                    int state = 0;
                    while (System.currentTimeMillis() < deadline) {
                        if (cancelled.get()) break;
                        String st = http(base + "/status?token=" + enc(token), null, 0L, 6000);
                        state = new org.json.JSONObject(st).optInt("state", -1);
                        if (state != 0) break;
                        Thread.sleep(700);
                    }
                    if (cancelled.get()) {
                        wasCancelled = true;
                    } else if (state == -1) {
                        msg = "对方拒绝接收或未在 3 分钟内确认";
                    } else if (state == 1) {
                        InputStream stream = getContentResolver().openInputStream(uri);
                        if (stream == null) throw new Exception("无法读取所选文件");
                        main.post(() -> {
                            card.setHint("正在发送…");
                            card.beginTransfer(size);
                        });
                        String resp = http(base + "/upload?token=" + enc(token) + "&fn=" + enc(name),
                                stream, size, 180000,
                                (done, total) -> main.post(() -> card.progress(done, total)), cancelled);
                        org.json.JSONObject ur = new org.json.JSONObject(resp);
                        ok = ur.optBoolean("ok", false);
                        msg = ok ? "已发送到 " + peer : "发送失败：" + ur.optString("msg", "未知错误");
                    }
                }
            } catch (Throwable t) {
                if (cancelled.get()) {
                    wasCancelled = true;
                } else {
                    String detail = t.getMessage() == null ? t.toString() : t.getMessage();
                    String low = detail.toLowerCase(Locale.ROOT);
                    if (low.contains("reset") || low.contains("broken") || low.contains("pipe")) {
                        msg = "对方中断了接收（传输已停止）";
                    } else if (low.contains("refused") || low.contains("timed out")
                            || low.contains("timeout") || low.contains("unreachable")
                            || low.contains("failed to connect")) {
                        msg = "对方没有响应，可能已退出互传 · 点上面的「我」重扫后再试";
                    } else {
                        msg = "发送失败：" + detail;
                    }
                }
            }
            if (wasCancelled || cancelled.get()) {
                // 告诉对方我们要撤了，别让人家对着卡片干等
                if (token != null) {
                    try { http(base + "/cancel?token=" + enc(token), null, 0L, 5000); }
                    catch (Throwable ignore) { }
                }
                msg = "已取消发送";
                ok = false;
            }
            final boolean fOk = ok;
            final boolean fCancelled = wasCancelled || cancelled.get();
            final String fMsg = msg;
            Logs.i("Transfer", "发送结束 " + (fOk ? "成功" : (fCancelled ? "已取消" : "失败")) + "：" + fMsg);
            main.post(() -> {
                if (fCancelled) card.finishCancel(fMsg == null ? "已取消发送" : fMsg);
                else if (fOk) card.finishOk(fMsg == null ? "已发送完成" : fMsg);
                else card.finishFail(fMsg == null ? "传输失败" : fMsg);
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
                    msg = "对方拒绝接收，或已离开互传页面（本次投送取消）";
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
            Logs.i("Transfer", "文本投送" + (ok ? "成功" : "失败") + "：" + msg);
            main.post(() -> {
                // 用户可能已经返回上一页：不要把他拽回投送页，只在还停留时刷新
                boolean onTextPage = transferTextView != null
                        && transferTextView.getVisibility() == View.VISIBLE;
                transferTextSendBtn.setEnabled(true);
                transferTextStatus.setText(fMsg == null ? "已结束" : fMsg);
                toast(fMsg == null ? "已结束" : fMsg);
                if (fOk) {
                    transferTextInput.setText("");
                    if (onTextPage) showTransferHome();
                }
            });
        }, "pd-transfer-text").start();
    }

    private String deviceLabel() {
        // targetSdk 34 下读取 bluetooth_name 会抛 SecurityException（该 key 仅 targetSdk<=31 可读），
        // 投送文本时直接闪退过；逐个 try，读不到就用型号。
        try {
            String n = android.provider.Settings.Global.getString(
                    getContentResolver(), android.provider.Settings.Global.DEVICE_NAME);
            if (n != null && !n.trim().isEmpty()) return n.trim();
        } catch (Throwable ignore) { }
        try {
            String n = android.provider.Settings.Secure.getString(getContentResolver(), "bluetooth_name");
            if (n != null && !n.trim().isEmpty()) return n.trim();
        } catch (Throwable ignore) { }
        String model = Build.MODEL;
        return model == null || model.trim().isEmpty() ? "手机" : model.trim();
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

    /** 上传进度回调，在发送线程上触发；界面更新自己 post 到主线程。 */
    private interface ByteProgress {
        void onBytes(long done, long total);
    }

    /** 发送 HTTP 请求：body 为 null 时 GET，否则 POST 流式上传。 */
    private String http(String url, InputStream body, long length, int timeout) throws Exception {
        return http(url, body, length, timeout, null, null);
    }

    /** 发送 HTTP 请求：body 为 null 时 GET，否则 POST 流式上传。 */
    private String http(String url, InputStream body, long length, int timeout,
                        ByteProgress cb) throws Exception {
        return http(url, body, length, timeout, cb, null);
    }

    /**
     * 带取消开关的版本：cancel 置位后上传立刻断开（finally 里 disconnect），
     * 对方那一侧会立刻感知到中断，不会对着一个死连接等 30 秒超时。
     */
    private String http(String url, InputStream body, long length, int timeout,
                        ByteProgress cb, java.util.concurrent.atomic.AtomicBoolean cancel) throws Exception {
        java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
        try {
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
                    long sent = 0;
                    int lastPct = -1;
                    while ((n = body.read(buf)) > 0) {
                        if (cancel != null && cancel.get()) throw new java.io.IOException("已取消发送");
                        os.write(buf, 0, n);
                        sent += n;
                        // 每 1% 回调一次，环形进度够顺滑又不至于把主线程刷爆
                        if (cb != null && length > 0) {
                            int pct = (int) (sent * 100L / length);
                            if (pct != lastPct) {
                                lastPct = pct;
                                cb.onBytes(sent, length);
                            }
                        }
                    }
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
            return sb.toString();
        } finally {
            try { c.disconnect(); } catch (Throwable ignore) { }
        }
    }

    /** 前台收到 /offer 广播：弹出接收确认（AirDrop 风格卡片）。 */
    private void showReceiveDialog(String token, String name, String size, String from, String kind) {
        if (token == null) return;
        // 不在前台就别弹：窗口在后台建出来用户看不见，回来时又因为「已经有一张卡」不再补弹。
        // 请求本身留在服务里，回到前台由 showPendingOfferIfAny() 统一弹。
        if (!appVisible) {
            Logs.i("Transfer", "应用不在前台，接收请求先留存 token=" + token);
            return;
        }
        boolean isText = "text".equals(kind);
        final String fFrom = from == null || from.isEmpty() ? "未知设备" : from;
        // 文件走「头像 + 环形进度」卡片，接收后原地转进度；文本仍然只是看一眼，不需要进度
        if (!isText) {
            showReceiveFileCard(token, name, size, fFrom);
            return;
        }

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
        dlg.setOnDismissListener(d -> {
            if (receiveDialog == dlg) receiveDialog = null;
        });
        // 上一个请求还挂着就作废它，避免弹窗排队叠着弹
        if (receiveDialog != null && receiveDialog.isShowing()) {
            receiveDialog.cancel();
        }
        receiveDialog = dlg;
        try { dlg.show(); } catch (Throwable ignore) { }
    }

    /**
     * 文件接收卡片：圆形头像 + 外圈环形进度。
     * 点「接收」不关窗，原地把环转起来按字节涨，结束后变成 ✓ / ✕ 与「完成」按钮。
     */
    private void showReceiveFileCard(final String token, String name, String size, final String fFrom) {
        Logs.i("Transfer", "弹接收卡片 token=" + token + " name=" + name + " size=" + size);
        final TransferCard card = new TransferCard(this, fFrom, fFrom, "想发送一个文件给你", true);
        card.setBody((name == null || name.isEmpty() ? "文件" : name)
                + "\n" + (size == null ? "" : size));
        card.setListener(new TransferCard.Listener() {
            @Override
            public void onAccept() {
                waitingOfferToken = null;
                progressCard = card;
                progressToken = token;
                TransferService.setProgressSink(progressSink);
                card.setHint("正在接收…");
                // 接收中底部只留一个「取消接收」：和发送方的「取消发送」对称
                card.enterProgress("取消接收", () -> {
                    receiveCancelToken = token;
                    TransferService.cancelReceive(token);
                    card.finishCancel("已取消接收，对方会看到传输中断");
                    TransferService.setProgressSink(null);
                    toast("已取消接收");
                });
                TransferService.respond(token, true);
                toast("已确认接收");
            }

            @Override
            public void onReject() {
                waitingOfferToken = null;
                TransferService.respond(token, false);
                toast("已拒绝接收");
            }
        });
        // 关窗（返回键 / 点外面）且还没点接收，等同于拒绝，别让对方干等 3 分钟
        card.setCancelAction(() -> {
            waitingOfferToken = null;
            TransferService.respond(token, false);
        });
        card.setDismissAction(() -> {
            if (token.equals(waitingOfferToken)) waitingOfferToken = null;
            if (progressCard == card) {
                progressCard = null;
                progressToken = null;
                TransferService.setProgressSink(null);
            }
        });

        // 上一个请求还挂着就作废它，避免弹窗排队叠着弹
        if (receiveDialog != null && receiveDialog.isShowing()) receiveDialog.cancel();
        if (progressCard != null && progressCard != card) {
            progressCard.dismiss();
            progressCard = null;
            TransferService.setProgressSink(null);
        }
        waitingOfferToken = token;
        progressCard = card;
        progressToken = token;
        receiveDialog = card.dialog();
        card.show();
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

    /** 通知点击唤醒应用：解析互传参数并弹确认 / 查看文本 / 继续安装更新包。 */
    private void handleTransferIntent(Intent intent) {
        if (intent == null) return;
        String installPath = intent.getStringExtra("install_apk");
        if (installPath != null) {
            intent.removeExtra("install_apk");
            pendingInstall = null;
            Logs.i("Update", "从通知进入安装：" + installPath);
            installApk(new File(installPath));
            return;
        }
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
            // 用户改过名的设备保留自定义名，不被网页上报的电脑名覆盖
            if (!TextUtils.isEmpty(name) && !hit.optBoolean("u")) hit.put("n", name);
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
                    if (TextUtils.isEmpty(newName)) {
                        d.remove("n");
                        d.remove("u");
                    } else {
                        d.put("n", newName.trim());
                        // 标记为用户自定义名：之后网页上报的电脑名不再覆盖它
                        d.put("u", true);
                    }
                }
                out.put(d);
            } catch (Exception ignored) { }
        }
        persistDevices(out);
        renderDevices();
    }

    /** 渲染首页设备卡片：名称 + 在线状态 + 地址；长按改名/删除。 */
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
                row.setPadding(dp(18), dp(15), dp(14), dp(15));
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
                // 名称过长时单行省略，完整名字可在长按改名里看到
                title.setSingleLine(true);
                title.setMaxLines(1);
                title.setEllipsize(TextUtils.TruncateAt.END);
                info.addView(title);

                LinearLayout metaRow = new LinearLayout(this);
                metaRow.setOrientation(LinearLayout.HORIZONTAL);
                metaRow.setGravity(Gravity.CENTER_VERTICAL);
                metaRow.setPadding(0, dp(7), 0, 0);
                info.addView(metaRow);

                TextView chip = new TextView(this);
                chip.setTextSize(10);
                chip.setTypeface(null, Typeface.BOLD);
                chip.setPadding(dp(8), dp(2), dp(8), dp(2));
                chip.setTag("st:" + addr);
                Integer cached = onlineState.get(addr);
                applyStatusChip(chip, cached == null ? 0 : cached);
                metaRow.addView(chip);

                String shown = addr.replace("http://", "").replace("https://", "");
                TextView sub = new TextView(this);
                sub.setText((wan ? "公网 " : "局域网 ") + shown);
                sub.setTextColor(0xFF8B9AB8);
                sub.setTextSize(11);
                sub.setSingleLine(true);
                sub.setEllipsize(TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                        0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                slp.leftMargin = dp(8);
                metaRow.addView(sub, slp);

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

                // 卡片渲染后异步探一次在线状态（不阻塞界面）
                probeOnline(addr);
            } catch (Exception ignored) { }
        }
    }

    /** 在线状态胶囊：0=检测中 1=在线 2=离线。 */
    private void applyStatusChip(TextView tv, int st) {
        if (tv == null) return;
        if (st == 1) {
            tv.setText("● 在线");
            tv.setTextColor(0xFF6EE7A0);
            tv.setBackgroundResource(R.drawable.bg_pill_ok);
        } else if (st == 2) {
            tv.setText("● 离线");
            tv.setTextColor(0xFF93A2BE);
            tv.setBackgroundResource(R.drawable.bg_pill_off);
        } else {
            tv.setText("● 检测中");
            tv.setTextColor(0xFFE8C77A);
            tv.setBackgroundResource(R.drawable.bg_pill_wait);
        }
    }

    /**
     * 探测一台电脑是否在线：请求 /api/info（无需配对），1.5 秒超时。
     * 结果写缓存并只更新对应卡片上的胶囊，不重建整个列表（避免闪烁/打断长按）。
     */
    private void probeOnline(final String addr) {
        if (TextUtils.isEmpty(addr)) return;
        if (!onlineProbing.add(addr)) return;
        new Thread(() -> {
            boolean ok;
            try {
                java.net.HttpURLConnection c =
                        (java.net.HttpURLConnection) new java.net.URL(addr + "/api/info").openConnection();
                c.setConnectTimeout(1500);
                c.setReadTimeout(1500);
                c.setRequestMethod("GET");
                int code = c.getResponseCode();
                c.disconnect();
                ok = code >= 200 && code < 500;
            } catch (Exception e) {
                ok = false;   // 离线是常态，不写日志（否则每轮探测都会刷一条）
            }
            final boolean online = ok;
            onlineProbing.remove(addr);
            onlineState.put(addr, online ? 1 : 2);
            if (isFinishing() || isDestroyed()) return;
            main.post(() -> {
                if (deviceList == null) return;
                android.view.View v = deviceList.findViewWithTag("st:" + addr);
                if (v instanceof TextView) applyStatusChip((TextView) v, online ? 1 : 2);
            });
        }, "pd-probe").start();
    }

    private void probeAllDevices() {
        org.json.JSONArray arr = loadDevices();
        for (int i = 0; i < arr.length(); i++) {
            try { probeOnline(arr.getJSONObject(i).optString("a")); } catch (Exception ignore) { }
        }
    }

    private final Runnable homeProbeTick = new Runnable() {
        @Override
        public void run() {
            if (!homeProbing) return;
            probeAllDevices();
            main.postDelayed(this, 8000);
        }
    };

    private void startHomeProbe() {
        if (homeProbing) {
            probeAllDevices();
            return;
        }
        homeProbing = true;
        main.post(homeProbeTick);
    }

    private void stopHomeProbe() {
        homeProbing = false;
        main.removeCallbacks(homeProbeTick);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    /** 纯版本号（去掉 -beta 后缀），用于版本比较与更新检测。 */
    private String appVersion() {
        String v = appVersionLabel();
        return v.replaceFirst("-.*$", "");
    }

    /** 展示用版本号：本地测试包为 1.0.43-beta，正式包为 1.0.43。 */
    private String appVersionLabel() {
        try {
            String v = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            return v == null || v.isEmpty() ? "0.0.0" : v;
        } catch (PackageManager.NameNotFoundException e) {
            return "0.0.0";
        }
    }

    /** 展示用版本号：测试包只显示 1.0.43，BETA 交给旁边的徽标表达，避免重复。 */
    private String versionForDisplay() {
        return isBetaBuild() ? appVersion() : appVersionLabel();
    }

    /** 是否为本地构建的测试包（BETA）：构建渠道由 build.gradle 的 resValue 注入。 */
    private boolean isBetaBuild() {
        return "beta".equals(getString(R.string.pd_channel));
    }

    /** 测试包在全界面打上 BETA 标识，避免与正式发布包混淆。 */
    private void applyBetaMarks() {
        boolean beta = isBetaBuild();
        int vis = beta ? View.VISIBLE : View.GONE;
        if (betaTag != null) betaTag.setVisibility(vis);
        if (betaTagHome != null) betaTagHome.setVisibility(vis);
        if (homeSubtitle != null) {
            homeSubtitle.setText(beta
                    ? "掌中桌面 · 测试版（BETA），非正式发布"
                    : "掌中桌面 · 用手机控制电脑");
        }
        myVersion.setText("当前版本 v" + versionForDisplay());
    }

    // ---------------- 通用：深色主题确认弹窗（统一样式规范） ----------------

    /**
     * 所有自定义弹窗共用的窗口样式：透明背景、限制最大宽度（340dp，屏幕两侧留边）、
     * 高度自适应、屏幕居中。杜绝弹窗撑满全屏。
     */
    void styleDialogWindow(final AlertDialog dlg) {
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

    // ---------------- 我的：运行日志（崩溃/报错记录 + 一键导出） ----------------

    /** 刷新「运行日志」卡片：文件数与占用大小。 */
    private void refreshLogInfo() {
        if (logSizeText == null) return;
        try {
            int count = Logs.fileCount();
            long bytes = Logs.totalBytes();
            logSizeText.setText(count == 0
                    ? "暂无日志"
                    : count + " 个文件 · " + Logs.human(bytes));
        } catch (Throwable t) {
            logSizeText.setText("运行日志");
        }
    }

    /**
     * 日志管理弹窗：说明存储规则 + 当前占用 + 最近崩溃时间，
     * 左「清空」右「保存到手机」（自动合并全部日志，用户不用挑文件）。
     */
    private void showLogPanel() {
        String crashText = "无";
        try {
            long crash = Logs.lastCrashAt();
            if (crash > 0) {
                crashText = new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA)
                        .format(new Date(crash));
            }
        } catch (Throwable ignore) { }
        String msg = "崩溃与报错会自动记录，按天分段保存，最多保留最近 7 天（10 个文件 / 4MB）。\n\n"
                + "当前：" + Logs.fileCount() + " 个文件，共 " + Logs.human(Logs.totalBytes()) + "\n"
                + "最近崩溃：" + crashText + "\n\n"
                + "「保存到手机」会把全部日志合并成一个 txt 存到「下载/PocketDesk」并显示路径，"
                + "可以直接分享给开发者，不用挑文件。";
        confirmDialog("运行日志", msg, "保存到手机", "清空", this::saveLogToPhone, this::confirmClearLogs);
    }

    /** 清空日志二次确认：清完仍有新日志继续记录，不影响使用。 */
    private void confirmClearLogs() {
        String size = Logs.human(Logs.totalBytes());
        confirmDialog("清空运行日志",
                "将删除全部本地日志（" + size + "）。\n\n"
                        + "如果准备反馈问题，请先导出再清空。",
                "清空", () -> {
                    long removed = Logs.clearAll();
                    Logs.i("Log", "用户清空了运行日志（" + Logs.human(removed) + "）");
                    toast("已清空 " + Logs.human(removed) + " 日志");
                    refreshLogInfo();
                });
    }

    /**
     * 一键导出：合并全部日志成一个 txt → 存到手机「下载/PocketDesk」，
     * 弹窗显示路径（可复制 / 直接分享）。存不进公共下载目录时退回应用私有目录并说明原因。
     */
    private void saveLogToPhone() {
        File bundle;
        try {
            Logs.i("Log", "用户导出运行日志到手机");
            bundle = Logs.exportBundle(this);
        } catch (Throwable t) {
            Logs.e("Log", "生成日志文件失败", t);
            toast("导出失败：" + (t.getMessage() == null ? t.toString() : t.getMessage()));
            return;
        }
        String[] saved = null;
        String err = null;
        try {
            saved = copyLogToDownloads(bundle);
        } catch (Throwable t) {
            err = t.getMessage() == null ? t.toString() : t.getMessage();
            Logs.w("Log", "保存到下载目录失败：" + err);
        }
        if (saved == null) {
            showLogSavedDialog("应用私有目录（数据线可取）",
                    bundle.getAbsolutePath(), bundle, err);
            return;
        }
        Logs.i("Log", "日志已保存：" + saved[1]);
        showLogSavedDialog(saved[0], saved[1], bundle, null);
    }

    /** 复制到手机「下载/PocketDesk」，返回 {界面显示路径, 绝对路径}。 */
    private String[] copyLogToDownloads(File src) throws Exception {
        String fileName = src.getName();
        if (Build.VERSION.SDK_INT >= 29) {
            // Android 10+ 走 MediaStore，不需要存储权限，文件管理里能直接看到
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.MediaColumns.DISPLAY_NAME, fileName);
            cv.put(MediaStore.MediaColumns.MIME_TYPE, "text/plain");
            cv.put(MediaStore.MediaColumns.RELATIVE_PATH,
                    Environment.DIRECTORY_DOWNLOADS + "/PocketDesk");
            Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
            if (uri == null) throw new java.io.IOException("系统未返回保存位置");
            java.io.OutputStream os = getContentResolver().openOutputStream(uri);
            if (os == null) throw new java.io.IOException("无法写入文件");
            try {
                copyStream(new java.io.FileInputStream(src), os);
            } finally {
                try { os.close(); } catch (Throwable ignore) { }
            }
            return new String[]{"下载/PocketDesk/" + fileName,
                    Environment.getExternalStorageDirectory()
                            + "/Download/PocketDesk/" + fileName};
        }
        File dir = new File(Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOWNLOADS), "PocketDesk");
        if (!dir.exists() && !dir.mkdirs()) throw new java.io.IOException("无法创建下载目录");
        File dst = new File(dir, fileName);
        java.io.OutputStream os = new java.io.FileOutputStream(dst);
        try {
            copyStream(new java.io.FileInputStream(src), os);
        } finally {
            try { os.close(); } catch (Throwable ignore) { }
        }
        return new String[]{"下载/PocketDesk/" + fileName, dst.getAbsolutePath()};
    }

    private void copyStream(java.io.InputStream in, java.io.OutputStream out) throws Exception {
        try {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.flush();
        } finally {
            try { in.close(); } catch (Throwable ignore) { }
        }
    }

    /** 保存结果弹窗：路径可复制，也能直接分享文件。 */
    private void showLogSavedDialog(String shownPath, String absPath, File file, String err) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundResource(R.drawable.bg_card);
        int p = dp(20);
        box.setPadding(p, dp(22), p, dp(16));

        TextView title = new TextView(this);
        title.setText(err == null ? "日志已保存到手机" : "日志已生成");
        title.setTextColor(0xFFE9F0FF);
        title.setTextSize(16);
        title.setTypeface(null, Typeface.BOLD);
        box.addView(title);

        TextView tip = new TextView(this);
        tip.setText(err == null
                ? "在「文件管理 → 下载 → PocketDesk」里可以找到这个文件，也可以直接分享给开发者。"
                : "系统没让写进下载目录（" + err + "），文件留在应用私有目录，用数据线可以取。");
        tip.setTextColor(0xFFB9C7E4);
        tip.setTextSize(12);
        tip.setLineSpacing(dp(3), 1f);
        tip.setPadding(0, dp(8), 0, dp(10));
        box.addView(tip);

        TextView path = new TextView(this);
        String fileName = file.getName();
        String dir = absPath.endsWith(fileName)
                ? absPath.substring(0, absPath.length() - fileName.length()) : shownPath;
        if (dir.endsWith("/")) dir = dir.substring(0, dir.length() - 1);
        path.setText("文件名：" + fileName + "\n位置：" + dir + "\n完整路径：" + absPath);
        path.setTextColor(0xFF9EE7FF);
        path.setTextSize(11.5f);
        path.setTextIsSelectable(true);
        path.setBackgroundResource(R.drawable.bg_field);
        path.setPadding(dp(12), dp(10), dp(12), dp(10));
        path.setLineSpacing(dp(4), 1f);
        box.addView(path);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(44));
        rlp.topMargin = dp(14);
        box.addView(row, rlp);

        Button share = new Button(this);
        share.setText("分享");
        share.setTextSize(13);
        share.setBackgroundResource(R.drawable.btn_primary);
        share.setTextColor(0xFF07101E);
        share.setTypeface(null, Typeface.BOLD);
        row.addView(share, new LinearLayout.LayoutParams(0, dp(44), 1f));

        Button copy = new Button(this);
        copy.setText("复制路径");
        copy.setTextSize(13);
        copy.setBackgroundResource(R.drawable.btn_secondary);
        copy.setTextColor(0xFFFFFFFF);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, dp(44), 1f);
        clp.leftMargin = dp(8);
        row.addView(copy, clp);

        Button close = new Button(this);
        close.setText("关闭");
        close.setTextSize(13);
        close.setBackgroundResource(R.drawable.btn_secondary);
        close.setTextColor(0xFFFFFFFF);
        LinearLayout.LayoutParams xlp = new LinearLayout.LayoutParams(0, dp(44), 1f);
        xlp.leftMargin = dp(8);
        row.addView(close, xlp);

        final AlertDialog dlg = new AlertDialog.Builder(this).setView(box).create();
        styleDialogWindow(dlg);
        share.setOnClickListener(v -> {
            dlg.dismiss();
            shareLogFile(file);
        });
        copy.setOnClickListener(v -> {
            copyToClipboard(absPath);
            toast("路径已复制");
        });
        close.setOnClickListener(v -> dlg.dismiss());
        try { dlg.show(); } catch (Throwable ignore) { }
    }

    /** 走系统分享面板把日志文件发出去（微信 / QQ / 邮件）。 */
    private void shareLogFile(File out) {
        try {
            Uri uri = FileProvider.getUriForFile(this, "com.pocketdesk.app.fileprovider", out);
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("text/plain");
            send.putExtra(Intent.EXTRA_STREAM, uri);
            send.putExtra(Intent.EXTRA_SUBJECT, "PocketDesk 运行日志");
            send.putExtra(Intent.EXTRA_TEXT,
                    "PocketDesk " + appVersionLabel() + " 运行日志（附件）");
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            send.setClipData(android.content.ClipData.newRawUri("log", uri));
            startActivity(Intent.createChooser(send, "分享运行日志"));
        } catch (Throwable t) {
            Logs.e("Log", "拉起分享失败", t);
            toast("没有可用的分享应用，可到「下载/PocketDesk」里手动发送");
        }
    }

    private CharSequence readTextFile(File f) {
        if (f == null || !f.exists()) return "";
        java.io.FileInputStream in = null;
        try {
            in = new java.io.FileInputStream(f);
            byte[] buf = new byte[(int) Math.min(f.length(), 512 * 1024)];
            int off = 0;
            int n;
            while (off < buf.length && (n = in.read(buf, off, buf.length - off)) > 0) off += n;
            return new String(buf, 0, off, StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return "";
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignore) { }
        }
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
        sub.setText("当前 v" + appVersionLabel() + " → 新版本 v" + ver);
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

    /** 取本机当前局域网 IPv4（优先 Wi-Fi），用于把发现结果按同网段排前。 */
    private String localLanIpv4() {
        String fallback = null;
        try {
            java.util.Enumeration<java.net.NetworkInterface> nis =
                    java.net.NetworkInterface.getNetworkInterfaces();
            while (nis != null && nis.hasMoreElements()) {
                java.net.NetworkInterface ni = nis.nextElement();
                String name = ni.getName() == null ? "" : ni.getName().toLowerCase();
                if (!ni.isUp() || ni.isLoopback()) continue;
                boolean wifi = name.startsWith("wlan");
                boolean virtual = name.startsWith("tun") || name.startsWith("ppp")
                        || name.startsWith("clash") || name.startsWith("utun");
                if (virtual) continue;
                java.util.Enumeration<java.net.InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    java.net.InetAddress a = addrs.nextElement();
                    if (!(a instanceof java.net.Inet4Address) || a.isLoopbackAddress()) continue;
                    String ip = a.getHostAddress();
                    if (ip == null || ip.startsWith("169.254.") || ip.startsWith("198.18.")) continue;
                    if (wifi) return ip;
                    if (fallback == null) fallback = ip;
                }
            }
        } catch (Exception ignored) {
            // 拿不到就退化为「不排序」
        }
        return fallback;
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
                        int port = DEFAULT_PORT;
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
                Logs.e("Net", "局域网发现失败", e);
                main.post(() -> statusText.setText("搜索失败：" + e.getMessage()));
            } finally {
                if (socket != null) socket.close();
            }

            final List<String> result = found;
            // 与本机同网段的地址排前面：电脑可能同时插了以太网(192.168.1.x)和 Wi-Fi(192.168.31.x)，
            // 手机接 Wi-Fi 时默认应连同一网段那个，否则会选中连不上的网卡地址。
            final String selfIp = localLanIpv4();
            if (selfIp != null && selfIp.contains(".")) {
                final String prefix = "http://" + selfIp.substring(0, selfIp.lastIndexOf('.') + 1);
                java.util.Collections.sort(result, (a, b) -> {
                    boolean sa = a.startsWith(prefix);
                    boolean sb = b.startsWith(prefix);
                    if (sa == sb) return 0;
                    return sa ? -1 : 1;
                });
            }
            main.post(() -> {
                btn.setEnabled(true);
                discoverProgress.setVisibility(android.view.View.GONE);
                Logs.i("Net", "自动发现返回 " + result.size() + " 个地址：" + result);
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
