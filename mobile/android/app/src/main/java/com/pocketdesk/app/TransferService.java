package com.pocketdesk.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;
import android.provider.MediaStore;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 局域网互传：常驻前台服务。
 * - UDP 8792：响应扫描广播，告知本机设备名与 HTTP 端口；
 * - TCP 8793：极简 HTTP 服务，处理 /ping、/offer、/status、/upload。
 * 两台装有同版本 App 的手机连同一 Wi-Fi 即可互发文件，接收方在通知/应用内确认。
 */
public class TransferService extends Service {

    static final int DISCOVERY_PORT = 8792;
    static final int HTTP_PORT = 8793;
    static final String DISCOVER_MAGIC = "POCKETDESK_TRANSFER_DISCOVER";
    static final String CHANNEL_ID = "pocketdesk_transfer";

    /** token -> 0 等待确认，1 接收，-1 拒绝；应用内与 HTTP 线程共享。 */
    private static final ConcurrentHashMap<String, Integer> decisions = new ConcurrentHashMap<>();
    /** token -> 传输元数据（kind/fn/sz/from），confirm 后 upload 时用。 */
    private static final ConcurrentHashMap<String, String[]> offers = new ConcurrentHashMap<>();
    /** 还没被确认的 token：界面回到前台时可以重新弹卡片，不再一律回绝。 */
    private static final java.util.Set<String> pending =
            java.util.Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
    /** 接收方点了「取消接收」的 token：读循环看到就立刻停手，半个文件不落盘。 */
    private static final java.util.Set<String> cancelled =
            java.util.Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
    private static final AtomicInteger tokenSeq = new AtomicInteger(1);

    static final String PREFS = "pocketdesk_transfer";
    static final String KEY_HISTORY = "history";

    /**
     * 接收进度回调：同一进程里由接收弹窗注册，用来画头像外圈的环形进度条。
     * 所有回调都在 HTTP 线程上，实现方自己 post 到主线程。
     */
    interface TransferProgress {
        void onProgress(String token, long done, long total);

        void onFinish(String token, boolean ok, String savedPath);
    }

    private static volatile TransferProgress progressSink;

    /** 传 null 取消监听（弹窗关闭时务必调用，避免持有已销毁的界面）。 */
    static void setProgressSink(TransferProgress sink) {
        progressSink = sink;
    }

    private static void reportProgress(String token, long done, long total) {
        TransferProgress s = progressSink;
        if (s == null || token == null) return;
        try {
            s.onProgress(token, done, total);
        } catch (Throwable ignore) { }
    }

    private static void reportFinish(String token, boolean ok, String savedPath) {
        TransferProgress s = progressSink;
        if (s == null || token == null) return;
        try {
            s.onFinish(token, ok, savedPath);
        } catch (Throwable ignore) { }
    }

    /** 接收方点击「接收 / 拒绝」后调用，供 HTTP 轮询线程读取结果。 */
    static void respond(String token, boolean accept) {
        if (token != null) {
            Logs.i("Transfer", "本机" + (accept ? "接受" : "拒绝") + "接收请求 token=" + token);
            decisions.put(token, accept ? 1 : -1);
            pending.remove(token);
        }
    }

    /**
     * 一次性回绝所有还没确认的请求。
     * 现在只在真正需要「清场」时用（比如用户手动清空），普通退到后台不再调用：
     * 离开界面就回绝会让「对方刚发过来、我还没回来」的请求白白丢掉。
     */
    static void rejectAllPending() {
        int n = 0;
        for (String t : new java.util.ArrayList<>(pending)) {
            decisions.put(t, -1);
            pending.remove(t);
            n++;
        }
        if (n > 0) Logs.i("Transfer", "回绝 " + n + " 个未确认请求");
    }

    /** 还在等确认的请求（token, kind, name, size, from）：界面回到前台据此重新弹卡片。 */
    static java.util.List<String[]> pendingOffers() {
        java.util.List<String[]> out = new java.util.ArrayList<>();
        for (String t : new java.util.ArrayList<>(pending)) {
            String[] meta = offers.get(t);
            if (meta == null) continue;
            out.add(new String[]{t, meta[0], meta[1], meta[2], meta[3]});
        }
        return out;
    }

    /** 接收方点「取消接收」：读循环下一轮就会退出，不落盘半截文件。 */
    static void cancelReceive(String token) {
        if (token == null) return;
        cancelled.add(token);
        Logs.i("Transfer", "本机取消接收 token=" + token);
    }

    /** 读取接收历史（JSON 数组）：{k:text|file, n:名称, s:大小, t:时间, y:类型, p:路径, c:文本, f:来源}。 */
    static JSONArray loadHistory(Context ctx) {
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            return new JSONArray(sp.getString(KEY_HISTORY, "[]"));
        } catch (Throwable t) {
            return new JSONArray();
        }
    }

    static void saveHistory(Context ctx, JSONArray arr) {
        try {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putString(KEY_HISTORY, arr.toString()).apply();
        } catch (Throwable ignore) { }
    }

    /** 追加一条接收记录，最多保留 200 条。 */
    private void addHistory(String kind, String name, String size, String type,
                            String path, String content, String from) {
        try {
            JSONArray arr = loadHistory(this);
            JSONObject o = new JSONObject();
            o.put("k", kind);
            o.put("n", name == null ? "" : name);
            o.put("s", size == null ? "" : size);
            o.put("t", System.currentTimeMillis());
            o.put("y", type == null ? "" : type);
            o.put("p", path == null ? "" : path);
            o.put("c", content == null ? "" : content);
            o.put("f", from == null ? "" : from);
            arr.put(o);
            while (arr.length() > 200) arr.remove(0);
            saveHistory(this, arr);
        } catch (Throwable ignore) { }
    }

    private volatile boolean running = false;
    private DatagramSocket udpSocket;
    private ServerSocket httpServer;
    private ExecutorService pool;
    /** UDP / HTTP 重建日志限流：各每分钟最多一条，避免刷爆日志。 */
    private long lastUdpErrLog = 0;
    private long lastHttpErrLog = 0;
    private long lastRebuildLog = 0;
    /** 本机应答最近一次自检通过的时刻；界面据此判断「本机是否可被搜到」。 */
    private static volatile long lastHealthyAt = 0;
    /** 供 Activity 直接调用：服务实例还在时能就地拉起线程、触发重建。 */
    private static volatile TransferService INSTANCE;
    private Thread udpThread, httpThread, watchThread;
    private android.net.wifi.WifiManager.MulticastLock multicastLock;
    private android.net.ConnectivityManager.NetworkCallback netCallback;

    @Override
    public void onCreate() {
        super.onCreate();
        Logs.init(this);
        Logs.i("Service", "互传服务启动（UDP " + DISCOVERY_PORT + " / HTTP " + HTTP_PORT + "）");
        startAsForeground();
        INSTANCE = this;
        pool = Executors.newCachedThreadPool();
        startLoops();
        acquireMulticastLock();
        watchNetwork();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    /**
     * 拉起（或拉回）三根线程：接收、HTTP、看门狗。
     * 线程死掉、socket 还在的「假活」状态是单向不可见的根源，所以任何时刻都能重来。
     */
    private synchronized void startLoops() {
        if (pool == null || pool.isShutdown()) pool = Executors.newCachedThreadPool();
        running = true;
        if (udpThread == null || !udpThread.isAlive()) {
            udpThread = new Thread(this::udpLoop, "pd-transfer-udp");
            udpThread.start();
        }
        if (httpThread == null || !httpThread.isAlive()) {
            httpThread = new Thread(this::httpLoop, "pd-transfer-http");
            httpThread.start();
        }
        if (watchThread == null || !watchThread.isAlive()) {
            watchThread = new Thread(this::watchdogLoop, "pd-transfer-watch");
            watchThread.start();
        }
    }

    /** 界面进入互传页 / 回到前台时调用：服务假死也能被拉起来。 */
    static void ensureAlive(Context ctx) {
        TransferService s = INSTANCE;
        if (s != null) {
            s.startLoops();
            if (!responderHealthy()) s.rebuild("进入互传页自检未通过");
            return;
        }
        try {
            Intent it = new Intent(ctx, TransferService.class);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(it);
            else ctx.startService(it);
        } catch (Throwable ignore) { }
    }

    /** 本机应答是否正常（看门狗每 8 秒自检一次）。 */
    static boolean responderHealthy() {
        return System.currentTimeMillis() - lastHealthyAt < 20000;
    }

    /**
     * 关掉现有 socket，让接收/HTTP 线程下一轮重建。
     * 网络切换、Wi-Fi 重连后旧 socket 可能「还在但不收包」，这种状态不会抛异常，只能靠主动重建。
     */
    private void rebuild(String why) {
        long now = System.currentTimeMillis();
        if (now - lastRebuildLog > 30000) {
            lastRebuildLog = now;
            Logs.i("Service", "重建互传监听（" + why + "）");
        }
        lastHealthyAt = 0;
        try { DatagramSocket u = udpSocket; if (u != null) u.close(); } catch (Throwable ignore) { }
        try { ServerSocket h = httpServer; if (h != null) h.close(); } catch (Throwable ignore) { }
    }

    /** 部分 ROM（含 MIUI）省电时会过滤广播/组播帧，不持锁收不到扫描请求。 */
    private void acquireMulticastLock() {
        try {
            android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager)
                    getApplicationContext().getSystemService(WIFI_SERVICE);
            if (wm == null) return;
            multicastLock = wm.createMulticastLock("pocketdesk-discovery");
            multicastLock.setReferenceCounted(false);
            multicastLock.acquire();
        } catch (Throwable t) {
            Logs.e("Service", "MulticastLock 获取失败（不影响单播，广播可能收不到）", t);
        }
    }

    /** Wi-Fi 地址/状态一变就重建：换 IP、掉线重连是最常见的「突然搜不到本机」诱因。 */
    private void watchNetwork() {
        try {
            android.net.ConnectivityManager cm =
                    (android.net.ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            if (cm == null) return;
            android.net.NetworkRequest req = new android.net.NetworkRequest.Builder()
                    .addTransportType(android.net.NetworkCapabilities.TRANSPORT_WIFI)
                    .build();
            netCallback = new android.net.ConnectivityManager.NetworkCallback() {
                @Override public void onAvailable(android.net.Network n) { rebuild("Wi-Fi 可用"); }
                @Override public void onLost(android.net.Network n) { rebuild("Wi-Fi 断开"); }
                @Override public void onLinkPropertiesChanged(android.net.Network n,
                                                              android.net.LinkProperties lp) {
                    rebuild("Wi-Fi 地址变化");
                }
            };
            cm.registerNetworkCallback(req, netCallback);
        } catch (Throwable t) {
            Logs.e("Service", "注册网络变化监听失败", t);
        }
    }

    @Override
    public void onDestroy() {
        Logs.i("Service", "互传服务停止");
        running = false;
        INSTANCE = null;
        lastHealthyAt = 0;
        if (udpSocket != null) udpSocket.close();
        if (httpServer != null) {
            try { httpServer.close(); } catch (IOException ignored) { }
        }
        if (netCallback != null) {
            try {
                android.net.ConnectivityManager cm =
                        (android.net.ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
                if (cm != null) cm.unregisterNetworkCallback(netCallback);
            } catch (Throwable ignore) { }
            netCallback = null;
        }
        if (multicastLock != null) {
            try { if (multicastLock.isHeld()) multicastLock.release(); } catch (Throwable ignore) { }
            multicastLock = null;
        }
        if (pool != null) pool.shutdownNow();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    // ---------------- 前台通知 ----------------

    private void startAsForeground() {
        createChannel();
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            b = new Notification.Builder(this, CHANNEL_ID);
        } else {
            b = new Notification.Builder(this);
        }
        Intent open = new Intent(this, MainActivity.class);
        open.putExtra("transfer_open", true);
        int flag = PendingIntent.FLAG_UPDATE_CURRENT
                | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0);
        PendingIntent pi = PendingIntent.getActivity(this, 10, open, flag);
        Notification n = b.setSmallIcon(android.R.drawable.stat_sys_upload)
                .setContentTitle("PocketDesk 局域网互传")
                .setContentText("同一 Wi-Fi 下可被发现并接收文件，点此打开")
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(1001, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else {
                startForeground(1001, n);
            }
        } catch (Throwable t) {
            // 个别 ROM 对前台服务类型校验严格，降级为不带类型
            try { startForeground(1001, n); } catch (Throwable ignore) { }
        }
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "局域网互传",
                NotificationManager.IMPORTANCE_HIGH);
        ch.setDescription("设备发现与文件接收提醒");
        nm.createNotificationChannel(ch);
    }

    private void notifyOffer(String token, String kind, String name, String size, String from) {
        createChannel();
        boolean isText = "text".equals(kind);
        String title = isText ? "收到文本投送" : "收到文件发送请求";
        String preview = isText ? (from + " 想投送一段文本，点击查看") : (from + " → " + name + " (" + size + ")");
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            b = new Notification.Builder(this, CHANNEL_ID);
        } else {
            b = new Notification.Builder(this);
        }
        Intent open = new Intent(this, MainActivity.class);
        open.putExtra("transfer_token", token);
        open.putExtra("transfer_name", name);
        open.putExtra("transfer_size", size);
        open.putExtra("transfer_from", from);
        open.putExtra("transfer_kind", kind);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int flag = PendingIntent.FLAG_UPDATE_CURRENT
                | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0);
        PendingIntent pi = PendingIntent.getActivity(this, token.hashCode(), open, flag);
        Notification n = b.setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(title)
                .setContentText(preview)
                .setStyle(new Notification.BigTextStyle().bigText(preview + "，点击选择接收或拒绝"))
                .setContentIntent(pi)
                .setAutoCancel(true)
                .setVibrate(new long[]{0, 180, 120, 180})
                .build();
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) {
            try { nm.notify(2000 + Math.abs(token.hashCode() % 100000), n); } catch (Throwable ignore) { }
        }
        // 应用在前台时直接弹窗（MainActivity 注册的动态接收器）
        try {
            Intent in = new Intent("com.pocketdesk.TRANSFER_OFFER");
            in.setPackage(getPackageName());
            in.putExtra("token", token).putExtra("name", name)
                    .putExtra("size", size).putExtra("from", from)
                    .putExtra("kind", kind);
            sendBroadcast(in);
        } catch (Throwable ignore) { }
    }

    /** 对方取消投送：通知界面把还在等确认的卡片收掉。 */
    private void broadcastCancel(String token) {
        try {
            Intent in = new Intent("com.pocketdesk.TRANSFER_CANCEL");
            in.setPackage(getPackageName());
            in.putExtra("token", token);
            sendBroadcast(in);
        } catch (Throwable ignore) { }
    }

    private void notifyDone(String name, boolean ok, String detail) {
        createChannel();
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            b = new Notification.Builder(this, CHANNEL_ID);
        } else {
            b = new Notification.Builder(this);
        }
        Notification n = b.setSmallIcon(ok ? android.R.drawable.stat_sys_download_done
                        : android.R.drawable.stat_notify_error)
                .setContentTitle(ok ? "文件已接收" : "文件接收失败")
                .setContentText(ok ? name + " 已保存到 下载/PocketDesk" : detail)
                .setAutoCancel(true)
                .build();
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) {
            try { nm.notify(3000 + tokenSeq.getAndIncrement() % 100000, n); } catch (Throwable ignore) { }
        }
    }

    /** 文本到达通知：点击进来后由 MainActivity 从历史里取出文本弹出查看框。 */
    private void notifyTextArrived(String text, String from) {
        createChannel();
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            b = new Notification.Builder(this, CHANNEL_ID);
        } else {
            b = new Notification.Builder(this);
        }
        Intent open = new Intent(this, MainActivity.class);
        open.putExtra("transfer_show_text", true);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int flag = PendingIntent.FLAG_UPDATE_CURRENT
                | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0);
        PendingIntent pi = PendingIntent.getActivity(this, 4001, open, flag);
        String preview = text.length() > 60 ? text.substring(0, 60) + "…" : text;
        Notification n = b.setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("收到文本 · " + (from == null || from.isEmpty() ? "未知设备" : from))
                .setContentText(preview)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build();
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) {
            try { nm.notify(4002, n); } catch (Throwable ignore) { }
        }
        // 前台直接在应用内弹出文本查看框
        try {
            Intent in = new Intent("com.pocketdesk.TRANSFER_TEXT");
            in.setPackage(getPackageName());
            in.putExtra("text", text).putExtra("from", from == null ? "" : from);
            sendBroadcast(in);
        } catch (Throwable ignore) { }
    }

    /** 按 UTF-8 读取 body 为文本；读到的字节数与声明长度不符（对方中途断开）返回 null。 */
    private static String readText(InputStream in, int length) {
        try {
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int remain = length > 0 ? length : Integer.MAX_VALUE;
            int got = 0;
            while (remain > 0) {
                int want = Math.min(buf.length, remain);
                int n = in.read(buf, 0, want);
                if (n < 0) break;
                bos.write(buf, 0, n);
                remain -= n;
                got += n;
            }
            if (length > 0 && got != length) return null;   // 半截数据不算成功
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String humanSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.CHINA, "%.1f KB", bytes / 1024.0);
        return String.format(Locale.CHINA, "%.1f MB", bytes / (1024.0 * 1024.0));
    }

    // ---------------- UDP 发现应答 ----------------

    private String deviceName() {
        // targetSdk 34 下 Settings.Secure 的 bluetooth_name 只对 targetSdk<=31 开放，
        // 直接读会抛 SecurityException 把服务打挂（Android 14 实测）；逐个 try，读不到就用型号。
        try {
            String n = android.provider.Settings.Global.getString(
                    getContentResolver(), android.provider.Settings.Global.DEVICE_NAME);
            if (n != null && !n.trim().isEmpty()) return sanitizeName(n);
        } catch (Throwable ignore) { }
        try {
            String n = android.provider.Settings.Secure.getString(
                    getContentResolver(), "bluetooth_name");
            if (n != null && !n.trim().isEmpty()) return sanitizeName(n);
        } catch (Throwable ignore) { }
        String model = Build.MODEL;
        if (model == null || model.trim().isEmpty()) model = "PocketDesk 手机";
        return sanitizeName(model);
    }

    private static String sanitizeName(String n) {
        return n.replace("\\", "").replace("\"", "").replace("\n", " ").trim();
    }

    private void udpLoop() {
        byte[] buf = new byte[1024];
        // 绑定失败（端口被占/网络切换）不要一死了之：隔两秒重试，
        // 否则本机会永远「扫得到别人、别人扫不到我」，表现为单向不可见。
        while (running) {
            DatagramSocket sock = null;
            try {
                sock = new DatagramSocket(null);
                sock.setReuseAddress(true);
                sock.bind(new InetSocketAddress(DISCOVERY_PORT));
                sock.setBroadcast(true);
                // 读超时有两个用处：定期醒来看一眼 running；rebuild() 关掉 socket 后
                // 阻塞中的 receive 不一定被唤醒，靠超时也能退出重来。
                sock.setSoTimeout(4000);
                udpSocket = sock;
                lastHealthyAt = System.currentTimeMillis();
                while (running) {
                    DatagramPacket req = new DatagramPacket(buf, buf.length);
                    try {
                        sock.receive(req);
                    } catch (SocketTimeoutException ste) {
                        continue;
                    }
                    String msg = new String(req.getData(), 0, req.getLength(),
                            StandardCharsets.UTF_8).trim();
                    if (!DISCOVER_MAGIC.equals(msg)) continue;
                    String json = "{\"n\":\"" + deviceName() + "\",\"p\":" + HTTP_PORT + "}";
                    byte[] out = json.getBytes(StandardCharsets.UTF_8);
                    try {
                        sock.send(new DatagramPacket(out, out.length, req.getAddress(), req.getPort()));
                    } catch (Throwable ignore) {
                        // 单个回包失败（对端已关）不影响继续监听
                    }
                }
            } catch (Throwable t) {
                if (!running) return;
                lastHealthyAt = 0;
                long now = System.currentTimeMillis();
                if (now - lastUdpErrLog > 60000) {
                    lastUdpErrLog = now;
                    Logs.e("Service", "UDP " + DISCOVERY_PORT + " 中断，2 秒后重建（期间本机可能暂时扫不到）", t);
                }
                try {
                    Thread.sleep(2000);
                } catch (InterruptedException e) {
                    return;
                }
            } finally {
                if (sock != null) {
                    try { sock.close(); } catch (Throwable ignore) { }
                }
                if (udpSocket == sock) udpSocket = null;
            }
        }
    }

    /**
     * 看门狗：每 8 秒走环回地址问自己一句。socket「还在但不收包」时不会抛任何异常，
     * 只能主动探测；连续收不到应答就重建监听，避免长期单向不可见。
     */
    private void watchdogLoop() {
        while (running) {
            try {
                Thread.sleep(8000);
            } catch (InterruptedException e) {
                return;
            }
            if (!running) return;
            // UDP 与 HTTP 要分别自检：只探 UDP 的话，HTTP 监听线程死了也发现不了——
            // 表现为「对方扫得到我这台机、一发文件就连接失败」，正是单向收不到的典型症状。
            boolean udpOk = selfProbe();
            boolean httpOk = udpOk && httpSelfProbe();
            if (udpOk && httpOk) {
                lastHealthyAt = System.currentTimeMillis();
            } else {
                Logs.e("Service", (udpOk ? "HTTP" : "UDP") + " 自检无应答（UDP " + DISCOVERY_PORT
                        + " / HTTP " + HTTP_PORT + "），重建监听");
                rebuild(udpOk ? "HTTP 自检无应答" : "UDP 自检无应答");
            }
        }
    }

    /** 走 127.0.0.1 探测自己：不依赖 Wi-Fi 是否连着，只验证 socket 真的在收包。 */
    private boolean selfProbe() {
        DatagramSocket probe = null;
        try {
            probe = new DatagramSocket();
            probe.setSoTimeout(1200);
            byte[] data = DISCOVER_MAGIC.getBytes(StandardCharsets.UTF_8);
            probe.send(new DatagramPacket(data, data.length,
                    java.net.InetAddress.getByName("127.0.0.1"), DISCOVERY_PORT));
            byte[] buf = new byte[512];
            DatagramPacket r = new DatagramPacket(buf, buf.length);
            probe.receive(r);
            String s = new String(r.getData(), 0, r.getLength(), StandardCharsets.UTF_8);
            return s.contains("\"p\":");
        } catch (Throwable t) {
            return false;
        } finally {
            if (probe != null) {
                try { probe.close(); } catch (Throwable ignore) { }
            }
        }
    }

    // ---------------- 极简 HTTP 服务 ----------------

    /** 走 127.0.0.1 探测自己的 HTTP 接收口：能回 200 才算真的能收文件。 */
    private boolean httpSelfProbe() {
        java.net.Socket s = null;
        try {
            s = new java.net.Socket();
            s.connect(new java.net.InetSocketAddress("127.0.0.1", HTTP_PORT), 1200);
            s.setSoTimeout(1500);
            String req = "GET /ping HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n";
            s.getOutputStream().write(req.getBytes(StandardCharsets.ISO_8859_1));
            s.getOutputStream().flush();
            byte[] buf = new byte[64];
            int n = s.getInputStream().read(buf);
            return n > 0 && new String(buf, 0, n, StandardCharsets.ISO_8859_1).contains("200");
        } catch (Throwable t) {
            return false;
        } finally {
            if (s != null) {
                try { s.close(); } catch (Throwable ignore) { }
            }
        }
    }

    private void httpLoop() {
        while (running) {
            ServerSocket ss = null;
            try {
                ss = new ServerSocket();
                ss.setReuseAddress(true);
                ss.bind(new InetSocketAddress(HTTP_PORT));
                httpServer = ss;
                while (running) {
                    Socket accepted;
                    try {
                        accepted = ss.accept();
                    } catch (Throwable acceptErr) {
                        // 以前这里抛异常会直接结束整个方法，但监听 socket 仍占着端口：
                        // 表现为「端口能连上却没人处理」，对端扫不到本机、传文件也卡住。
                        // 现在退出内层循环，交给外层重建监听。
                        if (!running) break;
                        throw acceptErr;
                    }
                    final Socket s = accepted;
                    try {
                        pool.execute(() -> {
                            try {
                                s.setSoTimeout(30000);
                                handle(s);
                            } catch (Throwable ignore) {
                            } finally {
                                try { s.close(); } catch (IOException ignored) { }
                            }
                        });
                    } catch (Throwable rejected) {
                        // 线程池异常（被关闭等）：关掉这条连接，监听继续
                        try { s.close(); } catch (Throwable ignore) { }
                    }
                }
            } catch (Throwable t) {
                if (!running) return;
                long now = System.currentTimeMillis();
                if (now - lastHttpErrLog > 60000) {
                    lastHttpErrLog = now;
                    Logs.e("Service", "HTTP " + HTTP_PORT + " 监听中断，1 秒后重建", t);
                }
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException e) {
                    return;
                }
            } finally {
                if (ss != null) {
                    try { ss.close(); } catch (Throwable ignore) { }
                }
                if (httpServer == ss) httpServer = null;
            }
        }
    }

    private void handle(Socket s) throws IOException {
        InputStream in = s.getInputStream();
        OutputStream os = s.getOutputStream();
        // 逐字节读请求头，避免 BufferedReader 预读把 body 吞掉
        ByteArrayOutputStream hb = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) != -1) {
            hb.write(b);
            if (hb.size() >= 4) {
                byte[] a = hb.toByteArray();
                int n = a.length;
                if (a[n - 4] == '\r' && a[n - 3] == '\n'
                        && a[n - 2] == '\r' && a[n - 1] == '\n') break;
            }
        }
        String head = hb.toString("ISO-8859-1");
        String[] lines = head.split("\r\n");
        if (lines.length == 0) return;
        String[] first = lines[0].split(" ");
        if (first.length < 2) return;
        String method = first[0];
        String target = first[1];
        int q = target.indexOf('?');
        String path = q >= 0 ? target.substring(0, q) : target;
        String query = q >= 0 ? target.substring(q + 1) : "";
        int contentLength = 0;
        for (int i = 1; i < lines.length; i++) {
            if (lines[i].toLowerCase(Locale.ROOT).startsWith("content-length:")) {
                try { contentLength = Integer.parseInt(lines[i].substring(15).trim()); }
                catch (NumberFormatException ignored) { }
            }
        }

        if ("GET".equals(method) && "/ping".equals(path)) {
            json(os, "{\"app\":\"pocketdesk\",\"n\":\"" + deviceName() + "\",\"p\":" + HTTP_PORT + "}");
        } else if (("/offer".equals(path)) && ("GET".equals(method) || "POST".equals(method))) {
            String fn = param(query, "fn", "");
            String sz = param(query, "sz", "0");
            String from = param(query, "from", "未知设备");
            String kind = param(query, "kind", "file");   // text | file
            String token = "t" + tokenSeq.getAndIncrement();
            decisions.put(token, 0);
            pending.add(token);
            offers.put(token, new String[]{kind, fn, sz, from});
            Logs.i("Transfer", "收到投送请求 kind=" + kind + " name=" + fn + " size=" + sz
                    + " from=" + from + " token=" + token + " 来自 " + s.getInetAddress().getHostAddress());
            notifyOffer(token, kind, fn, sz, from);
            json(os, "{\"token\":\"" + token + "\"}");
        } else if ("GET".equals(method) && "/cancel".equals(path)) {
            // 发送方点了「取消发送」：立刻作废，别让接收方还挂着卡片等
            String token = param(query, "token", "");
            if (!token.isEmpty()) {
                decisions.put(token, -1);
                pending.remove(token);
                offers.remove(token);
                Logs.i("Transfer", "对方取消投送 token=" + token);
                broadcastCancel(token);
            }
            json(os, "{\"ok\":true}");
        } else if ("GET".equals(method) && "/status".equals(path)) {
            String token = param(query, "token", "");
            int state = token.isEmpty() ? -1 : (decisions.getOrDefault(token, -1));
            if (state != 0) pending.remove(token);
            json(os, "{\"state\":" + state + "}");
        } else if ("POST".equals(method) && "/upload".equals(path)) {
            String token = param(query, "token", "");
            pending.remove(token);
            Integer decide = decisions.remove(token);
            String[] meta = offers.remove(token);
            if (decide == null || decide != 1) {
                json(os, "{\"ok\":false,\"msg\":\"rejected\"}");
                return;
            }
            String kind = meta != null ? meta[0] : "file";
            String from = meta != null ? meta[3] : "";
            boolean ok;
            if ("text".equals(kind)) {
                // 文本：按 UTF-8 读取，写入接收历史并弹文本框
                String text = readText(in, contentLength);
                addHistory("text", "文本", text == null ? "0 字" : text.length() + " 字",
                        "文本", "", text, from);
                notifyTextArrived(text == null ? "" : text, from);
                ok = text != null;
            } else {
                String fn = meta != null ? meta[1] : param(query, "fn", "file");
                reportProgress(token, 0, contentLength);
                String saved = saveFile(in, fn, contentLength, token);
                ok = saved != null;
                boolean wasCancelled = cancelled.remove(token);
                if (ok) {
                    addHistory("file", safeName(fn), humanSize(contentLength),
                            guessMime(safeName(fn)), saved, "", from);
                }
                // 用户自己取消的，不要再发一条「接收失败」的通知吓人
                if (!wasCancelled) {
                    notifyDone(fn, ok, ok ? "" : "写入下载目录失败");
                }
                reportFinish(token, ok, saved);
            }
            if (ok) {
                Logs.i("Transfer", "接收完成 kind=" + kind + " size=" + contentLength + " token=" + token);
            } else {
                Logs.e("Transfer", "接收失败 kind=" + kind + " 声明长度=" + contentLength
                        + " token=" + token + "（发送方中断或写入失败）");
            }
            json(os, "{\"ok\":" + ok + ",\"msg\":\"" + (ok ? "ok" : "failed") + "\"}");
        } else {
            json(os, "{\"ok\":false,\"msg\":\"unknown\"}");
        }
    }

    private void json(OutputStream os, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        os.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json; charset=utf-8\r\n"
                + "Content-Length: " + bytes.length + "\r\nConnection: close\r\n\r\n")
                .getBytes(StandardCharsets.ISO_8859_1));
        os.write(bytes);
        os.flush();
    }

    private static String param(String query, String key, String def) {
        String[] parts = query.split("&");
        for (String p : parts) {
            int i = p.indexOf('=');
            if (i < 0) continue;
            if (!p.substring(0, i).equals(key)) continue;
            try { return java.net.URLDecoder.decode(p.substring(i + 1), "UTF-8"); }
            catch (Exception e) { return p.substring(i + 1); }
        }
        return def;
    }

    /** 文件名去掉路径与危险字符，避免目录穿越。 */
    private static String safeName(String name) {
        String n = name == null ? "" : name.trim();
        int slash = Math.max(n.lastIndexOf('/'), n.lastIndexOf('\\'));
        if (slash >= 0) n = n.substring(slash + 1);
        n = n.replace("..", "_").replace(":", "_").replace("\"", "").trim();
        if (n.isEmpty()) n = "PocketDesk_文件";
        return n;
    }

    private String saveFile(InputStream in, String rawName, int length, String token) {
        String name = safeName(rawName);
        String mime = guessMime(name);
        // 先把收到的字节完整读进内存，再分别写入不同目标，避免 InputStream 只能读一次。
        byte[] data;
        try {
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int remain = length > 0 ? length : Integer.MAX_VALUE;
            int lastPct = -1;
            while (remain > 0) {
                // 接收方点了「取消接收」：立刻停手，半截数据直接丢掉，不写进下载目录
                if (token != null && cancelled.contains(token)) {
                    Logs.i("Transfer", "接收已取消，丢弃已收 " + bos.size() + " 字节 token=" + token);
                    return null;
                }
                int want = Math.min(buf.length, remain);
                int n = in.read(buf, 0, want);
                if (n < 0) break;
                bos.write(buf, 0, n);
                remain -= n;
                // 每跨 1% 报一次进度：既够顺滑，也不会把回调刷爆
                if (length > 0) {
                    int pct = (int) (bos.size() * 100L / length);
                    if (pct != lastPct) {
                        lastPct = pct;
                        reportProgress(token, bos.size(), length);
                    }
                }
            }
            data = bos.toByteArray();
        } catch (Throwable t) {
            return null;
        }
        if (data.length == 0 && length > 0) return null;
        // 对方中途退出/断网：收到的字节数不足声明长度，宁可报失败也不要存半个文件
        if (length > 0 && data.length != length) return null;

        // 方案 A（API 29+）：MediaStore 写入公共 Download/PocketDesk，写入后回读校验
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Downloads.DISPLAY_NAME, name);
                cv.put(MediaStore.Downloads.MIME_TYPE, mime);
                cv.put(MediaStore.Downloads.RELATIVE_PATH,
                        android.os.Environment.DIRECTORY_DOWNLOADS + "/PocketDesk");
                cv.put(MediaStore.Downloads.IS_PENDING, 1);
                Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                if (uri != null) {
                    OutputStream os = getContentResolver().openOutputStream(uri);
                    if (os != null) {
                        try {
                            os.write(data);
                            os.flush();
                        } finally {
                            try { os.close(); } catch (IOException ignored) { }
                        }
                        cv.clear();
                        cv.put(MediaStore.Downloads.IS_PENDING, 0);
                        getContentResolver().update(uri, cv, null, null);
                        // 回读校验：能读回等长数据才算成功
                        InputStream check = getContentResolver().openInputStream(uri);
                        if (check != null) {
                            try {
                                int total = 0;
                                byte[] b = new byte[8192];
                                int n;
                                while ((n = check.read(b)) > 0) total += n;
                                if (total == data.length) return uri.toString();
                            } finally {
                                try { check.close(); } catch (IOException ignored) { }
                            }
                        }
                    }
                    // MediaStore 写入无效则删除这条记录，走降级方案
                    try { getContentResolver().delete(uri, null, null); } catch (Throwable ignore) { }
                }
            } catch (Throwable ignore) { }
        }

        // 方案 B（降级 / API<29）：直接写文件系统，公共 Download/PocketDesk，失败退私有目录
        try {
            File dir = null;
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                File pub = new File(android.os.Environment.getExternalStoragePublicDirectory(
                        android.os.Environment.DIRECTORY_DOWNLOADS), "PocketDesk");
                if (pub.exists() || pub.mkdirs()) dir = pub;
            }
            if (dir == null) {
                dir = getExternalFilesDir("Transfer");
                if (dir != null && !dir.exists()) dir.mkdirs();
            }
            if (dir == null) return null;
            File f = uniqueFile(dir, name);
            OutputStream os = new FileOutputStream(f);
            try {
                os.write(data);
                os.flush();
            } finally {
                try { os.close(); } catch (IOException ignored) { }
            }
            return f.exists() && f.length() == data.length ? f.getAbsolutePath() : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static File uniqueFile(File dir, String name) {
        File f = new File(dir, name);
        int idx = 1;
        while (f.exists()) {
            int dot = name.lastIndexOf('.');
            String stem = dot > 0 ? name.substring(0, dot) : name;
            String ext = dot > 0 ? name.substring(dot) : "";
            f = new File(dir, stem + "(" + idx++ + ")" + ext);
        }
        return f;
    }

    private static String guessMime(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        if (n.endsWith(".png")) return "image/png";
        if (n.endsWith(".jpg") || n.endsWith(".jpeg")) return "image/jpeg";
        if (n.endsWith(".gif")) return "image/gif";
        if (n.endsWith(".pdf")) return "application/pdf";
        if (n.endsWith(".txt")) return "text/plain";
        if (n.endsWith(".zip")) return "application/zip";
        if (n.endsWith(".mp4")) return "video/mp4";
        if (n.endsWith(".mp3")) return "audio/mpeg";
        return "application/octet-stream";
    }

    private static void copy(InputStream in, OutputStream out, int length) throws IOException {
        byte[] buf = new byte[16384];
        int remain = length > 0 ? length : Integer.MAX_VALUE;
        while (remain > 0) {
            int want = Math.min(buf.length, remain);
            int n = in.read(buf, 0, want);
            if (n < 0) break;
            out.write(buf, 0, n);
            remain -= n;
        }
    }

    /** 广播目标：全局广播 + 各网卡的子网广播（部分 ROM/VPN 会拦 255.255.255.255）。 */
    private static java.util.List<java.net.InetAddress> broadcastTargets() {
        java.util.List<java.net.InetAddress> out = new java.util.ArrayList<>();
        try {
            out.add(java.net.InetAddress.getByName("255.255.255.255"));
        } catch (Throwable ignore) { }
        try {
            java.util.Enumeration<java.net.NetworkInterface> ens =
                    java.net.NetworkInterface.getNetworkInterfaces();
            while (ens.hasMoreElements()) {
                java.net.NetworkInterface ni = ens.nextElement();
                if (ni == null || !ni.isUp() || ni.isLoopback()) continue;
                for (java.net.InterfaceAddress ia : ni.getInterfaceAddresses()) {
                    java.net.InetAddress b = ia.getBroadcast();
                    if (b != null && !out.contains(b)) out.add(b);
                }
            }
        } catch (Throwable ignore) { }
        return out;
    }

    /** 供 MainActivity 扫描使用：广播 + 对上次发现的设备单播，返回 LAN 内可互传设备。 */
    static java.util.List<String> discover(Context ctx) {
        java.util.List<String> result = new java.util.ArrayList<>();
        DatagramSocket socket = null;
        android.net.wifi.WifiManager.MulticastLock ml = null;
        try {
            // 扫描期间持组播锁，否则部分 ROM（含 MIUI 省电）会直接丢掉广播帧
            try {
                android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager)
                        ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                if (wm != null) {
                    ml = wm.createMulticastLock("pocketdesk-scan");
                    ml.setReferenceCounted(false);
                    ml.acquire();
                }
            } catch (Throwable ignore) { }
            socket = new DatagramSocket(0);
            socket.setBroadcast(true);
            socket.setSoTimeout(300);
            byte[] data = DISCOVER_MAGIC.getBytes(StandardCharsets.UTF_8);
            java.util.List<java.net.InetAddress> targets = broadcastTargets();
            // 上次发现过的设备补一遍单播：AP 隔离或广播过滤时，单播往往还通
            for (String ip : knownDeviceIps(ctx)) {
                try {
                    java.net.InetAddress a = java.net.InetAddress.getByName(ip);
                    if (!targets.contains(a)) targets.add(a);
                } catch (Throwable ignore) { }
            }
            long deadline = System.currentTimeMillis() + 3500;
            long nextSend = 0;
            byte[] buf = new byte[1024];
            java.util.Set<String> seen = new java.util.HashSet<>();
            while (System.currentTimeMillis() < deadline) {
                long now = System.currentTimeMillis();
                if (now >= nextSend) {
                    // 每秒重播一次，UDP 丢包也能补上
                    for (java.net.InetAddress a : targets) {
                        try {
                            socket.send(new DatagramPacket(data, data.length, a, DISCOVERY_PORT));
                        } catch (Throwable ignore) { }
                    }
                    nextSend = now + 1000;
                }
                try {
                    DatagramPacket reply = new DatagramPacket(buf, buf.length);
                    socket.receive(reply);
                    String json = new String(reply.getData(), 0, reply.getLength(), StandardCharsets.UTF_8);
                    if (!json.contains("\"p\":")) continue;
                    String ip = reply.getAddress().getHostAddress();
                    if (ip.startsWith("127.") || ip.startsWith("169.254.")) continue;
                    if (isSelf(ctx, ip)) continue;
                    int p = HTTP_PORT;
                    java.util.regex.Matcher m = java.util.regex.Pattern
                            .compile("\"p\"\\s*:\\s*(\\d+)").matcher(json);
                    if (m.find()) { try { p = Integer.parseInt(m.group(1)); } catch (Exception ignored) { } }
                    java.util.regex.Matcher nm = java.util.regex.Pattern
                            .compile("\"n\"\\s*:\\s*\"([^\"]*)\"").matcher(json);
                    String name = nm.find() ? nm.group(1) : ip;
                    String key = ip + ":" + p;
                    if (seen.add(key)) result.add(name + "|" + key);
                } catch (SocketTimeoutException ignored) {
                    // 继续等
                }
            }
        } catch (Throwable ignore) {
        } finally {
            if (socket != null) socket.close();
            if (ml != null) {
                try { ml.release(); } catch (Throwable ignore) { }
            }
        }
        return result;
    }

    /** 上次扫描到的设备 IP（存于 pocketdesk 偏好，格式「名称|ip:port」每行一条）。 */
    private static java.util.List<String> knownDeviceIps(Context ctx) {
        java.util.List<String> out = new java.util.ArrayList<>();
        try {
            String raw = ctx.getSharedPreferences("pocketdesk", Context.MODE_PRIVATE)
                    .getString("transfer_devices", "");
            if (raw == null || raw.isEmpty()) return out;
            for (String line : raw.split("\\n")) {
                int sep = line.lastIndexOf('|');
                if (sep < 0) continue;
                String key = line.substring(sep + 1).trim();
                int colon = key.lastIndexOf(':');
                String ip = colon > 0 ? key.substring(0, colon) : key;
                if (!ip.isEmpty() && !out.contains(ip)) out.add(ip);
            }
        } catch (Throwable ignore) { }
        return out;
    }

    private static boolean isSelf(Context ctx, String ip) {
        try {
            java.util.Enumeration<java.net.NetworkInterface> ens =
                    java.net.NetworkInterface.getNetworkInterfaces();
            while (ens.hasMoreElements()) {
                java.util.Enumeration<java.net.InetAddress> addrs = ens.nextElement().getInetAddresses();
                while (addrs.hasMoreElements()) {
                    if (ip.equals(addrs.nextElement().getHostAddress())) return true;
                }
            }
        } catch (Throwable ignore) { }
        return false;
    }
}
