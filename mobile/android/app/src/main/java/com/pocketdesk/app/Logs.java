package com.pocketdesk.app;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.os.Build;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 应用运行日志（崩溃 / 报错 / 关键流程），落盘在 应用外部私有目录/logs/：
 * /sdcard/Android/data/com.pocketdesk.app/files/logs/
 *
 * 存储策略（用户无需关心选哪个文件）：
 * - 按天分段：pocketdesk-2026-12-09.log，跨天自动新建；
 * - 单文件满 512KB 滚动成 pocketdesk-2026-12-09-2.log，最多 10 个文件 / 4MB / 7 天；
 * - 导出时自动按时间顺序合并成一个 txt，直接走系统分享发出去。
 *
 * 为什么不用 Logcat：普通应用读不到别的进程日志，且清缓存/重启就没了；
 * 文件日志卸载前一直在，崩溃后也能拿到。
 */
public final class Logs {

    /** 崩溃日志的 tag，导出与「最近崩溃」统计都认它。 */
    public static final String CRASH = "CRASH";

    private static final long MAX_FILE_BYTES = 512 * 1024;          // 单文件上限
    private static final int MAX_FILES = 10;                         // 最多保留文件数
    private static final long MAX_TOTAL_BYTES = 4L * 1024 * 1024;    // 日志总量上限
    private static final long KEEP_DAYS = 7L * 24 * 3600 * 1000;     // 只保留最近 7 天
    private static final int MAX_EXPORT_FILES = 5;                   // 导出目录最多留 5 份

    private static final Object LOCK = new Object();
    private static File logDir;
    private static File exportDir;
    private static File currentFile;
    private static String currentDay = "";
    private static int currentSeq = 1;
    private static boolean handlerInstalled = false;

    private Logs() { }

    // ---------------- 初始化 ----------------

    /** 幂等：创建日志目录、清理过期日志、装全局崩溃处理器。请在 Application/Activity 最早期调用。 */
    public static void init(Context ctx) {
        if (ctx == null) return;
        Context app = ctx.getApplicationContext();
        synchronized (LOCK) {
            if (logDir == null) {
                File base = null;
                try { base = app.getExternalFilesDir(null); } catch (Throwable ignore) { }
                if (base == null) base = app.getFilesDir();
                logDir = new File(base, "logs");
                exportDir = new File(base, "export");
                if (!logDir.exists()) logDir.mkdirs();
                if (!exportDir.exists()) exportDir.mkdirs();
            }
        }
        prune();
        pruneExports();
        installCrashHandler(app);
    }

    /**
     * 全局未捕获异常：先落盘再交回系统（系统随后杀进程）。
     * 写日志失败绝不掩盖原始崩溃，任何异常都吞掉。
     */
    private static void installCrashHandler(final Context app) {
        if (handlerInstalled) return;
        handlerInstalled = true;
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            try {
                String stack = stackOf(e);
                write("E", CRASH, "线程 " + t.getName() + " 未捕获异常：" + e, stack);
                markPendingCrash(app, stack);
            } catch (Throwable ignore) {
                // 日志链路自身出错不能影响崩溃原流程
            }
            if (prev != null) {
                prev.uncaughtException(t, e);
            } else {
                android.os.Process.killProcess(android.os.Process.myPid());
                System.exit(10);
            }
        });
    }

    // ---------------- 写日志 ----------------

    public static void i(String tag, String msg) { write("I", tag, msg, null); }

    public static void w(String tag, String msg) { write("W", tag, msg, null); }

    public static void e(String tag, String msg) { write("E", tag, msg, null); }

    public static void e(String tag, String msg, Throwable tr) {
        write("E", tag, msg, tr == null ? null : stackOf(tr));
    }

    /** 真正的落盘：一行一条，附带缩进后的堆栈。同步写，崩溃时不会丢。 */
    private static void write(String level, String tag, String msg, String stack) {
        if (logDir == null) return;
        try {
            String day = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
            String time = new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(new Date());
            StringBuilder sb = new StringBuilder(128);
            sb.append(time).append(' ').append(level).append('/').append(tag)
                    .append(": ").append(msg == null ? "" : msg).append('\n');
            if (stack != null && !stack.isEmpty()) {
                // 完整堆栈保留，过长时截断尾部（前 40 帧足够定位）
                int lines = 0;
                for (String line : stack.split("\n")) {
                    if (line.isEmpty()) continue;
                    sb.append("    ").append(line).append('\n');
                    if (++lines >= 40) {
                        sb.append("    ...（堆栈已截断）\n");
                        break;
                    }
                }
            }
            byte[] bytes = sb.toString().getBytes("UTF-8");
            synchronized (LOCK) {
                File f = rollTo(day, bytes.length);
                FileOutputStream fos = new FileOutputStream(f, true);
                try {
                    fos.write(bytes);
                    fos.flush();
                } finally {
                    fos.close();
                }
            }
        } catch (Throwable ignore) {
            // 磁盘满 / 目录被删：日志失败不影响业务
        }
    }

    /** 选当前可写的日志文件：跨天或写满就滚动到下一个序号。 */
    private static File rollTo(String day, int extraBytes) {
        if (!day.equals(currentDay)) {
            currentDay = day;
            currentSeq = 1;
            currentFile = null;
        }
        if (currentFile != null && currentFile.length() + extraBytes <= MAX_FILE_BYTES) {
            return currentFile;
        }
        while (true) {
            String name = currentSeq == 1
                    ? "pocketdesk-" + day + ".log"
                    : "pocketdesk-" + day + "-" + currentSeq + ".log";
            File f = new File(logDir, name);
            if (!f.exists() || f.length() + extraBytes <= MAX_FILE_BYTES) {
                currentFile = f;
                return f;
            }
            currentSeq++;
        }
    }

    // ---------------- 崩溃标记（下次启动提示用） ----------------

    private static File pendingFlag() {
        return new File(logDir, "pending-crash.flag");
    }

    private static File lastCrashFile() {
        return new File(logDir, "last-crash.txt");
    }

    private static void markPendingCrash(Context app, String stack) {
        try {
            String head = System.currentTimeMillis() + "\nv" + versionName(app) + "\n";
            writeText(lastCrashFile(), head + stack);
            writeText(pendingFlag(), String.valueOf(System.currentTimeMillis()));
        } catch (Throwable ignore) { }
    }

    /** 上次是否为异常退出（读完即清标记，避免每次启动都弹）。 */
    public static boolean hasPendingCrash() {
        try {
            File f = pendingFlag();
            return f.exists() && f.length() > 0;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 取出上次崩溃的堆栈并清除「待提示」标记；没有则返回 null。 */
    public static String consumePendingCrash() {
        try {
            if (!hasPendingCrash()) return null;
            String text = readText(lastCrashFile());
            pendingFlag().delete();
            // 前两行是时间戳与版本号（给 lastCrashAt 用的），展示时去掉
            int nl1 = text.indexOf('\n');
            if (nl1 > 0) {
                int nl2 = text.indexOf('\n', nl1 + 1);
                if (nl2 > 0) text = text.substring(nl2 + 1);
            }
            return text;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 最近一次崩溃时间（毫秒），没有崩溃返回 0。 */
    public static long lastCrashAt() {
        try {
            File f = lastCrashFile();
            if (!f.exists()) return 0;
            String text = readText(f);
            int nl = text.indexOf('\n');
            String ts = nl > 0 ? text.substring(0, nl) : text;
            return Long.parseLong(ts.trim());
        } catch (Throwable t) {
            return 0;
        }
    }

    // ---------------- 统计 / 清理 ----------------

    private static List<File> logFiles() {
        List<File> out = new ArrayList<>();
        File[] all = logDir == null ? null : logDir.listFiles();
        if (all == null) return out;
        for (File f : all) {
            if (f != null && f.isFile() && f.getName().endsWith(".log")) out.add(f);
        }
        Collections.sort(out, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return a.getName().compareTo(b.getName());
            }
        });
        return out;
    }

    public static int fileCount() {
        synchronized (LOCK) {
            return logFiles().size();
        }
    }

    public static long totalBytes() {
        synchronized (LOCK) {
            long total = 0;
            for (File f : logFiles()) total += f.length();
            return total;
        }
    }

    /** 超过 7 天 / 10 个文件 / 4MB 时删最旧的，当前正在写的文件不删。 */
    public static void prune() {
        synchronized (LOCK) {
            List<File> files = logFiles();
            if (files.isEmpty()) return;
            long now = System.currentTimeMillis();
            long total = 0;
            for (File f : files) total += f.length();

            List<File> keep = new ArrayList<>();
            for (File f : files) {
                boolean tooOld = now - f.lastModified() > KEEP_DAYS;
                if (tooOld && (currentFile == null || !f.equals(currentFile))) {
                    total -= f.length();
                    f.delete();
                } else {
                    keep.add(f);
                }
            }
            // 仍超量：从最旧的开始删
            int idx = 0;
            while ((keep.size() > MAX_FILES || total > MAX_TOTAL_BYTES) && idx < keep.size()) {
                File f = keep.get(idx);
                if (currentFile != null && f.equals(currentFile)) {
                    idx++;
                    continue;
                }
                total -= f.length();
                f.delete();
                keep.remove(idx);
            }
        }
    }

    /** 清空全部日志（含崩溃标记），返回删除的字节数。 */
    public static long clearAll() {
        synchronized (LOCK) {
            long removed = 0;
            List<File> files = logFiles();
            for (File f : files) {
                removed += f.length();
                f.delete();
            }
            pendingFlag().delete();
            lastCrashFile().delete();
            currentFile = null;
            currentDay = "";
            currentSeq = 1;
            File[] exports = exportDir == null ? null : exportDir.listFiles();
            if (exports != null) {
                for (File f : exports) f.delete();
            }
            return removed;
        }
    }

    private static void pruneExports() {
        try {
            File[] all = exportDir == null ? null : exportDir.listFiles();
            if (all == null || all.length <= MAX_EXPORT_FILES) return;
            List<File> files = new ArrayList<>(Arrays.asList(all));
            Collections.sort(files, new Comparator<File>() {
                @Override
                public int compare(File a, File b) {
                    return Long.compare(a.lastModified(), b.lastModified());
                }
            });
            for (int i = 0; i < files.size() - MAX_EXPORT_FILES; i++) files.get(i).delete();
        } catch (Throwable ignore) { }
    }

    // ---------------- 导出（合并成一个 txt） ----------------

    /**
     * 把当前所有日志按时间顺序合并成一个 txt，返回文件。
     * 头部带版本 / 机型 / 系统信息，方便直接贴给开发者或 AI 分析。
     */
    public static File exportBundle(Context ctx) throws IOException {
        synchronized (LOCK) {
            List<File> files = logFiles();
            String ts = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
            File out = new File(exportDir, "PocketDesk-log-" + ts + ".txt");
            long total = 0;
            for (File f : files) total += f.length();

            BufferedWriter bw = new BufferedWriter(new OutputStreamWriter(
                    new FileOutputStream(out, false), "UTF-8"));
            try {
                bw.write("PocketDesk 运行日志\n");
                bw.write("导出时间：" + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA)
                        .format(new Date()) + "\n");
                bw.write("应用版本：" + versionName(ctx) + "（versionCode "
                        + versionCode(ctx) + "）\n");
                bw.write("机型：" + Build.MANUFACTURER + " " + Build.MODEL + "\n");
                bw.write("系统：Android " + Build.VERSION.RELEASE + "（API "
                        + Build.VERSION.SDK_INT + "）\n");
                bw.write("CPU：" + (Build.SUPPORTED_ABIS.length > 0 ? Build.SUPPORTED_ABIS[0] : "?")
                        + "\n");
                bw.write("日志文件：" + files.size() + " 个，合计 " + human(total)
                        + "（按天分段，单文件 512KB 滚动，保留最近 7 天）\n");
                bw.write("------------------------------------------------------------\n");

                if (files.isEmpty()) {
                    bw.write("（暂无日志记录）\n");
                }
                for (File f : files) {
                    bw.write("\n===== " + f.getName() + "（" + human(f.length()) + "）=====\n");
                    bw.write(readText(f));
                    bw.write("\n");
                }
            } finally {
                try { bw.flush(); } catch (Throwable ignore) { }
                try { bw.close(); } catch (Throwable ignore) { }
            }
            return out;
        }
    }

    // ---------------- 小工具 ----------------

    private static String versionName(Context ctx) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            return pi.versionName == null ? "?" : pi.versionName;
        } catch (Throwable t) {
            return "?";
        }
    }

    private static int versionCode(Context ctx) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            return pi.versionCode;
        } catch (Throwable t) {
            return 0;
        }
    }

    private static String stackOf(Throwable e) {
        try {
            StringWriter sw = new StringWriter();
            e.printStackTrace(new PrintWriter(sw));
            return sw.toString();
        } catch (Throwable t) {
            return String.valueOf(e);
        }
    }

    private static String readText(File f) {
        if (f == null || !f.exists() || f.length() == 0) return "";
        java.io.FileInputStream in = null;
        try {
            in = new java.io.FileInputStream(f);
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream(
                    (int) Math.min(f.length(), 1 << 20));
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return new String(bos.toByteArray(), "UTF-8");
        } catch (Throwable t) {
            return "";
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignore) { }
        }
    }

    private static void writeText(File f, String text) throws IOException {
        FileOutputStream fos = new FileOutputStream(f, false);
        try {
            fos.write(text.getBytes("UTF-8"));
            fos.flush();
        } finally {
            fos.close();
        }
    }

    public static String human(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024L * 1024) return String.format(Locale.CHINA, "%.1f KB", bytes / 1024.0);
        return String.format(Locale.CHINA, "%.1f MB", bytes / (1024.0 * 1024.0));
    }
}
