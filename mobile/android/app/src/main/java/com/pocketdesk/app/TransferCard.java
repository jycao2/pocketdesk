package com.pocketdesk.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

/**
 * 文件互传卡片：圆形头像 + 外圈环形进度。
 *
 * 收发两端用同一个壳子，传输过程中两边都一直挂着这张卡：
 * - 接收方：先「拒绝 / 接收」，点接收后原地变成进度，底部只剩「取消接收」；
 * - 发送方：先转圈等对方确认，底部是「取消发送」，确认后原地按已发字节涨环。
 * 结束后都变成「✓ / ✕ / 已取消 + 完成」。
 *
 * 传输中禁止点外面 / 返回键关窗（关掉会让人以为传输停了），只能点底部按钮。
 */
class TransferCard {

    interface Listener {
        void onAccept();

        void onReject();
    }

    private final Activity act;
    private final AlertDialog dlg;
    private final RingProgressView ring;
    private final TextView hint;
    private final TextView body;
    private final LinearLayout btns;
    private final Button secondary;
    private final Button primary;
    private Listener listener;
    private Runnable primaryAction;
    private Runnable secondaryAction;
    /** 还在「拒绝 / 接收」阶段。进入传输后置 false，否则底部按钮会被「已决定」挡住点不动。 */
    private boolean askActive;
    private boolean decided = false;
    private boolean locked = false;

    TransferCard(Activity act, String initial, String peerName, String hintText, boolean ask) {
        this.act = act;
        this.askActive = ask;

        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundResource(R.drawable.bg_card);
        int p = dp(20);
        box.setPadding(p, dp(22), p, dp(18));
        box.setGravity(Gravity.CENTER_HORIZONTAL);

        // 头像 + 外圈进度：外框固定 76dp，环显示/隐藏时卡片高度不跳
        FrameLayout avBox = new FrameLayout(act);
        int boxSize = dp(76);
        LinearLayout.LayoutParams ablp = new LinearLayout.LayoutParams(boxSize, boxSize);
        box.addView(avBox, ablp);

        ring = new RingProgressView(act);
        ring.setVisibility(View.GONE);
        avBox.addView(ring, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        TextView avatar = new TextView(act);
        avatar.setText(initial == null || initial.isEmpty() ? "?" : initial.substring(0, 1));
        avatar.setBackgroundResource(R.drawable.bg_avatar);
        avatar.setGravity(Gravity.CENTER);
        avatar.setTextColor(0xFF54D6FF);
        avatar.setTextSize(20);
        avatar.setTypeface(null, Typeface.BOLD);
        int av = dp(52);
        FrameLayout.LayoutParams alp = new FrameLayout.LayoutParams(av, av);
        alp.gravity = Gravity.CENTER;
        avBox.addView(avatar, alp);

        TextView who = new TextView(act);
        who.setText(peerName == null || peerName.isEmpty() ? "未知设备" : peerName);
        who.setTextColor(0xFFE9F0FF);
        who.setTextSize(15);
        who.setTypeface(null, Typeface.BOLD);
        who.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        wlp.topMargin = dp(10);
        box.addView(who, wlp);

        hint = new TextView(act);
        hint.setText(hintText == null ? "" : hintText);
        hint.setTextColor(0xFF8B9AB8);
        hint.setTextSize(12);
        hint.setGravity(Gravity.CENTER);
        box.addView(hint);

        body = new TextView(act);
        body.setTextColor(0xFFDCE7FF);
        body.setTextSize(14);
        body.setGravity(Gravity.CENTER);
        body.setLineSpacing(dp(4), 1f);
        body.setPadding(0, dp(14), 0, 0);
        box.addView(body, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        btns = new LinearLayout(act);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(20);
        btns.setLayoutParams(blp);
        secondary = new Button(act);
        secondary.setText("拒绝");
        secondary.setBackgroundResource(R.drawable.btn_secondary);
        secondary.setTextColor(0xFFFFFFFF);
        secondary.setLayoutParams(new LinearLayout.LayoutParams(0, dp(46), 1f));
        btns.addView(secondary);
        primary = new Button(act);
        primary.setText("接收");
        primary.setBackgroundResource(R.drawable.btn_primary);
        primary.setTextColor(0xFF07101E);
        primary.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams ylp = new LinearLayout.LayoutParams(0, dp(46), 1f);
        ylp.leftMargin = dp(12);
        primary.setLayoutParams(ylp);
        btns.addView(primary);
        box.addView(btns);

        if (!ask) {
            // 发送方：没有可选的「接收」，先只留底部一个按钮（文案由调用方给）
            btns.setVisibility(View.GONE);
            ring.setVisibility(View.VISIBLE);
        } else {
            secondaryAction = () -> {
                if (listener != null) listener.onReject();
            };
            primaryAction = () -> {
                if (listener != null) listener.onAccept();
            };
        }

        secondary.setOnClickListener(v -> {
            if (decided) return;
            decided = true;
            if (secondaryAction != null) secondaryAction.run();
            dismiss();
        });
        primary.setOnClickListener(v -> {
            // 确认接收只认一次；进入传输后底部是「取消」，不能再被这个判断挡住
            if (askActive) {
                if (decided) return;
                decided = true;
            }
            if (primaryAction != null) primaryAction.run();
        });

        dlg = new AlertDialog.Builder(act).setView(box).create();
        if (act instanceof MainActivity) {
            ((MainActivity) act).styleDialogWindow(dlg);
        }
    }

    void setListener(Listener l) {
        listener = l;
    }

    /** 关窗但没有做过选择时回调（返回键 / 点外面）：接收方据此回绝请求。 */
    void setCancelAction(Runnable r) {
        dlg.setOnCancelListener(d -> {
            if (!decided && r != null) r.run();
        });
    }

    /** 任何原因关闭后回调：用于清理进度监听。 */
    void setDismissAction(Runnable r) {
        dlg.setOnDismissListener(d -> {
            if (r != null) r.run();
        });
    }

    AlertDialog dialog() {
        return dlg;
    }

    void setBody(String text) {
        body.setText(text == null ? "" : text);
    }

    void setHint(String text) {
        hint.setText(text == null ? "" : text);
    }

    /**
     * 进入传输阶段：环转起来，底部只留一个按钮（取消发送 / 取消接收）。
     * 同时锁住返回键与点外面，避免误触把卡片关掉、看起来像传输中断。
     */
    void enterProgress(String bottomText, Runnable onCancel) {
        decided = true;
        askActive = false;
        ring.setVisibility(View.VISIBLE);
        ring.setRingColor(RingProgressView.COLOR_RUNNING);
        ring.setIndeterminate(true);
        setBottom(bottomText, onCancel);
        lock();
    }

    /** 发请求还没确认时：只要一个「取消发送」，环先转着表示在等。 */
    void enterWaiting(String bottomText, Runnable onCancel) {
        ring.setVisibility(View.VISIBLE);
        ring.setRingColor(RingProgressView.COLOR_RUNNING);
        ring.setIndeterminate(true);
        setBottom(bottomText, onCancel);
        lock();
    }

    /** 单按钮形态：secondary 隐藏，primary 显示 text 并执行 action。 */
    void setBottom(String text, Runnable action) {
        btns.setVisibility(View.VISIBLE);
        secondary.setVisibility(View.GONE);
        primary.setVisibility(View.VISIBLE);
        primary.setText(text == null ? "完成" : text);
        primaryAction = action;
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(46));
        primary.setLayoutParams(lp);
    }

    private void lock() {
        if (locked) return;
        locked = true;
        try { dlg.setCanceledOnTouchOutside(false); } catch (Throwable ignore) { }
        dlg.setOnKeyListener((d, keyCode, event) -> {
            // 传输中把返回键吃掉：只允许点底部的取消 / 完成
            return keyCode == KeyEvent.KEYCODE_BACK && event.getAction() == KeyEvent.ACTION_UP;
        });
    }

    /** 开始按字节走进度（total<=0 表示长度未知，保持转圈）。 */
    void beginTransfer(long total) {
        ring.setVisibility(View.VISIBLE);
        ring.setRingColor(RingProgressView.COLOR_RUNNING);
        if (total > 0) {
            ring.setIndeterminate(false);
            ring.setProgress(0f);
        } else {
            ring.setIndeterminate(true);
        }
    }

    /** 已传输 done 字节；total<=0 时只更新文字不画进度。 */
    void progress(long done, long total) {
        if (total > 0) {
            ring.setIndeterminate(false);
            ring.setProgress((float) done / (float) total);
            int pct = (int) Math.min(100, done * 100 / total);
            body.setText(pct + "% · " + humanSize(done) + " / " + humanSize(total));
        } else {
            body.setText(humanSize(done));
        }
    }

    void finishOk(String text) {
        ring.setVisibility(View.VISIBLE);
        ring.setIndeterminate(false);
        ring.setProgress(1f);
        ring.setRingColor(RingProgressView.COLOR_OK);
        hint.setText("✓ 传输完成");
        body.setText(text == null ? "" : text);
        showDoneButton();
    }

    void finishFail(String text) {
        ring.setVisibility(View.VISIBLE);
        ring.setIndeterminate(false);
        if (ring.getProgress() <= 0f) ring.setProgress(1f);
        ring.setRingColor(RingProgressView.COLOR_FAIL);
        hint.setText("✕ 传输失败");
        body.setText(text == null ? "" : text);
        showDoneButton();
    }

    /** 自己点了取消 / 对方取消：灰环 + 已取消，别用红色吓人。 */
    void finishCancel(String text) {
        ring.setVisibility(View.VISIBLE);
        ring.setIndeterminate(false);
        ring.setProgress(ring.getProgress() <= 0f ? 1f : ring.getProgress());
        ring.setRingColor(RingProgressView.COLOR_IDLE);
        hint.setText("已取消");
        body.setText(text == null ? "" : text);
        showDoneButton();
    }

    private void showDoneButton() {
        decided = true;
        askActive = false;
        btns.setVisibility(View.VISIBLE);
        secondary.setVisibility(View.GONE);
        primary.setVisibility(View.VISIBLE);
        primary.setText("完成");
        primary.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(46)));
        primaryAction = this::dismiss;
        // 传输已经结束，不再需要拦返回键
        locked = false;
        try { dlg.setCanceledOnTouchOutside(true); } catch (Throwable ignore) { }
        dlg.setOnKeyListener(null);
    }

    void show() {
        try {
            dlg.show();
        } catch (Throwable t) {
            // 页面已经销毁时不再弹，传输本身不受影响；但必须留痕，别静默失败
            Logs.e("Transfer", "互传卡片显示失败", t);
        }
    }

    boolean isShowing() {
        return dlg.isShowing();
    }

    void dismiss() {
        try {
            dlg.dismiss();
        } catch (Throwable ignore) {
        }
    }

    private int dp(int v) {
        return (int) (v * act.getResources().getDisplayMetrics().density + 0.5f);
    }

    private static String humanSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.CHINA, "%.1f KB", bytes / 1024.0);
        if (bytes < 1024L * 1024 * 1024) return String.format(Locale.CHINA, "%.1f MB", bytes / (1024.0 * 1024.0));
        return String.format(Locale.CHINA, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0));
    }
}
