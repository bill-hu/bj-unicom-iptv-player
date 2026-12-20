package com.bjiptv.app;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.SystemClock;

/**
 * 开机自启：收到 BOOT_COMPLETED 后不立即拉起，而是用 AlarmManager 延时一段时间，
 * 避开盒子上电后运营商播控认证阶段——拉起过早可能导致盒子重启。
 */
public class BootReceiver extends BroadcastReceiver {
    public static final String ACTION_DELAYED_START = "com.bjiptv.app.DELAYED_START";
    private static final int REQ = 1001;
    private static final int DEFAULT_DELAY_SEC = 10;

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        boolean boot = Intent.ACTION_BOOT_COMPLETED.equals(action)
                || "android.intent.action.QUICKBOOT_POWERON".equals(action);
        if (!boot && !ACTION_DELAYED_START.equals(action)) return;

        SharedPreferences prefs = context.getSharedPreferences("bjiptv", Context.MODE_PRIVATE);
        if (!prefs.getBoolean("boot_play", false)) return;

        if (ACTION_DELAYED_START.equals(action)) {
            // 延时到点，真正拉起主界面（MainActivity 会按上次频道自动播放）
            Intent i = new Intent(context, MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            i.putExtra("autostart", true);
            context.startActivity(i);
            return;
        }

        // 开机广播：设一个延时闹钟，避开播控认证窗口
        int delaySec = prefs.getInt("boot_delay", DEFAULT_DELAY_SEC);
        if (delaySec < 5) delaySec = 5;

        Intent i = new Intent(ACTION_DELAYED_START);
        i.setPackage(context.getPackageName());
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent pi = PendingIntent.getBroadcast(context, REQ, i, flags);
        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (am != null) {
            // 用相对开机时间，不受系统时间校正影响
            am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    SystemClock.elapsedRealtime() + delaySec * 1000L, pi);
        }
    }
}
