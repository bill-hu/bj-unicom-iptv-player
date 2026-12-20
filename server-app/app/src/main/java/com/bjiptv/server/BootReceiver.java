package com.bjiptv.server;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

/** 开机延时拉起服务端，避开运营商播控认证阶段。 */
public class BootReceiver extends BroadcastReceiver {

    public static final String ACTION_START = "com.bjiptv.server.START";

    @Override
    public void onReceive(Context ctx, Intent intent) {
        String action = intent == null ? null : intent.getAction();
        if (action == null) return;

        SharedPreferences prefs = ctx.getSharedPreferences(MainActivity.PREFS, Context.MODE_PRIVATE);
        // 缺省开机自动启动服务端
        if (!prefs.getBoolean(MainActivity.KEY_BOOT_START, true)) return;

        int delay = prefs.getInt(MainActivity.KEY_BOOT_DELAY, 10);
        if (delay < 0) delay = 0;

        if (ACTION_START.equals(action)) {
            Intent si = new Intent(ctx, ServerService.class);
            si.setAction(ServerService.ACTION_START);
            if (Build.VERSION.SDK_INT >= 26) {
                ctx.startForegroundService(si);
            } else {
                ctx.startService(si);
            }
            return;
        }

        // BOOT_COMPLETED / QUICKBOOT_POWERON：用系统闹钟延时到点后再发启动广播
        long triggerAt = System.currentTimeMillis() + delay * 1000L;
        Intent fire = new Intent(ACTION_START).setPackage(ctx.getPackageName());
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent pi = PendingIntent.getBroadcast(ctx, 1001, fire, flags);
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am != null) {
            if (Build.VERSION.SDK_INT >= 23) {
                am.setExact(AlarmManager.RTC_WAKEUP, triggerAt, pi);
            } else {
                am.set(AlarmManager.RTC_WAKEUP, triggerAt, pi);
            }
        }
    }
}
