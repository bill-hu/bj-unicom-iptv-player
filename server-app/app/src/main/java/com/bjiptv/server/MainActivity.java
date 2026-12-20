package com.bjiptv.server;

import com.bjiptv.server.BuildConfig;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;

public class MainActivity extends Activity {

    public static final String PREFS = "server_prefs";
    public static final String KEY_IFACE = "iface";
    public static final String KEY_PORT = "port";
    public static final String KEY_BOOT_START = "boot_start";
    public static final String KEY_BOOT_DELAY = "boot_delay";

    private SharedPreferences prefs;
    private EditText ifaceEdit, portEdit, delayEdit;
    private CheckBox bootBox;
    private TextView statusText, ipText, logText;
    private Button startBtn, stopBtn;
    private final Handler handler = new Handler();
    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            refreshStatus();
            handler.postDelayed(this, 1200);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        buildUI();
        loadSettings();
        refreshStatus();
        handler.post(ticker);
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(ticker);
        super.onDestroy();
    }

    private void buildUI() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.parseColor("#14171c"));
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(24), dp(20), dp(24), dp(24));
        scroll.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(scroll);

        TextView title = new TextView(this);
        title.setText("北京联通 IPTV · 服务端");
        title.setTextColor(Color.WHITE);
        title.setTextSize(30);
        title.setPadding(0, 0, 0, dp(4));
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("组播 → HTTP 点播，供同一网络的设备访问");
        sub.setTextColor(Color.parseColor("#8b94a3"));
        sub.setTextSize(18);
        root.addView(sub);

        TextView ver = new TextView(this);
        ver.setText("版本：" + BuildConfig.GIT_VERSION);
        ver.setTextColor(Color.parseColor("#8bc34a"));
        ver.setTextSize(15);
        root.addView(ver);

        statusText = new TextView(this);
        statusText.setTextSize(26);
        statusText.setPadding(0, dp(14), 0, dp(2));
        root.addView(statusText);

        ipText = new TextView(this);
        ipText.setTextColor(Color.parseColor("#9aa0ab"));
        ipText.setTextSize(18);
        root.addView(ipText);

        root.addView(rowLabel("接收组播的网卡名（盒子通常是 eth0）"));
        ifaceEdit = edit("eth0");
        root.addView(ifaceEdit);

        root.addView(rowLabel("HTTP 端口"));
        portEdit = edit("8088");
        root.addView(portEdit);

        bootBox = new CheckBox(this);
        bootBox.setText("开机自动启动服务端（缺省开）");
        bootBox.setTextColor(Color.WHITE);
        bootBox.setTextSize(22);
        bootBox.setPadding(0, dp(10), 0, 0);
        root.addView(bootBox);

        root.addView(rowLabel("开机延时秒数（避开运营商播控认证，缺省 10）"));
        delayEdit = edit("5");
        root.addView(delayEdit);

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        root.addView(buttons, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        startBtn = button("启动服务");
        stopBtn = button("停止服务");
        Button saveBtn = button("保存设置");
        Button detectBtn = button("检测网卡");
        for (Button b : new Button[]{startBtn, stopBtn, saveBtn, detectBtn}) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMargins(0, dp(10), dp(8), 0);
            buttons.addView(b, lp);
        }

        startBtn.setOnClickListener(v -> {
            saveSettings();
            Intent i = new Intent(this, ServerService.class);
            i.setAction(ServerService.ACTION_START);
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
            else startService(i);
            Toast.makeText(this, "正在启动服务…", Toast.LENGTH_SHORT).show();
            handler.postDelayed(this::refreshStatus, 1500);
        });

        stopBtn.setOnClickListener(v -> {
            Intent i = new Intent(this, ServerService.class);
            i.setAction(ServerService.ACTION_STOP);
            startService(i);
            Toast.makeText(this, "已停止", Toast.LENGTH_SHORT).show();
            handler.postDelayed(this::refreshStatus, 800);
        });

        saveBtn.setOnClickListener(v -> {
            saveSettings();
            Toast.makeText(this, "设置已保存（网卡/端口需重启服务生效）", Toast.LENGTH_SHORT).show();
        });

        detectBtn.setOnClickListener(v -> showNetworks());

        TextView logLabel = rowLabel("运行日志");
        logLabel.setPadding(0, dp(16), 0, 0);
        root.addView(logLabel);

        logText = new TextView(this);
        logText.setTextColor(Color.parseColor("#b9c0cc"));
        logText.setTextSize(15);
        logText.setTypeface(Typeface.MONOSPACE);
        logText.setBackgroundColor(Color.parseColor("#0c0e12"));
        logText.setPadding(dp(10), dp(10), dp(10), dp(10));
        logText.setMinHeight(dp(120));
        root.addView(logText);
    }

    private TextView rowLabel(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(Color.parseColor("#c8cdd6"));
        t.setTextSize(19);
        t.setPadding(0, dp(12), 0, dp(2));
        return t;
    }

    private EditText edit(String hint) {
        EditText e = new EditText(this);
        e.setTextColor(Color.WHITE);
        e.setHintTextColor(Color.parseColor("#8b94a3"));
        e.setTextSize(20);
        e.setSingleLine(true);
        // 系统默认 edit_text 背景是浅色，配白字会完全看不清；改成深色底+描边
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(Color.parseColor("#262b33"));
        gd.setCornerRadius(dp(4));
        gd.setStroke(dp(1), Color.parseColor("#4a5260"));
        e.setBackground(gd);
        e.setPadding(dp(12), dp(10), dp(12), dp(10));
        return e;
    }

    private Button button(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(18);
        return b;
    }

    private void loadSettings() {
        ifaceEdit.setText(prefs.getString(KEY_IFACE, "eth0"));
        portEdit.setText(String.valueOf(prefs.getInt(KEY_PORT, 8088)));
        bootBox.setChecked(prefs.getBoolean(KEY_BOOT_START, true));
        delayEdit.setText(String.valueOf(prefs.getInt(KEY_BOOT_DELAY, 10)));
    }

    private void saveSettings() {
        int port = parseInt(portEdit.getText().toString(), 8088);
        int delay = parseInt(delayEdit.getText().toString(), 5);
        if (port < 1 || port > 65535) port = 8088;
        if (delay < 0) delay = 0;
        prefs.edit()
                .putString(KEY_IFACE, ifaceEdit.getText().toString().trim())
                .putInt(KEY_PORT, port)
                .putBoolean(KEY_BOOT_START, bootBox.isChecked())
                .putInt(KEY_BOOT_DELAY, delay)
                .apply();
    }

    private static int parseInt(String s, int fallback) {
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return fallback; }
    }

    private void refreshStatus() {
        boolean run = ServerService.isRunning();
        statusText.setText(run ? "● 服务运行中" : "○ 服务已停止");
        statusText.setTextColor(run ? Color.parseColor("#4ade80") : Color.parseColor("#f87171"));
        int port = prefs.getInt(KEY_PORT, 8088);
        ipText.setText("访问地址：" + join(localIPs(), "   ") + ":" + port);

        String log = ServerService.getLog();
        if (!run && !ServerService.getLastError().isEmpty()) {
            log = log + "\n" + ServerService.getLastError();
        }
        if (log.length() > 3000) log = log.substring(log.length() - 3000);
        logText.setText(log);
    }

    private void showNetworks() {
        List<String> names = localIfaces();
        String[] arr = names.toArray(new String[0]);
        new android.app.AlertDialog.Builder(this)
                .setTitle("选择接收组播的网卡")
                .setItems(arr, (d, which) -> ifaceEdit.setText(arr[which].split(" ")[0]))
                .setNegativeButton("取消", null)
                .show();
    }

    private static List<String> localIfaces() {
        List<String> res = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> nis = NetworkInterface.getNetworkInterfaces();
            while (nis.hasMoreElements()) {
                NetworkInterface ni = nis.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                List<String> ips = new ArrayList<>();
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (a instanceof Inet4Address) ips.add(a.getHostAddress());
                }
                res.add(ni.getName() + " " + join(ips, ","));
            }
        } catch (Exception ignored) { }
        if (res.isEmpty()) res.add("eth0 (未检测到，手动输入)");
        return res;
    }

    private static List<String> localIPs() {
        List<String> res = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> nis = NetworkInterface.getNetworkInterfaces();
            while (nis.hasMoreElements()) {
                NetworkInterface ni = nis.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (a instanceof Inet4Address) res.add(a.getHostAddress());
                }
            }
        } catch (Exception ignored) { }
        return res;
    }

    private static String join(List<String> list, String sep) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append(sep);
            sb.append(list.get(i));
        }
        return sb.toString();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
