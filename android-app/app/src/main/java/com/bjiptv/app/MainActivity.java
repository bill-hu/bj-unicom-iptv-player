package com.bjiptv.app;

import com.bjiptv.app.BuildConfig;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.StateListDrawable;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.media3.ui.PlayerView;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** 主界面：频道列表 + 分组筛选 + 搜索 + ExoPlayer 播放 */
public class MainActivity extends Activity {
    private static final String PREFS = "bjiptv";
    private static final String KEY_SERVER = "server";
    private static final String KEY_SHOW_4K = "show_4k";
    private static final String KEY_LAST_ADDR = "last_addr";
    private static final String KEY_BOOT_PLAY = "boot_play";
    private static final String KEY_BOOT_DELAY = "boot_delay";
    private static final String KEY_OPEN_PLAY = "open_play";   // 进入程序（手动打开）自动播放上次频道
    private static final String KEY_SOFT_AUDIO = "soft_audio"; // 音频软解（手机无 MP2 硬解时开启）
    // 画面比例按画质档位分别保存（频道卡片上的画质标签）：aspect_标清 / aspect_1080i / aspect_1080p / aspect_4K / aspect_高清
    private static final String KEY_ASPECT_PREFIX = "aspect_";
    private static final String[] ASPECT_NAMES = {"自适应（跟随视频）", "4:3（标清）", "16:9（高清）", "拉伸铺满屏幕"};
    private static final String[] ASPECT_SHORT = {"自适应", "4:3", "16:9", "铺满"};
    private static final String DEFAULT_SERVER = "http://192.168.1.203:8088";
    private static final int BOOT_MAX_RETRY = 12;   // 开机时网络/服务器可能未就绪，重试 12 次 × 5 秒

    private SharedPreferences prefs;
    private String serverBase;
    private boolean show4K = true;      // 缺省显示 4K 频道
    private boolean bootPlay = false;   // 开机自启是否自动播放上次频道（缺省关）
    private boolean openPlay = false;   // 手动进入程序是否自动播放上次频道（缺省关）
    private boolean softAudio = false;  // 音频软解（缺省关：电视/盒子芯片有 MP2 硬解，保持硬解）
    private int aspectMode = ExoPlayerController.ASPECT_AUTO; // 画面比例（缺省自适应）
    private int bootDelay = 10;         // 开机后延时多少秒拉起（缺省 10 秒），避开播控认证
    private boolean autoPlayPending;    // 本次启动是否等待自动播放（开机自启 或 手动进入）
    private int bootRetry;
    private Channel lastChannel;        // 上次退出前播放的频道，用于进入程序时定位选中项/自动播放

    private ApiClient api;
    private List<Channel> allChannels = new ArrayList<>();
    private List<Channel> shownChannels = new ArrayList<>();
    private String currentGroup = "全部";

    // UI
    private LinearLayout listView;       // 列表页
    private FrameLayout playerView;      // 播放页
    private GridView channelGrid;
    private ChannelAdapter gridAdapter;
    private EditText searchBox;
    private Spinner groupSpinner;
    private TextView statusText;
    private ProgressBar loading;

    // 播放器（ExoPlayer 内核）
    private ExoPlayerController exoController;
    private PlayerView exoView;
    private Channel playingChannel;
    private TextView playerTitle;
    private Button backBtn;
    private Button aspectBtn;           // 播放画面上的「比例」按钮，点画面唤出
    private boolean releasedOnPause;    // 切后台时是否因播放中而释放了播放器（回来需整段重播）

    // 遥控器数字选台
    private TextView digitalBadge;                       // 屏幕上的频道号大字提示
    private final StringBuilder digitalBuf = new StringBuilder();
    private static final int DIGITAL_TIMEOUT = 1800;    // 无新按键后自动切台（毫秒）
    private boolean dialogOpen;                          // 设置对话框打开时不劫持数字键
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable hideOverlayRunnable = () -> hideOverlay();

    private void hideOverlay() {
        if (playerTitle != null) playerTitle.setVisibility(View.GONE);
        if (backBtn != null) backBtn.setVisibility(View.GONE);
        if (aspectBtn != null) aspectBtn.setVisibility(View.GONE);
    }
    private final Runnable commitDigitalRunnable = () -> commitDigital();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        serverBase = prefs.getString(KEY_SERVER, DEFAULT_SERVER);
        show4K = prefs.getBoolean(KEY_SHOW_4K, true);
        bootPlay = prefs.getBoolean(KEY_BOOT_PLAY, false);
        openPlay = prefs.getBoolean(KEY_OPEN_PLAY, false);
        softAudio = prefs.getBoolean(KEY_SOFT_AUDIO, false);
        // 比例不在这里读全局值：每次播放按该频道的画质档位单独读取（见 playChannel）
        bootDelay = prefs.getInt(KEY_BOOT_DELAY, 10);
        boolean autostart = getIntent().getBooleanExtra("autostart", false);
        // 自动播放：开机自启时看 bootPlay；手动进入程序时看 openPlay
        autoPlayPending = (autostart ? bootPlay : openPlay);
        api = new ApiClient();

        buildUI();
        loadChannels();
    }

    // ---------- UI 构建（纯代码，无 XML layout） ----------
    private void buildUI() {
        int pad = dp(16);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#0a0c10"));

        // ===== 列表页 =====
        listView = new LinearLayout(this);
        listView.setOrientation(LinearLayout.VERTICAL);
        listView.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 标题栏
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(pad, dp(12), pad, dp(12));
        TextView title = new TextView(this);
        title.setText("北京联通 IPTV");
        title.setTextColor(Color.WHITE);
        title.setTextSize(18);
        title.setTypeface(null, Typeface.BOLD);
        title.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        topBar.addView(title);
        Button settingsBtn = smallButton("设置");
        settingsBtn.setOnClickListener(v -> showServerDialog());
        topBar.addView(settingsBtn);
        listView.addView(topBar);

        // 状态
        statusText = new TextView(this);
        statusText.setTextColor(Color.parseColor("#9aa0ab"));
        statusText.setTextSize(12);
        statusText.setPadding(pad, 0, pad, dp(4));
        statusText.setVisibility(View.GONE);   // 正常情况下不显示「已加载 N 个频道 · http…」
        listView.addView(statusText);

        // 搜索 + 分组
        LinearLayout filterBar = new LinearLayout(this);
        filterBar.setOrientation(LinearLayout.HORIZONTAL);
        filterBar.setPadding(pad, dp(6), pad, dp(6));
        searchBox = new EditText(this);
        searchBox.setHint("搜索频道…");
        searchBox.setTextColor(Color.WHITE);
        searchBox.setHintTextColor(Color.parseColor("#6b7280"));
        searchBox.setSingleLine(true);
        searchBox.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        searchBox.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) { applyFilter(); }
            public void afterTextChanged(android.text.Editable s) {}
        });
        // 电视盒子：焦点优先给频道网格，避免遥控器误触搜索框弹出输入法
        if (getResources().getBoolean(R.bool.is_television)) {
            searchBox.setFocusable(false);
            searchBox.setClickable(false);
        }
        filterBar.addView(searchBox);

        groupSpinner = new Spinner(this);
        ArrayAdapter<String> spinnerAdapter = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_item, new ArrayList<>(Arrays.asList("全部")));
        spinnerAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        groupSpinner.setAdapter(spinnerAdapter);
        groupSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                currentGroup = (String) p.getItemAtPosition(pos);
                applyFilter();
            }
            public void onNothingSelected(AdapterView<?> p) {}
        });
        filterBar.addView(groupSpinner);
        listView.addView(filterBar);

        loading = new ProgressBar(this);
        loading.setIndeterminate(true);
        loading.setVisibility(View.GONE);
        listView.addView(loading);

        // 频道网格
        channelGrid = new GridView(this);
        // 盒子横屏 4 列：每列更宽，长频道名（如 CCTV12社会与法）可单行完整显示
        int cols = getResources().getBoolean(R.bool.is_television) ? 4 : 2;
        channelGrid.setNumColumns(cols);
        channelGrid.setVerticalSpacing(dp(8));
        channelGrid.setHorizontalSpacing(dp(8));
        channelGrid.setPadding(pad, dp(4), pad, dp(16));
        channelGrid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        channelGrid.setChoiceMode(GridView.CHOICE_MODE_SINGLE); // 遥控器选中项高亮
        gridAdapter = new ChannelAdapter(this, shownChannels);
        channelGrid.setAdapter(gridAdapter);
        channelGrid.setOnItemClickListener((p, v, pos, id) -> playChannel(shownChannels.get(pos)));
        channelGrid.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        listView.addView(channelGrid);

        // ===== 播放页 =====
        playerView = new FrameLayout(this);
        playerView.setBackgroundColor(Color.BLACK);
        // 播放页自己接焦点，避免列表隐藏后焦点自动落到返回/比例按钮导致误触
        playerView.setFocusable(true);
        playerView.setFocusableInTouchMode(true);
        playerView.setVisibility(View.GONE);
        exoView = new PlayerView(this);
        exoView.setBackgroundColor(Color.BLACK);
        playerView.addView(exoView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        exoController = new ExoPlayerController(this, exoView);
        exoController.setErrorListener(msg -> Toast.makeText(this, "播放失败：" + msg, Toast.LENGTH_SHORT).show());
        exoController.setAspectMode(aspectMode);

        // 播放页返回按钮（覆盖在视频上）
        backBtn = smallButton("← 列表");
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.setMargins(dp(12), dp(12), 0, 0);
        blp.gravity = Gravity.TOP | Gravity.START;
        backBtn.setLayoutParams(blp);
        backBtn.setOnClickListener(v -> stopAndBack());
        playerView.addView(backBtn);

        // 画面比例按钮（右上角）：点触屏/按钮弹选项；盒子电视用下键直接循环切
        aspectBtn = smallButton("比例");
        FrameLayout.LayoutParams alp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.setMargins(dp(12), dp(12), dp(12), 0);
        alp.gravity = Gravity.TOP | Gravity.END;
        aspectBtn.setLayoutParams(alp);
        aspectBtn.setVisibility(View.GONE);
        aspectBtn.setOnClickListener(v -> showAspectDialog());
        playerView.addView(aspectBtn);

        // 播放页标题
        playerTitle = new TextView(this);
        playerTitle.setId(R.id.player_title);
        playerTitle.setTextColor(Color.WHITE);
        playerTitle.setTextSize(14);
        playerTitle.setBackgroundColor(Color.parseColor("#aa000000"));
        playerTitle.setPadding(dp(10), dp(6), dp(10), dp(6));
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.setMargins(dp(90), dp(12), 0, 0);
        tlp.gravity = Gravity.TOP | Gravity.START;
        playerTitle.setLayoutParams(tlp);
        playerView.addView(playerTitle);

        // 点画面唤出标题/返回键/比例按钮（3 秒后自动隐藏）
        playerView.setOnTouchListener((v, ev) -> {
            if (ev.getAction() == android.view.MotionEvent.ACTION_DOWN && playerView.getVisibility() == View.VISIBLE) {
                showOverlay();
                enterImmersive(); // 触摸可能唤出系统栏，立刻压回去
            }
            return false; // 不拦截播放器自身的触摸控制
        });

        // 数字选台提示（叠在最上层，列表页/播放页都能看到）
        digitalBadge = new TextView(this);
        digitalBadge.setTextColor(Color.parseColor("#57a9ff"));
        digitalBadge.setTextSize(52);
        digitalBadge.setTypeface(null, Typeface.BOLD);
        digitalBadge.setBackgroundColor(Color.parseColor("#dd000000"));
        digitalBadge.setPadding(dp(28), dp(12), dp(28), dp(12));
        digitalBadge.setGravity(Gravity.CENTER);
        digitalBadge.setVisibility(View.GONE);
        FrameLayout.LayoutParams dbp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dbp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        dbp.topMargin = dp(56);
        digitalBadge.setLayoutParams(dbp);

        // 根容器
        FrameLayout rootFrame = new FrameLayout(this);
        rootFrame.addView(listView);
        rootFrame.addView(playerView);
        rootFrame.addView(digitalBadge);
        setContentView(rootFrame);
    }

    private Button smallButton(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(12);
        b.setTextColor(Color.WHITE);
        b.setBackgroundColor(Color.parseColor("#161a21"));
        b.setPadding(dp(12), dp(4), dp(12), dp(4));
        return b;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    /** 频道卡片背景：遥控器选中/聚焦时高亮 */
    private static StateListDrawable cardBackground() {
        StateListDrawable d = new StateListDrawable();
        d.addState(new int[]{android.R.attr.state_selected},
                new ColorDrawable(Color.parseColor("#33445f")));
        d.addState(new int[]{android.R.attr.state_focused},
                new ColorDrawable(Color.parseColor("#33445f")));
        d.addState(new int[]{}, new ColorDrawable(Color.parseColor("#161a21")));
        return d;
    }

    // ---------- 数据加载与筛选 ----------
    private void loadChannels() {
        statusText.setVisibility(View.GONE);
        loading.setVisibility(View.VISIBLE);
        api.fetchChannels(serverBase, new ApiClient.Callback() {
            @Override
            public void onSuccess(List<Channel> channels) {
                loading.setVisibility(View.GONE);
                allChannels = channels;
                setupGroups();
                applyFilter();

                // 找到上次退出前播放的频道（按组播地址匹配）
                String lastAddr = prefs.getString(KEY_LAST_ADDR, "");
                lastChannel = null;
                if (!lastAddr.isEmpty()) {
                    for (Channel c : allChannels) {
                        if (lastAddr.equals(c.addr)) { lastChannel = c; break; }
                    }
                }

                // 自动播放：开机自启(bootPlay) 或 手动进入(openPlay)，加载完成后播放上次频道
                if (autoPlayPending) {
                    autoPlayPending = false;
                    bootRetry = 0;
                    if (lastChannel != null) playChannel(lastChannel);
                    return;
                }

                // 不自动播放：把列表选中项/焦点定位到上次频道，遥控器直接进入即高亮它
                channelGrid.post(() -> {
                    if (lastChannel != null) {
                        int idx = indexInShown(lastChannel);
                        if (idx >= 0) channelGrid.setSelection(idx);
                    }
                    channelGrid.requestFocus();
                });
            }

            @Override
            public void onError(String msg) {
                loading.setVisibility(View.GONE);
                // 开机自启时网络/服务器可能还没就绪，静默重试，不要弹设置框打扰
                if (autoPlayPending && bootRetry < BOOT_MAX_RETRY) {
                    bootRetry++;
                    handler.postDelayed(() -> loadChannels(), 5000);
                    return;
                }
                autoPlayPending = false;
                statusText.setVisibility(View.VISIBLE);   // 仅在连接失败时显示错误原因
                statusText.setText("连接失败：" + msg);
                Toast.makeText(MainActivity.this, "连接失败：" + msg, Toast.LENGTH_LONG).show();
                showServerDialog();
            }
        });
    }

    private void setupGroups() {
        // 从 group-title 提取一级分类
        LinkedHashMap<String, Boolean> groups = new LinkedHashMap<>();
        groups.put("全部", true);
        for (Channel c : allChannels) {
            if (!show4K && c.is4K()) continue;   // 关闭 4K 时分组里也不再出现 4K
            if (c.group == null) continue;
            for (String g : c.group.split(";")) {
                String clean = g.replaceAll("^\\[[^]]*\\]", "").trim(); // 去掉 [高清]/[标清] 前缀
                if (!clean.isEmpty()) groups.put(clean, true);
            }
        }
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_item, new ArrayList<>(groups.keySet()));
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        groupSpinner.setAdapter(adapter);
        currentGroup = "全部";
    }

    private void applyFilter() {
        String kw = searchBox.getText().toString().trim().toLowerCase(Locale.ROOT);
        shownChannels.clear();
        for (Channel c : allChannels) {
            if (!show4K && c.is4K()) continue;   // 设置里关闭 4K 后列表不显示
            boolean groupOk = "全部".equals(currentGroup) ||
                    (c.group != null && c.group.contains(currentGroup));
            boolean kwOk = kw.isEmpty() || (c.name != null && c.name.toLowerCase(Locale.ROOT).contains(kw));
            if (groupOk && kwOk) shownChannels.add(c);
        }
        gridAdapter.notifyDataSetChanged();
    }

    // ---------- 播放 ----------
    private void playChannel(Channel c) {
        if (c == null) return;
        playingChannel = c;
        // 按该频道的画质档位读取比例：标清/1080i/1080p/4K/高清各自独立记忆
        aspectMode = prefs.getInt(KEY_ASPECT_PREFIX + c.qualityTag(), ExoPlayerController.ASPECT_AUTO);
        exoController.setAspectMode(aspectMode);
        // 记住最后观看的频道，供下次开机自启时自动恢复
        prefs.edit().putString(KEY_LAST_ADDR, c.addr).apply();
        listView.setVisibility(View.GONE);
        playerView.setVisibility(View.VISIBLE);
        playerView.requestFocus();
        enterImmersive();   // 隐藏系统状态栏（右上角时间）与导航栏

        playerTitle.setText(c.name);
        showOverlay();

        releasePlayer();

        // 走 /raw/ 端点：保留音频轨有声音
        // ExoPlayer 标准 MediaCodec 硬解路径，HDR 元数据交给系统
        String url = serverBase.replaceAll("/+$", "") + "/raw/" + c.addr;
        exoView.setVisibility(View.VISIBLE);
        exoController.play(url, softAudio);
    }

    private void stopAndBack() {
        // 左右键换台会更新 playingChannel，因此这里拿到的就是最后观看的频道
        Channel last = playingChannel;
        releasePlayer();
        exitImmersive();    // 恢复系统状态栏
        playerView.setVisibility(View.GONE);
        listView.setVisibility(View.VISIBLE);
        // 回到列表后把高亮/滚动位置定位到最后观看的频道
        channelGrid.post(() -> {
            channelGrid.requestFocus();
            if (last == null) return;
            int idx = indexInShown(last);
            if (idx >= 0) channelGrid.setSelection(idx);
        });
    }

    /** 在当前筛选列表中定位频道：先按对象引用，再按组播地址/频道号兜底 */
    private int indexInShown(Channel c) {
        for (int i = 0; i < shownChannels.size(); i++) {
            if (shownChannels.get(i) == c) return i;
        }
        for (int i = 0; i < shownChannels.size(); i++) {
            Channel x = shownChannels.get(i);
            if (c.addr != null && c.addr.equals(x.addr)) return i;
        }
        if (c.number > 0) {
            for (int i = 0; i < shownChannels.size(); i++) {
                if (shownChannels.get(i).number == c.number) return i;
            }
        }
        return -1;
    }

    /** 播放时进入沉浸模式：隐藏状态栏（含右上角时间）和导航栏 */
    private void enterImmersive() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }

    /** 返回列表时恢复状态栏 */
    private void exitImmersive() {
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
    }

    private void releasePlayer() {
        if (exoController != null) exoController.release();
    }

    /** 显示标题、返回键和比例按钮，3 秒后自动隐藏；点画面可再次唤出 */
    private void showOverlay() {
        if (playerTitle != null) playerTitle.setVisibility(View.VISIBLE);
        if (backBtn != null) backBtn.setVisibility(View.VISIBLE);
        if (aspectBtn != null) {
            int idx = aspectMode >= 0 && aspectMode < ASPECT_SHORT.length ? aspectMode : 0;
            aspectBtn.setText("比例:" + ASPECT_SHORT[idx]);
            aspectBtn.setVisibility(View.VISIBLE);
        }
        handler.removeCallbacks(hideOverlayRunnable);
        handler.postDelayed(hideOverlayRunnable, 3000);
    }

    /** 播放画面上点「比例」按钮：直接弹出选项，选完即时生效并记住 */
    private void showAspectDialog() {
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("画面比例")
                .setSingleChoiceItems(ASPECT_NAMES, aspectMode, (d, which) -> {
                    setAspectMode(which);
                    d.dismiss();
                })
                .setNegativeButton("取消", null)
                .create();
        dialog.setOnDismissListener(d -> dialogOpen = false);
        dialogOpen = true;
        dialog.show();
    }

    private void setAspectMode(int mode) {
        if (mode < 0 || mode >= ASPECT_NAMES.length) return;
        aspectMode = mode;
        // 存到当前频道的画质档位下，下次同类频道沿用
        String tag = playingChannel != null ? playingChannel.qualityTag() : "高清";
        prefs.edit().putInt(KEY_ASPECT_PREFIX + tag, aspectMode).apply();
        exoController.setAspectMode(aspectMode);
        showOverlay();  // 选完继续显示按钮，便于确认/再调
    }

    /** 下键循环切换比例：自适应→4:3→16:9→铺满→…，并短暂提示当前档位 */
    private void cycleAspect() {
        int next = (aspectMode + 1) % ASPECT_NAMES.length;
        setAspectMode(next);
        int idx = aspectMode;
        Toast.makeText(this, "画面比例：" + ASPECT_NAMES[idx], Toast.LENGTH_SHORT).show();
    }

    // ---------- 设置服务器 ----------
    private void showServerDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(16), dp(20), dp(8));
        // 版本信息（Git commit + 编译时间），便于确认电视上装的是哪一版 APK
        TextView verText = new TextView(this);
        verText.setText("版本：" + BuildConfig.GIT_VERSION);
        verText.setTextColor(Color.parseColor("#8bc34a"));
        verText.setTextSize(12);
        verText.setPadding(0, 0, 0, dp(6));
        box.addView(verText);
        TextView label = new TextView(this);
        label.setText("服务器地址（PC 上 IPTV 服务的地址）");
        label.setTextColor(Color.WHITE);
        label.setTextSize(14);
        box.addView(label);
        EditText input = new EditText(this);
        input.setText(serverBase);
        input.setSingleLine(true);
        input.setTextColor(Color.WHITE);
        box.addView(input);

        CheckBox cb4k = new CheckBox(this);
        cb4k.setText("显示 4K 频道");
        cb4k.setTextColor(Color.WHITE);
        cb4k.setChecked(show4K);
        box.addView(cb4k);

        CheckBox cbBoot = new CheckBox(this);
        cbBoot.setText("开机自动播放上次频道（开机自启时）");
        cbBoot.setTextColor(Color.WHITE);
        cbBoot.setChecked(bootPlay);
        box.addView(cbBoot);

        CheckBox cbOpen = new CheckBox(this);
        cbOpen.setText("进入程序自动播放上次频道（手动打开时）");
        cbOpen.setTextColor(Color.WHITE);
        cbOpen.setChecked(openPlay);
        box.addView(cbOpen);

        CheckBox cbSoftAudio = new CheckBox(this);
        cbSoftAudio.setText("音频软解（手机无声音时勾选；电视/盒子不需勾选）");
        cbSoftAudio.setTextColor(Color.WHITE);
        cbSoftAudio.setChecked(softAudio);
        box.addView(cbSoftAudio);

        TextView delayLabel = new TextView(this);
        delayLabel.setText("开机延时秒数（缺省 10，避开运营商播控认证）");
        delayLabel.setTextColor(Color.parseColor("#9aa0ab"));
        delayLabel.setTextSize(12);
        delayLabel.setPadding(0, dp(8), 0, 0);
        box.addView(delayLabel);
        EditText delayInput = new EditText(this);
        delayInput.setText(String.valueOf(bootDelay));
        delayInput.setSingleLine(true);
        delayInput.setTextColor(Color.WHITE);
        delayInput.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        box.addView(delayInput);

        // 设置项较多，包一层 ScrollView，避免小屏/横屏下比例等选项被挤出可视区域
        ScrollView scroll = new ScrollView(this);
        scroll.addView(box);

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("设置")
                .setView(scroll)
                .setPositiveButton("保存并重新加载", (d, w) -> {
                    String v = input.getText().toString().trim().replaceAll("/+$", "");
                    if (!v.startsWith("http://") && !v.startsWith("https://")) v = "http://" + v;
                    serverBase = v;
                    show4K = cb4k.isChecked();
                    bootPlay = cbBoot.isChecked();
                    openPlay = cbOpen.isChecked();
                    softAudio = cbSoftAudio.isChecked();
                    try {
                        bootDelay = Integer.parseInt(delayInput.getText().toString().trim());
                    } catch (NumberFormatException ignored) {
                        bootDelay = 10;
                    }
                    if (bootDelay < 5) bootDelay = 5;
                    if (bootDelay > 600) bootDelay = 600;
                    prefs.edit().putString(KEY_SERVER, v)
                            .putBoolean(KEY_SHOW_4K, show4K)
                            .putBoolean(KEY_BOOT_PLAY, bootPlay)
                            .putBoolean(KEY_OPEN_PLAY, openPlay)
                            .putBoolean(KEY_SOFT_AUDIO, softAudio)
                            .putInt(KEY_BOOT_DELAY, bootDelay).apply();
                    // 软解开关即时生效：若正在播放则按新设置重播当前频道
                    if (playerView.getVisibility() == View.VISIBLE && playingChannel != null) {
                        playChannel(playingChannel);
                        return;
                    }
                    applyFilter();      // 立即生效，不必等网络结果
                    loadChannels();
                })
                .setNegativeButton("取消", null)
                .create();
        dialog.setOnDismissListener(d -> dialogOpen = false);
        dialogOpen = true;
        dialog.show();
    }

    // ---------- 遥控器支持 ----------
    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        if (event.getAction() != KeyEvent.ACTION_DOWN) return super.dispatchKeyEvent(event);

        boolean typing = dialogOpen || searchBox.isFocused();

        // 数字键 0-9：累积频道号，1.8 秒无输入自动切台
        if (!typing && code >= KeyEvent.KEYCODE_0 && code <= KeyEvent.KEYCODE_9) {
            if (digitalBuf.length() >= 4) digitalBuf.setLength(0); // 频道号最多 3 位，超过重新输入
            digitalBuf.append(code - KeyEvent.KEYCODE_0);
            digitalBadge.setText(digitalBuf.toString());
            digitalBadge.setVisibility(View.VISIBLE);
            handler.removeCallbacks(commitDigitalRunnable);
            handler.postDelayed(commitDigitalRunnable, DIGITAL_TIMEOUT);
            return true;
        }

        // OK/确认键：正在输频道号则立即切台；否则交给系统（GridView 点击、按钮）
        if (!typing && (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER)) {
            if (digitalBuf.length() > 0) {
                handler.removeCallbacks(commitDigitalRunnable);
                commitDigital();
                return true;
            }
        }

        // 删除键：退一位
        if (!typing && (code == KeyEvent.KEYCODE_DEL || code == KeyEvent.KEYCODE_CLEAR)) {
            if (digitalBuf.length() > 0) {
                handler.removeCallbacks(commitDigitalRunnable);
                digitalBuf.deleteCharAt(digitalBuf.length() - 1);
                if (digitalBuf.length() > 0) {
                    digitalBadge.setText(digitalBuf.toString());
                    handler.postDelayed(commitDigitalRunnable, DIGITAL_TIMEOUT);
                } else {
                    digitalBadge.setVisibility(View.GONE);
                }
                return true;
            }
        }

        // 返回键：先取消正在输入的频道号；播放页则退回列表
        if (code == KeyEvent.KEYCODE_BACK) {
            if (digitalBuf.length() > 0) {
                handler.removeCallbacks(commitDigitalRunnable);
                digitalBuf.setLength(0);
                digitalBadge.setVisibility(View.GONE);
                return true;
            }
            if (!typing && playerView.getVisibility() == View.VISIBLE) {
                stopAndBack();
                return true;
            }
        }

        // 播放页下键：盒子/电视直接循环切换比例（自适应→4:3→16:9→铺满→…），无需聚焦按钮
        if (!typing && playerView.getVisibility() == View.VISIBLE && digitalBuf.length() == 0
                && code == KeyEvent.KEYCODE_DPAD_DOWN) {
            cycleAspect();
            return true;
        }

        // 播放页左右键：上一个 / 下一个频道（在当前筛选列表内循环）
        if (!typing && playerView.getVisibility() == View.VISIBLE && digitalBuf.length() == 0) {
            if (code == KeyEvent.KEYCODE_DPAD_LEFT) { stepChannel(-1); return true; }
            if (code == KeyEvent.KEYCODE_DPAD_RIGHT) { stepChannel(1); return true; }
        }
        return super.dispatchKeyEvent(event);
    }

    /** 数字选台：把缓冲的频道号切到对应频道 */
    private void commitDigital() {
        if (digitalBuf.length() == 0) return;
        int num;
        try {
            num = Integer.parseInt(digitalBuf.toString());
        } catch (NumberFormatException e) {
            digitalBuf.setLength(0);
            digitalBadge.setVisibility(View.GONE);
            return;
        }
        digitalBuf.setLength(0);
        digitalBadge.setVisibility(View.GONE);
        for (Channel c : allChannels) {
            if (c.number == num) {
                playChannel(c);
                return;
            }
        }
        Toast.makeText(this, "没有 " + num + " 号频道", Toast.LENGTH_SHORT).show();
    }

    /** 播放页左右键换台 */
    private void stepChannel(int delta) {
        if (playingChannel == null || shownChannels.isEmpty()) return;
        int idx = -1;
        for (int i = 0; i < shownChannels.size(); i++) {
            if (shownChannels.get(i) == playingChannel) { idx = i; break; }
        }
        if (idx < 0) return;
        int next = (idx + delta + shownChannels.size()) % shownChannels.size();
        playChannel(shownChannels.get(next));
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        releasePlayer();
    }

    // 横竖屏切换：Activity 不重建（configChanges）
    // ExoPlayer 的 PlayerView 内部会自行处理 surface 重建，无需额外处理
    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (playerView.getVisibility() == View.VISIBLE && playingChannel != null && exoController != null) {
            // 切后台（HOME / 别的应用）时 SurfaceView 的 surface 会被销毁。
            // 只 pause 不释放：回来后 4K HDR 走 opaque 直渲的解码器仍绑在旧 surface，
            // 表现为标题还在、画面全黑（解码线程仍在跑，但帧没往新 surface 送）。
            // 用户实测「按返回重进该频道」能恢复，所以这里在回来时做等价的整段重播。
            releasedOnPause = true;
            releasePlayer();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (releasedOnPause) {
            releasedOnPause = false;
            if (playerView.getVisibility() == View.VISIBLE && playingChannel != null) {
                // 等 surface 重建完成后再重播，避免新 player 绑到尚未就绪的 surface
                handler.post(() -> {
                    if (!isFinishing() && playerView.getVisibility() == View.VISIBLE && playingChannel != null) {
                        playChannel(playingChannel);
                    }
                });
                return;
            }
        }
        if (playerView.getVisibility() == View.VISIBLE && exoController != null) {
            exoController.resume();
        }
    }

    // ---------- 频道卡片适配器 ----------
    private static class ChannelAdapter extends BaseAdapter {
        private final Context ctx;
        private final List<Channel> data;
        private final boolean tv;

        ChannelAdapter(Context c, List<Channel> d) {
            ctx = c;
            data = d;
            tv = c.getResources().getBoolean(R.bool.is_television);
        }

        private int dp(int v) {
            return (int) (v * ctx.getResources().getDisplayMetrics().density);
        }

        @Override public int getCount() { return data.size(); }
        @Override public Object getItem(int i) { return data.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override
        public View getView(int pos, View convertView, ViewGroup parent) {
            LinearLayout card = (LinearLayout) convertView;
            ViewHolder h;
            if (card == null) {
                // 卡片改为左右布局：左边大字号频道名（单行），右边频道号+画质两行
                card = new LinearLayout(ctx);
                card.setOrientation(LinearLayout.HORIZONTAL);
                card.setBackground(cardBackground());
                card.setGravity(Gravity.CENTER_VERTICAL);   // 频道名在卡片内垂直居中，不再偏上
                card.setPadding(dp(8), dp(2), dp(3), dp(2));   // 右边距压小，号码更靠右

                TextView name = new TextView(ctx);
                name.setId(R.id.card_name);
                name.setTextColor(Color.WHITE);
                name.setTextSize(tv ? 30 : 20);
                name.setSingleLine(true);
                name.setEllipsize(android.text.TextUtils.TruncateAt.END);
                name.setGravity(Gravity.CENTER_VERTICAL);
                LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                nlp.setMargins(0, 0, dp(1), 0);   // 频道名贴近右侧号码，省略号后不留空白
                card.addView(name, nlp);

                LinearLayout metaBox = new LinearLayout(ctx);
                metaBox.setOrientation(LinearLayout.VERTICAL);
                metaBox.setGravity(Gravity.START);   // 号码左对齐，紧贴频道名，不留空隙

                TextView num = new TextView(ctx);
                num.setTextColor(Color.parseColor("#c8cdd6"));
                num.setTextSize(tv ? 22 : 17);      // 频道号加大
                num.setGravity(Gravity.START);
                num.setSingleLine(true);
                metaBox.addView(num);

                TextView qual = new TextView(ctx);
                qual.setId(R.id.card_meta);
                qual.setTextColor(Color.parseColor("#7f8794"));
                qual.setTextSize(tv ? 11 : 10);     // 画质标签缩小
                qual.setGravity(Gravity.START);
                qual.setSingleLine(true);
                LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                metaBox.addView(qual, qlp);

                // 右侧信息框：宽度贴合三位数号码本身（如 131），减少号码右侧空白
                card.addView(metaBox, new LinearLayout.LayoutParams(
                        dp(tv ? 42 : 38), ViewGroup.LayoutParams.WRAP_CONTENT));

                h = new ViewHolder(name, num, qual);
                card.setTag(h);
            } else {
                h = (ViewHolder) card.getTag();
            }
            Channel c = data.get(pos);
            String display = c.name.replaceAll("\\[[^]]*\\]", "").trim();
            h.name.setText(display);
            h.num.setText(c.number > 0 ? String.valueOf(c.number) : "");   // 频道号不带井号
            h.qual.setText(c.qualityTag());
            return card;
        }

        private static class ViewHolder {
            final TextView name, num, qual;
            ViewHolder(TextView n, TextView numView, TextView q) {
                name = n;
                num = numView;
                qual = q;
            }
        }
    }
}
