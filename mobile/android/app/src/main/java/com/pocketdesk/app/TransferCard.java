package com.pocketdesk.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

/**
 * 文件互传卡片：圆形头像 + 外圈环形进度。
 *
 * 两个方向共用一个壳子：
 * - 接收方：先「拒绝 / 接收」，点接收后原地变成进度（不再关窗再开一个）；
 * - 发送方：先转圈等对方确认，确认后转成按字节走的进度。
 * 传输结束都变成「✓ / ✕ + 完成按钮」，不再用 toast 一闪而过。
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
    private boolean decided = false;

    TransferCard(Activity act, String initial, String peerName, String hintText, boolean ask) {
        this.act = act;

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
            btns.setVisibility(View.GONE);
            ring.setVisibility(View.VISIBLE);
        }

        secondary.setOnClickListener(v -> {
            if (decided) return;
            decided = true;
            if (listener != null) listener.onReject();
            dismiss();
        });
        primary.setOnClickListener(v -> {
            if (decided) return;
            // 先置位：之后关窗（返回键 / 点外面）就不会被当成拒绝
            decided = true;
            if (listener != null) listener.onAccept();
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

    /** 开始传输：环出现并转起来（total<=0 表示长度未知，先转圈）。 */
    void beginTransfer(long total) {
        ring.setVisibility(View.VISIBLE);
        ring.setRingColor(RingProgressView.COLOR_RUNNING);
        if (total > 0) {
            ring.setIndeterminate(false);
            ring.setProgress(0f);
        } else {
            ring.setIndeterminate(true);
        }
        btns.setVisibility(View.GONE);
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

    private void showDoneButton() {
        btns.setVisibility(View.VISIBLE);
        secondary.setVisibility(View.GONE);
        primary.setText("完成");
        primary.setOnClickListener(v -> dismiss());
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
