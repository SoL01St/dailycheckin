package io.github.sol01st.dailycheckin;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.TimePickerDialog;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.DragEvent;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 每日签到 —— 一屏概览 + 紧凑站点行。
 *
 * 首页：顶部「今日进度」卡（进度环 / 连续天数 / 今日到账 / 近 7 日柱图），
 *      下面是紧凑站点行（一屏放得下全部站点）与两个 App 入口。
 * 记录：按日期分组的签到日志。
 *
 * 状态持久化在 SQLite，重开 App 后仍显示当天真实状态。
 */
public class MainActivity extends Activity {
    /** 站点定义集中在这里，改站点只动这一处。 */
    static final String AF_HOST = "apifuli.com";
    static final String XC_HOST = "xingchiapi.com";
    static final String OM_HOST = "openminds.one";
    static final String OAI_HOST = "sub.omniai.cc";
    static final String JV_HOST = "jarvisai.to";
    static final String ARCA_HOST = "arcabox.org";
    static final String MZ_HOST = "mz.rqez.cn";

    private static final String AF_URL = "https://apifuli.com/checkin";
    private static final String XC_URL = "https://xingchiapi.com/dashboard";
    private static final String OM_URL = "https://openminds.one/login?redirect=%2Fdashboard";
    private static final String OAI_URL = "https://sub.omniai.cc/login?redirect=%2Fcustom%2Fdaily-checkin";
    private static final String JV_URL = "https://jarvisai.to/login?redirect=%2Fdashboard";
    private static final String ARCA_URL = "https://arcabox.org/login?redirect=%2Fdashboard";
    private static final String MZ_URL = "https://mz.rqez.cn/login?redirect=%2Fdashboard";

    private static final String TAOBAO_COIN_URI =
            "taobao://pages.m.taobao.com/wow/z/tmtjb/town/home?spm=a2141.1.iconsv5.2"
                    + "&miniappSourceChannel=homepage&scm=1007.home_icon.lingjb.d&hd_from=tbHome";
    private static final String WALLET_VIDEO_URI =
            "mipay://m.jr.mi.com/mp/activity/videoActivity?from=mipay_unloadoff_TVcard&_noDarkMode=true";

    /** {host, 显示名, 未登录时打开的登录地址} */
    static final String[][] SITE_META = {
            {AF_HOST, "ApiFuli", AF_URL},
            {XC_HOST, "星驰API", XC_URL},
            {OM_HOST, "OpenMinds", OM_URL},
            {OAI_HOST, "OmniAi", OAI_URL},
            {JV_HOST, "JarvisAI", JV_URL},
            {ARCA_HOST, "方舟Ai", ARCA_URL},
            {MZ_HOST, "明珠Ai", MZ_URL},
    };
    private static final String[] DEFAULT_SITE_ORDER = {
            AF_HOST, XC_HOST, OM_HOST, OAI_HOST, JV_HOST, ARCA_HOST, MZ_HOST
    };
    private static final String PREF_SITE_ORDER = "site_order";

    private Ui ui;
    private int tab = 0;

    private FrameLayout content;
    private TextView tabHomeText, tabLogText;
    private LinearLayout siteListContainer;
    private ScrollView homeScroll;

    private final Map<String, View> siteRows = new HashMap<>();
    private final Map<String, TextView> siteStatusViews = new HashMap<>();
    private boolean sortingSites = false;
    private boolean signingIn = false;
    private boolean logOnlyFailed = false;

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if (SigninService.ACTION_RESULT.equals(action)) {
                if (tab == 0) renderHome();
                else renderLog();
            } else if (SigninService.ACTION_DONE.equals(action)) {
                signingIn = false;
                if (tab == 0) renderHome();
                else renderLog();
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ui = new Ui(this);
        getSharedPreferences("signin", MODE_PRIVATE).edit()
                .putBoolean("auto_default_off_migrated", true).apply();
        build(false);
        showTab(0);
    }

    @Override
    protected void onResume() {
        super.onResume();
        Ui fresh = new Ui(this);
        boolean themeChanged = fresh.dark != ui.dark;
        ui = fresh;
        if (themeChanged) build(true);
        registerReceivers();
        requestNotificationPermission();
        new Thread(() -> { try { WorkScheduler.ensureScheduled(this); } catch (Throwable ignored) {} }).start();
        if (tab == 0) renderHome();
        else renderLog();
    }

    /** 首次进入请求通知权限：签到结果和登录失效都要靠通知送达。 */
    private void requestNotificationPermission() {
        if (Build.VERSION.SDK_INT < 33) return;
        if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED) return;
        SharedPreferences p = getSharedPreferences("signin", MODE_PRIVATE);
        if (p.getBoolean("notif_asked", false)) return;
        p.edit().putBoolean("notif_asked", true).apply();
        try {
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 10);
        } catch (Throwable ignored) {}
    }

    @Override
    protected void onPause() {
        super.onPause();
        try { unregisterReceiver(receiver); } catch (Throwable ignored) {}
    }

    private void registerReceivers() {
        IntentFilter f = new IntentFilter();
        f.addAction(SigninService.ACTION_RESULT);
        f.addAction(SigninService.ACTION_DONE);
        try { unregisterReceiver(receiver); } catch (Throwable ignored) {}
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(receiver, f, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(receiver, f);
        }
    }

    // ---------------- 骨架 ----------------

    private void build(boolean rebuildOnly) {
        getWindow().setStatusBarColor(ui.bg);
        getWindow().setNavigationBarColor(ui.bg);
        getWindow().getDecorView().setSystemUiVisibility(
                ui.dark ? 0 : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(ui.bg);

        content = new FrameLayout(this);
        root.addView(content, new LinearLayout.LayoutParams(-1, 0, 1f));

        LinearLayout tabBar = buildTabBar();
        root.addView(tabBar, new LinearLayout.LayoutParams(-1, -2));
        // edge-to-edge：底部 tab 栏要避开系统导航栏手势区
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int bottom;
            if (Build.VERSION.SDK_INT >= 30) {
                bottom = insets.getInsets(android.view.WindowInsets.Type.systemBars()).bottom;
            } else {
                bottom = insets.getSystemWindowInsetBottom();
            }
            tabBar.setPadding(ui.dp(8), ui.dp(6), ui.dp(8), ui.dp(6) + bottom);
            return insets;
        });
        setContentView(root);
    }

    private LinearLayout buildTabBar() {
        LinearLayout bar = ui.row();
        bar.setBackgroundColor(ui.dark ? ui.card : ui.card);
        bar.setPadding(ui.dp(8), ui.dp(6), ui.dp(8), ui.dp(6));

        LinearLayout home = tabItem("首页");
        tabHomeText = (TextView) home.getChildAt(0);
        home.setOnClickListener(v -> showTab(0));
        bar.addView(home, new LinearLayout.LayoutParams(0, -2, 1f));

        LinearLayout log = tabItem("记录");
        tabLogText = (TextView) log.getChildAt(0);
        log.setOnClickListener(v -> showTab(1));
        bar.addView(log, new LinearLayout.LayoutParams(0, -2, 1f));
        return bar;
    }

    private LinearLayout tabItem(String label) {
        LinearLayout l = ui.column();
        l.setGravity(Gravity.CENTER);
        l.setPadding(0, ui.dp(8), 0, ui.dp(8));
        TextView t = ui.text(label, 13, ui.muted, true);
        t.setGravity(Gravity.CENTER);
        l.addView(t);
        return l;
    }

    private void showTab(int which) {
        tab = which;
        if (tabHomeText != null) tabHomeText.setTextColor(which == 0 ? ui.accent : ui.muted);
        if (tabLogText != null) tabLogText.setTextColor(which == 1 ? ui.accent : ui.muted);
        if (which == 0) renderHome();
        else renderLog();
    }

    // ---------------- 首页 ----------------

    private void renderHome() {
        if (content == null || ui == null) return;
        content.removeAllViews();
        siteRows.clear();
        siteStatusViews.clear();

        homeScroll = new ScrollView(this);
        homeScroll.setClipToPadding(false);
        homeScroll.setFillViewport(false);
        LinearLayout page = ui.column();
        page.setPadding(ui.dp(14), statusBarHeight() + ui.dp(8), ui.dp(14), ui.dp(18));
        homeScroll.addView(page);
        content.addView(homeScroll, new FrameLayout.LayoutParams(-1, -1));

        // 标题行：左标题，右「一键签到」
        LinearLayout head = ui.row();
        ui.add(page, head, 0);
        TextView title = ui.text("每日签到", 21, ui.ink, true);
        head.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));

        // 今日进度卡
        ui.add(page, buildProgressCard(), 10);

        // App 入口两列
        ui.add(page, buildAppEntries(), 10);

        // 站点区标题：左「签到站点」，右「排序」
        LinearLayout sectionHead = ui.row();
        ui.add(page, sectionHead, 14);
        sectionHead.addView(ui.text("签到站点", 15, ui.ink, true),
                new LinearLayout.LayoutParams(0, -2, 1f));
        TextView sort = ui.text(sortingSites ? "完成" : "排序", 12,
                sortingSites ? ui.accent : ui.muted, true);
        sort.setPadding(ui.dp(8), ui.dp(4), ui.dp(4), ui.dp(4));
        sort.setOnClickListener(v -> setSortingSites(!sortingSites));
        sectionHead.addView(sort, new LinearLayout.LayoutParams(-2, -2));

        // 自动签到作为签到站点区域的第一栏
        ui.add(page, buildAutoCard(), 6);

        siteListContainer = ui.column();
        ui.add(page, siteListContainer, 6);
        for (String host : orderedSiteHosts()) addSiteRow(host);
        installSiteDragHandling();

    }

    /** 今日进度卡：进度环 + 连续/到账 + 一键签到。 */
    private View buildProgressCard() {
        LinearLayout card = ui.row();
        card.setBackground(ui.fill(ui.card, 16));
        card.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12));

        SharedPreferences p = getSharedPreferences("signin", MODE_PRIVATE);
        SigninStore store = new SigninStore(this);
        List<String> order = orderedSiteHosts();
        int enabled = 0;
        for (String host : order) if (p.getBoolean("site_enabled_" + host, true)) enabled++;
        int done = 0;
        for (String host : order) {
            if (!p.getBoolean("site_enabled_" + host, true)) continue;
            SigninStore.Entry e = store.latest(host);
            if (e != null && ("SUCCESS".equals(e.status) || "ALREADY".equals(e.status))) done++;
        }
        double todayGain = 0;
        Map<String, Double> gains = store.dailyGains(7);
        List<Double> weekValues = new ArrayList<>(gains.values());
        if (!weekValues.isEmpty()) todayGain = weekValues.get(weekValues.size() - 1);
        int streak = store.streak();

        // 左：进度环 + 中间数字
        FrameLayout ringBox = new FrameLayout(this);
        int size = ui.dp(64);
        Widgets.Ring ring = new Widgets.Ring(this);
        ring.setColors(ui.dark ? ui.cardAlt : ui.cardAlt, ui.accent);
        ring.setStrokeDp(5);
        ring.setProgress(enabled == 0 ? 0f : (float) done / enabled);
        ringBox.addView(ring, new FrameLayout.LayoutParams(size, size));

        LinearLayout inside = ui.column();
        inside.setGravity(Gravity.CENTER);
        inside.setOrientation(LinearLayout.VERTICAL);
        TextView count = ui.text(done + "/" + enabled, 11, ui.ink, true);
        count.setGravity(Gravity.CENTER);
        count.setIncludeFontPadding(false);
        inside.addView(count);
        TextView inside2 = ui.text("今日", 8, ui.muted, false);
        inside2.setGravity(Gravity.CENTER);
        inside.addView(inside2);
        FrameLayout.LayoutParams inLp = new FrameLayout.LayoutParams(size, size);
        ringBox.addView(inside, inLp);
        card.addView(ringBox, new LinearLayout.LayoutParams(size, size));

        // 中：连续天数 + 今日到账
        LinearLayout mids = ui.column();
        LinearLayout.LayoutParams midLp = new LinearLayout.LayoutParams(0, -2, 1f);
        midLp.leftMargin = ui.dp(12);
        card.addView(mids, midLp);

        LinearLayout line1 = ui.row();
        if (streak > 0) {
            line1.addView(ui.text("连续 ", 12, ui.muted, false));
            line1.addView(ui.text(streak + " 天", 15, ui.ink, true));
        } else {
            line1.addView(ui.text("今天还没签到", 13, ui.muted, false));
        }
        mids.addView(line1);
        LinearLayout line2 = ui.row();
        line2.addView(ui.text("今日到账 ", 11, ui.muted, false));
        line2.addView(ui.text(todayGain > 0 ? "+" + trimNum(todayGain) : "—",
                13, todayGain > 0 ? ui.accent : ui.muted, true));
        ui.add(mids, line2, 3);

        // 右：一键签到（原「近 7 日」概览位置）
        TextView all;
        if (signingIn) {
            all = ui.pill("签到中…", ui.cardAlt, ui.muted, 13, 15);
            all.setEnabled(false);
        } else {
            all = ui.pill("一键签到", ui.accent, ui.onAccent, 13, 15);
            all.setOnClickListener(v -> signinAll());
        }
        all.setGravity(Gravity.CENTER);
        all.setPadding(ui.dp(12), ui.dp(9), ui.dp(12), ui.dp(9));
        LinearLayout.LayoutParams allLp = new LinearLayout.LayoutParams(ui.dp(112), ui.dp(46));
        allLp.gravity = Gravity.CENTER_VERTICAL;
        card.addView(all, allLp);
        return card;
    }

    /** 两个 App 入口，横排两列，节省纵向空间。 */
    private View buildAppEntries() {
        LinearLayout row = ui.row();

        LinearLayout wallet = entryCard("小米钱包", "玩家视界 · 领会员");
        wallet.setOnClickListener(v ->
                openApp("com.mipay.wallet", WALLET_VIDEO_URI, "小米钱包"));
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(0, -2, 1f);
        row.addView(wallet, wlp);

        LinearLayout taobao = entryCard("淘宝", "淘金币签到");
        taobao.setOnClickListener(v ->
                openApp("com.taobao.taobao", TAOBAO_COIN_URI, "淘宝"));
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, -2, 1f);
        tlp.leftMargin = ui.dp(8);
        row.addView(taobao, tlp);
        return row;
    }

    private LinearLayout entryCard(String name, String sub) {
        LinearLayout card = ui.column();
        card.setBackground(ui.fill(ui.card, 14));
        card.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
        card.addView(ui.text(name, 14, ui.ink, true));
        ui.add(card, ui.text(sub, 10, ui.muted, false), 2);
        return card;
    }

    /** 一个站点：单行紧凑布局，色点 + 名称 + 状态 + 两个小操作。 */
    private void addSiteRow(String host) {
        String name = nameOf(host);
        SharedPreferences p = getSharedPreferences("signin", MODE_PRIVATE);
        boolean enabled = p.getBoolean("site_enabled_" + host, true);
        SigninStore.Entry latest = new SigninStore(this).latest(host);

        LinearLayout row = ui.row();
        row.setTag(host);
        row.setBackground(ui.fill(enabled ? ui.card : ui.cardAlt, 13));
        row.setPadding(ui.dp(11), ui.dp(8), ui.dp(8), ui.dp(8));
        ui.add(siteListContainer, row, 5);
        siteRows.put(host, row);

        // 状态色点
        View dot = new View(this);
        int dotColor = latest == null ? (ui.dark ? ui.line : ui.cardAlt)
                : Ui.statusColor(ui, latest.status);
        dot.setBackground(ui.circle(dotColor));
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(ui.dp(7), ui.dp(7));
        dotLp.rightMargin = ui.dp(9);
        row.addView(dot, dotLp);

        // 文本区：名称 + 状态一行
        LinearLayout texts = ui.column();
        row.addView(texts, new LinearLayout.LayoutParams(0, -2, 1f));
        LinearLayout nameLine = ui.row();
        texts.addView(nameLine);
        nameLine.addView(ui.text(name, 14, enabled ? ui.ink : ui.muted, true));
        TextView status = ui.text(statusLine(latest), 11,
                latest == null ? ui.muted : Ui.statusColor(ui, latest.status), false);
        status.setSingleLine(true);
        status.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, -2, 1f);
        slp.leftMargin = ui.dp(6);
        nameLine.addView(status, slp);
        siteStatusViews.put(host, status);

        if (sortingSites) {
            row.setOnLongClickListener(v -> {
                ClipData data = ClipData.newPlainText("site", host);
                return row.startDragAndDrop(data, new View.DragShadowBuilder(row), host, 0);
            });
            row.setOnDragListener((view, event) ->
                    event.getAction() == DragEvent.ACTION_DRAG_STARTED
                            || event.getAction() == DragEvent.ACTION_DRAG_LOCATION
                            || event.getAction() == DragEvent.ACTION_DROP);
            TextView handle = ui.text("≡", 17, ui.muted, false);
            handle.setPadding(ui.dp(8), 0, ui.dp(6), 0);
            handle.setContentDescription("长按拖动排序：" + name);
            row.addView(handle, new LinearLayout.LayoutParams(-2, -2));
            return;
        }

        // 右：登录小按钮 + 签到按钮 + 开关
        TextView login = ui.pill("登录", enabled ? (ui.dark ? ui.cardAlt : ui.accentSoft) : ui.card,
                ui.dark ? ui.ink : ui.muted, 11, 11);
        login.setPadding(ui.dp(9), ui.dp(5), ui.dp(9), ui.dp(5));
        login.setContentDescription("重新登录：" + name);
        login.setOnClickListener(v -> openWeb(loginUrlOf(host), ""));
        LinearLayout.LayoutParams loginLp = new LinearLayout.LayoutParams(-2, -2);
        loginLp.rightMargin = ui.dp(6);
        row.addView(login, loginLp);

        TextView sign = ui.pill("签到",
                enabled ? ui.accent : ui.card,
                enabled ? ui.onAccent : ui.muted, 11, 11);
        sign.setPadding(ui.dp(10), ui.dp(5), ui.dp(10), ui.dp(5));
        sign.setContentDescription("签到：" + name);
        sign.setOnClickListener(v -> signinOne(host));
        LinearLayout.LayoutParams signLp = new LinearLayout.LayoutParams(-2, -2);
        signLp.rightMargin = ui.dp(4);
        row.addView(sign, signLp);

        Switch sw = new Switch(this);
        sw.setContentDescription("参与一键签到和自动签到：" + name);
        sw.setChecked(enabled);
        sw.setScaleX(0.72f);
        sw.setScaleY(0.72f);
        sw.setOnCheckedChangeListener((button, checked) -> {
            getSharedPreferences("signin", MODE_PRIVATE).edit()
                    .putBoolean("site_enabled_" + host, checked).apply();
            renderHome();
        });
        row.addView(sw, new LinearLayout.LayoutParams(ui.dp(46), ui.dp(34)));
    }

    /** 自动签到卡：一行标题 + 时间 + 开关，第二行最近结果。 */
    private View buildAutoCard() {
        SharedPreferences p = getSharedPreferences("signin", MODE_PRIVATE);
        LinearLayout card = ui.column();
        card.setBackground(ui.fill(ui.card, 14));
        card.setPadding(ui.dp(12), ui.dp(9), ui.dp(10), ui.dp(9));

        LinearLayout top = ui.row();
        card.addView(top);
        LinearLayout labels = ui.column();
        top.addView(labels, new LinearLayout.LayoutParams(0, -2, 1f));
        labels.addView(ui.text("自动签到", 14, ui.ink, true));

        TextView timeLabel = ui.text("每天 " + WorkScheduler.nextRunText(this), 11, ui.muted, false);
        TextView change = ui.text("改时间", 11, ui.accent, true);
        change.setPadding(ui.dp(6), ui.dp(2), ui.dp(2), ui.dp(2));
        change.setOnClickListener(v -> showTimePicker(timeLabel));
        LinearLayout timeLine = ui.row();
        timeLine.addView(timeLabel);
        timeLine.addView(change, new LinearLayout.LayoutParams(-2, -2));
        ui.add(labels, timeLine, 3);

        Switch sw = new Switch(this);
        sw.setContentDescription("自动签到开关");
        sw.setChecked(p.getBoolean("auto_enabled", false));
        sw.setScaleX(0.78f);
        sw.setScaleY(0.78f);
        sw.setOnCheckedChangeListener((button, checked) -> {
            SharedPreferences sp = getSharedPreferences("signin", MODE_PRIVATE);
            sp.edit().putBoolean("auto_enabled", checked).apply();
            if (checked) {
                WorkScheduler.schedule(this, sp.getInt("auto_hour", 9), sp.getInt("auto_minute", 0));
            } else {
                WorkScheduler.cancel(this);
            }
            renderHome();
        });
        top.addView(sw, new LinearLayout.LayoutParams(ui.dp(52), ui.dp(36)));

        String state = p.getString("auto_last_state", "");
        String detail = p.getString("auto_last_detail", "");
        long trigger = p.getLong("auto_last_trigger", 0);
        String summary;
        if (trigger == 0) {
            summary = "尚未自动触发";
        } else {
            String text = (detail == null || detail.isEmpty()) ? state : detail;
            text = text.replace("自动签到完成：", "")
                    .replace("正在执行自动签到", "执行中")
                    .replace("自动签到已触发", "已触发")
                    // 老版本存下来的文案里是「成功/已签」，读旧记录时也统一成新说法
                    .replace("成功/已签", "已完成");
            summary = text + " · " + SigninStore.fmtTime(trigger);
        }
        TextView last = ui.text(summary, 10, autoStateColor(state), false);
        last.setMaxLines(1);
        last.setEllipsize(android.text.TextUtils.TruncateAt.END);
        ui.add(card, last, 4);

        // 有失败/失效时给一个「重试失败项」入口
        List<String> failed = new SigninStore(this).failedHostsToday(orderedSiteHosts());
        if (!failed.isEmpty()) {
            TextView retry = ui.pill("重试失败的 " + failed.size() + " 个站点",
                    ui.dark ? ui.cardAlt : ui.accentSoft, ui.accent, 11, 11);
            retry.setGravity(Gravity.CENTER);
            retry.setOnClickListener(v -> retryFailed(failed));
            ui.add(card, retry, 6);
        }
        return card;
    }

    // ---------------- 记录页 ----------------

    private void renderLog() {
        if (content == null || ui == null) return;
        content.removeAllViews();

        ScrollView scroll = new ScrollView(this);
        LinearLayout page = ui.column();
        page.setPadding(ui.dp(14), statusBarHeight() + ui.dp(8), ui.dp(14), ui.dp(18));
        scroll.addView(page);
        content.addView(scroll, new FrameLayout.LayoutParams(-1, -1));

        page.addView(ui.text("签到记录", 21, ui.ink, true));

        // 筛选：全部 / 只看失败
        LinearLayout chips = ui.row();
        chips.addView(logFilterChip("全部", !logOnlyFailed, () -> {
            logOnlyFailed = false;
            renderLog();
        }));
        LinearLayout.LayoutParams chip2Lp = new LinearLayout.LayoutParams(-2, -2);
        chip2Lp.leftMargin = ui.dp(8);
        chips.addView(logFilterChip("只看失败", logOnlyFailed, () -> {
            logOnlyFailed = true;
            renderLog();
        }), chip2Lp);
        ui.add(page, chips, 10);

        SigninStore store = new SigninStore(this);
        List<SigninStore.Entry> list = store.recent(120, logOnlyFailed);
        if (list.isEmpty()) {
            LinearLayout empty = ui.column();
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(0, ui.dp(60), 0, ui.dp(60));
            empty.addView(ui.text(logOnlyFailed ? "没有失败的记录" : "还没有签到记录",
                    13, ui.muted, false));
            ui.add(page, empty, 10);
            return;
        }

        int todayCount = 0;
        for (SigninStore.Entry e : store.recent(120, false)) {
            if (e.ts >= SigninStore.todayStart()) todayCount++;
        }
        ui.add(page, ui.text("共 " + list.size() + " 条 · 今天 " + todayCount + " 条",
                11, ui.muted, false), 3);

        // 按日期分组
        String lastDay = "";
        for (SigninStore.Entry e : list) {
            String day = dayKey(e.ts);
            if (!day.equals(lastDay)) {
                lastDay = day;
                TextView header = ui.text(dayLabel(e.ts), 12, ui.muted, true);
                ui.add(page, header, 14);
            }
            ui.add(page, logRow(e), 4);
        }
    }

    /** 记录页顶部的筛选 chip。 */
    private TextView logFilterChip(String label, boolean selected, Runnable onClick) {
        TextView t = ui.pill(label,
                selected ? (ui.dark ? ui.cardAlt : ui.accentSoft) : ui.card,
                selected ? ui.accent : ui.muted, 11, 12);
        t.setPadding(ui.dp(14), ui.dp(6), ui.dp(14), ui.dp(6));
        t.setOnClickListener(v -> onClick.run());
        return t;
    }

    private View logRow(SigninStore.Entry e) {
        LinearLayout row = ui.row();
        row.setBackground(ui.fill(ui.card, 11));
        row.setPadding(ui.dp(11), ui.dp(7), ui.dp(11), ui.dp(7));

        View dot = new View(this);
        dot.setBackground(ui.circle(Ui.statusColor(ui, e.status)));
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(ui.dp(6), ui.dp(6));
        dotLp.rightMargin = ui.dp(9);
        row.addView(dot, dotLp);

        LinearLayout left = ui.column();
        row.addView(left, new LinearLayout.LayoutParams(0, -2, 1f));
        LinearLayout nameLine = ui.row();
        left.addView(nameLine);
        nameLine.addView(ui.text(e.name == null ? e.host : e.name, 13, ui.ink, true));
        TextView when = ui.text(timeOnly(e.ts), 10, ui.muted, false);
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(0, -2, 1f);
        wlp.leftMargin = ui.dp(6);
        nameLine.addView(when, wlp);

        String extra = detailLine(e);
        if (!extra.isEmpty()) {
            TextView d = ui.text(extra, 10, ui.muted, false);
            d.setSingleLine(true);
            d.setEllipsize(android.text.TextUtils.TruncateAt.END);
            ui.add(left, d, 2);
        }

        LinearLayout right = ui.column();
        right.setGravity(Gravity.END);
        TextView st = ui.text(statusShort(e.status), 11, Ui.statusColor(ui, e.status), true);
        st.setGravity(Gravity.END);
        right.addView(st);
        String bal = balanceText(e);
        if (!bal.isEmpty()) {
            TextView b = ui.text(bal, 10, ui.muted, false);
            b.setGravity(Gravity.END);
            ui.add(right, b, 2);
        }
        row.addView(right, new LinearLayout.LayoutParams(-2, -2));
        row.setOnLongClickListener(v -> {
            new AlertDialog.Builder(this)
                    .setTitle("删除这条记录？")
                    .setMessage((e.name == null ? e.host : e.name) + " · " + timeOnly(e.ts))
                    .setPositiveButton("删除", (d, w) -> {
                        try {
                            new SigninStore(this).delete(e.id);
                        } catch (Throwable ignored) {
                        }
                        renderLog();
                    })
                    .setNegativeButton("取消", null)
                    .show();
            return true;
        });
        return row;
    }

    // ---------------- 操作 ----------------

    private void signinAll() {
        int enabled = 0;
        SharedPreferences p = getSharedPreferences("signin", MODE_PRIVATE);
        for (String host : DEFAULT_SITE_ORDER) {
            if (p.getBoolean("site_enabled_" + host, true)) enabled++;
        }
        if (enabled == 0) {
            Toast.makeText(this, "请至少开启一个站点", Toast.LENGTH_SHORT).show();
            return;
        }
        signingIn = true;
        renderHome();
        launchSignin(new Intent(this, SigninService.class));
    }

    private void signinOne(String host) {
        launchSignin(new Intent(this, SigninService.class).putExtra("host", host));
    }

    private void retryFailed(List<String> hosts) {
        Intent i = new Intent(this, SigninService.class)
                .setAction(SigninNotify.ACTION_RETRY)
                .putExtra("retry_hosts", hosts.toArray(new String[0]));
        launchSignin(i);
        Toast.makeText(this, "重试 " + hosts.size() + " 个站点…", Toast.LENGTH_SHORT).show();
    }

    private void launchSignin(Intent i) {
        try {
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
            else startService(i);
        } catch (Throwable e) {
            Toast.makeText(this, "启动签到失败", Toast.LENGTH_SHORT).show();
        }
    }

    private void openWeb(String url, String mode) {
        try {
            Intent i = new Intent(this, WebActivity.class);
            i.putExtra("url", url);
            i.putExtra("mode", mode);
            startActivity(i);
        } catch (Exception e) {
            new AlertDialog.Builder(this).setTitle("无法打开")
                    .setMessage("操作失败，请稍后重试。")
                    .setPositiveButton("知道了", null).show();
        }
    }

    private void openApp(String pkg, String url, String label) {
        PackageManager pm = getPackageManager();
        Intent main = pm.getLaunchIntentForPackage(pkg);
        if (main == null) {
            new AlertDialog.Builder(this).setTitle("未找到对应 App")
                    .setMessage(label + " 未安装，请先安装后重试。")
                    .setPositiveButton("知道了", null).show();
            return;
        }
        if (url != null && !url.isEmpty()) {
            try {
                Intent deep = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                deep.setPackage(pkg);
                deep.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(deep);
                return;
            } catch (Exception ignored) {}
        }
        try {
            main.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(main);
        } catch (Exception e) {
            Toast.makeText(this, "打开 " + label + " 失败", Toast.LENGTH_SHORT).show();
        }
    }

    private void showTimePicker(TextView label) {
        SharedPreferences p = getSharedPreferences("signin", MODE_PRIVATE);
        int h = p.getInt("auto_hour", 9), m = p.getInt("auto_minute", 0);
        new TimePickerDialog(this, (view, hour, minute) -> {
            p.edit().putInt("auto_hour", hour).putInt("auto_minute", minute).apply();
            if (p.getBoolean("auto_enabled", false)) {
                WorkScheduler.schedule(this, hour, minute);
            } else {
                WorkScheduler.cancel(this);
            }
            label.setText("每天 " + WorkScheduler.nextRunText(this));
        }, h, m, true).show();
    }

    // ---------------- 排序 ----------------

    private List<String> orderedSiteHosts() {
        SharedPreferences p = getSharedPreferences("signin", MODE_PRIVATE);
        String saved = p.getString(PREF_SITE_ORDER, "");
        List<String> out = new ArrayList<>();
        Set<String> known = new HashSet<>(Arrays.asList(DEFAULT_SITE_ORDER));
        if (saved != null && !saved.isEmpty()) {
            for (String host : saved.split(",")) {
                if (known.remove(host)) out.add(host);
            }
        }
        for (String host : DEFAULT_SITE_ORDER) if (known.contains(host)) out.add(host);
        return out;
    }

    private void saveSiteOrder() {
        if (siteListContainer == null) return;
        StringBuilder value = new StringBuilder();
        for (int i = 0; i < siteListContainer.getChildCount(); i++) {
            Object tag = siteListContainer.getChildAt(i).getTag();
            if (tag instanceof String) {
                if (value.length() > 0) value.append(',');
                value.append(tag);
            }
        }
        getSharedPreferences("signin", MODE_PRIVATE).edit()
                .putString(PREF_SITE_ORDER, value.toString()).apply();
    }

    private void setSortingSites(boolean sorting) {
        sortingSites = sorting;
        if (!sorting) saveSiteOrder();
        renderHome();
    }

    private void installSiteDragHandling() {
        for (String host : orderedSiteHosts()) {
            View card = siteRows.get(host);
            if (card == null) continue;
            card.setOnDragListener((view, event) -> {
                if (!sortingSites) return false;
                int action = event.getAction();
                if (action == DragEvent.ACTION_DRAG_STARTED) return true;
                if (action == DragEvent.ACTION_DRAG_ENTERED) {
                    view.setAlpha(0.72f);
                    return true;
                }
                if (action == DragEvent.ACTION_DRAG_EXITED || action == DragEvent.ACTION_DRAG_ENDED) {
                    view.setAlpha(1f);
                    return true;
                }
                if (action == DragEvent.ACTION_DRAG_LOCATION) {
                    autoScrollWhileDragging(view, event.getY());
                    return true;
                }
                if (action != DragEvent.ACTION_DROP) return false;
                CharSequence draggedHost = event.getClipData() == null ? null
                        : event.getClipData().getItemAt(0).getText();
                if (draggedHost == null) return true;
                View moving = siteRows.get(draggedHost.toString());
                if (moving == null || moving.getParent() != siteListContainer) return true;
                int from = siteListContainer.indexOfChild(moving);
                int target = siteListContainer.indexOfChild(view);
                if (from < 0 || target < 0 || from == target) return true;
                if (event.getY() > view.getHeight() / 2f) target++;
                siteListContainer.removeView(moving);
                if (target > from) target--;
                target = Math.max(0, Math.min(target, siteListContainer.getChildCount()));
                siteListContainer.addView(moving, target);
                saveSiteOrder();
                return true;
            });
        }
    }

    private void autoScrollWhileDragging(View target, float dragY) {
        if (homeScroll == null) return;
        int[] viewport = new int[2];
        homeScroll.getLocationOnScreen(viewport);
        float screenY = viewport[1] + dragY;
        int topEdge = viewport[1] + ui.dp(48);
        int bottomEdge = viewport[1] + homeScroll.getHeight() - ui.dp(56);
        if (screenY < topEdge) homeScroll.smoothScrollBy(0, -ui.dp(20));
        else if (screenY > bottomEdge) homeScroll.smoothScrollBy(0, ui.dp(20));
    }

    // ---------------- 文案 ----------------

    private int autoStateColor(String state) {
        if (state == null || state.isEmpty() || "RUNNING".equals(state)) return ui.muted;
        if ("SUCCESS".equals(state)) return ui.accent;
        if ("PARTIAL".equals(state)) return ui.amber;
        if ("SKIPPED".equals(state)) return ui.muted;
        return ui.red;
    }

    static String nameOf(String host) {
        for (String[] s : SITE_META) if (s[0].equals(host)) return s[1];
        return host;
    }

    static String loginUrlOf(String host) {
        for (String[] s : SITE_META) if (s[0].equals(host)) return s[2];
        return "https://" + host;
    }

    private String statusLine(SigninStore.Entry e) {
        if (e == null) return "今天还没签";
        StringBuilder sb = new StringBuilder(statusShort(e.status));
        if (e.delta > 0) sb.append(" +").append(prettyNum(e, e.delta));
        if (e.balance >= 0) sb.append(" · ").append(prettyNum(e, e.balance));
        return sb.toString();
    }

    private String statusShort(String s) {
        if (s == null) return "—";
        switch (s) {
            case "SUCCESS":
            case "ALREADY": return "已签到";
            case "EXPIRED": return "登录失效";
            case "NO_TOKEN": return "未登录";
            case "REGION": return "地区不可用";
            default: return "失败";
        }
    }

    private String detailLine(SigninStore.Entry e) {
        if ("SUCCESS".equals(e.status) || "ALREADY".equals(e.status)) return "";
        return displayDetail(e.detail);
    }

    private String displayDetail(String detail) {
        if (detail == null || detail.isEmpty()) return "";
        if (detail.contains("Token has expired") || detail.contains("TOKEN_EXPIRED")
                || detail.contains("登录已过期")) return "请点「登录」重新登录";
        if (detail.contains("余额已经有") || detail.contains("余额已达")) return "余额已达上限";
        if (detail.contains("region_unavailable")
                || detail.contains("unavailable in your region")) {
            return "该站点当前地区不可用（需换网络环境）";
        }
        if (detail.startsWith("{") && detail.contains("message")) {
            int p = detail.indexOf("message");
            int q = detail.indexOf(':', p);
            if (q >= 0) {
                String s = detail.substring(q + 1).replaceAll("[\\\"{}]", "").trim();
                if (!s.isEmpty()) return s;
            }
        }
        return detail.length() > 60 ? detail.substring(0, 60) + "…" : detail;
    }

    private String balanceText(SigninStore.Entry e) {
        StringBuilder sb = new StringBuilder();
        if (e.delta > 0) sb.append("+").append(prettyNum(e, e.delta));
        if (e.balance >= 0) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(prettyNum(e, e.balance));
        }
        return sb.toString();
    }

    /** 明珠Ai 的余额/到账是活动 Token 数，用「亿 / 万」显示比一长串数字好读。 */
    static String prettyNum(SigninStore.Entry e, double v) {
        if (e != null && "mz.rqez.cn".equals(e.host)) {
            if (v >= 100000000.0) return trimDec(v / 100000000.0) + "亿";
            if (v >= 10000.0) return trimDec(v / 10000.0) + "万";
            return trimDec(v);
        }
        return trimNum(v);
    }

    static String trimDec(double v) {
        if (v == Math.floor(v) && !Double.isInfinite(v)) return String.valueOf((long) v);
        String s = String.format(java.util.Locale.US, "%.2f", v);
        if (s.endsWith("0")) s = s.substring(0, s.length() - 1);
        if (s.endsWith(".")) s = s.substring(0, s.length() - 1);
        return s;
    }

    static String trimNum(double v) {
        if (v == Math.floor(v) && !Double.isInfinite(v)) return String.valueOf((long) v);
        return String.format(java.util.Locale.US, "%.2f", v);
    }

    private static String dayKey(long ts) {
        return new java.text.SimpleDateFormat("yyyy-MM-dd",
                java.util.Locale.US).format(new java.util.Date(ts));
    }

    private static String timeOnly(long ts) {
        return new java.text.SimpleDateFormat("HH:mm",
                java.util.Locale.getDefault()).format(new java.util.Date(ts));
    }

    private String dayLabel(long ts) {
        long today = SigninStore.todayStart();
        if (ts >= today) return "今天";
        if (ts >= today - 86400000L && ts < today) return "昨天";
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.setTimeInMillis(ts);
        return (c.get(java.util.Calendar.MONTH) + 1) + " 月 "
                + c.get(java.util.Calendar.DAY_OF_MONTH) + " 日";
    }

    // ---------------- 工具 ----------------

    private int statusBarHeight() {
        int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
        if (id > 0) {
            try { return getResources().getDimensionPixelSize(id); } catch (Exception ignored) {}
        }
        return ui.dp(28);
    }
}