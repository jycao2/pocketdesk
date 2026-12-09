package com.pocketdesk.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.widget.Toast;

/**
 * 应用内更新的安装结果回调（PackageInstaller 会话方式）。
 * 系统在用户确认安装 / 取消 / 失败后回调这里，结果写进运行日志，方便排查
 * 「点了更新但安装没完成」这类问题。
 */
public class InstallResultReceiver extends BroadcastReceiver {

    static final String ACTION = "com.pocketdesk.INSTALL_RESULT";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        try {
            int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -1);
            String message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
            boolean ok = status == PackageInstaller.STATUS_SUCCESS;

            // STATUS_PENDING_USER_ACTION：系统要求由发起方拉起「安装确认」界面，
            // 不处理的话用户永远看不到安装弹窗（MIUI 上表现就是「下载完没反应」）。
            if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
                Logs.i("Update", "安装需要用户确认，拉起系统确认界面");
                MainActivity.launchInstallConfirm(context, confirm);
                return;
            }

            Logs.i("Update", "安装结果 status=" + status + " ok=" + ok
                    + (message == null ? "" : " msg=" + message));
            if (status < 0) {
                android.os.Bundle b = intent.getExtras();
                Logs.w("Update", "安装结果缺少状态字段，extras="
                        + (b == null ? "null" : b.keySet().toString())
                        + " action=" + intent.getAction());
            }
            if (!ok) {
                // 用户取消不算异常，不打扰
                if (status != PackageInstaller.STATUS_FAILURE_ABORTED) {
                    Toast.makeText(context,
                            "安装未完成" + (message == null ? "" : "：" + message),
                            Toast.LENGTH_LONG).show();
                }
            }
        } catch (Throwable t) {
            Logs.e("Update", "解析安装结果失败", t);
        }
    }
}
