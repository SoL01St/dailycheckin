package io.github.sol01st.dailycheckin;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 签到引擎：Service 与 WorkManager Worker 共用。
 *
 * execute() 是同步方法，调用方负责线程。
 */
public class SigninEngine {
    private final Context ctx;

    /** 同一进程内只允许一轮签到，避免手动/自动/重试并发写记录、重复请求。 */
    private static final java.util.concurrent.atomic.AtomicBoolean RUNNING =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    private static final String TAG = "SigninService";
    private static final String AUTO_PREFS = "signin";
    private static final String KEY_AUTO_STATE = "auto_last_state";
    private static final String KEY_AUTO_DETAIL = "auto_last_detail";
    private static final String KEY_AUTO_FINISHED = "auto_last_finished";

    /** 广播：每完成一个站点发一次。 */
    public static final String ACTION_RESULT = "io.github.sol01st.dailycheckin.RESULT";
    /** 广播：全部完成。 */
    public static final String ACTION_DONE = "io.github.sol01st.dailycheckin.DONE";

    private static final String UA =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36";

    private static final Pattern JWT =
            Pattern.compile("eyJ[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}");

    /**
     * 站点表：{host, 显示名, 签到接口, 用户信息接口}
     * 两个站都是同一套后端，/auth/me 返回当前余额。
     */
    private static final String[][] SITES = {
            {"apifuli.com", "ApiFuli",
                    "https://apifuli.com/api/v1/redeem/checkin",
                    "https://apifuli.com/api/v1/auth/me",
                    "https://apifuli.com/api/v1/auth/me"},
            {"xingchiapi.com", "星驰API",
                    "https://xingchiapi.com/api/v1/user/checkin",
                    "https://xingchiapi.com/api/v1/auth/me",
                    "https://xingchiapi.com/api/v1/auth/me"},
            {"openminds.one", "OpenMinds",
                    "https://openminds.one/claim/api/daily",
                    "https://openminds.one/claim/api/status",
                    "https://openminds.one/claim/api/status"},
            {"sub.omniai.cc", "OmniAi",
                    "https://sub.omniai.cc/api/checkin",
                    "https://sub.omniai.cc/api/checkin/status",
                    "https://sub.omniai.cc/api/checkin/status"},
            {"jarvisai.to", "JarvisAI",
                    "https://jarvisai.to/perks/api/checkin",
                    "https://jarvisai.to/perks/api/status",
                    "https://jarvisai.to/api/v1/auth/me"},
            {"arcabox.org", "方舟Ai",
                    "https://arcabox.org/api/v1/user/points/checkin",
                    "https://arcabox.org/api/v1/user/points",
                    "https://arcabox.org/api/v1/user/points"},
            {"mz.rqez.cn", "明珠Ai",
                    "https://mz.rqez.cn/campaign/api/checkin",
                    "https://mz.rqez.cn/campaign/api/status",
                    "https://mz.rqez.cn/campaign/api/status"},
    };


    public SigninEngine(Context ctx) {
        this.ctx = ctx;
    }

    /**
     * 执行一次签到。
     *
     * @param single    非空时只签该 host；空则按参与开关签全部站点
     * @param automatic true 表示自动签到（写运行状态、统计结果）
     * @param onDone    结束时回调，可为 null
     */
    public void execute(String single, boolean automatic, Runnable onDone) {
        execute(single, automatic, onDone, true);
    }

    /**
     * @param notify false 时不发汇总通知（供批量重试静默单站后统一发一次）
     */
    public void execute(String single, boolean automatic, Runnable onDone, boolean notify) {
        if (!RUNNING.compareAndSet(false, true)) {
            Log.i(TAG, "another signin is running, skip");
            // 互斥跳过也要发 DONE 广播，否则首页「签到中…」按钮状态恢复不了
            try { ctx.sendBroadcast(new Intent(ACTION_DONE).setPackage(ctx.getPackageName())); } catch (Throwable ignored) {}
            if (onDone != null) onDone.run();
            return;
        }
        try {
        final List<String[]> targets = new ArrayList<>();
        if (automatic) {
            ctx.getSharedPreferences(AUTO_PREFS, Context.MODE_PRIVATE).edit()
                    .putString(KEY_AUTO_STATE, "RUNNING")
                    .putString(KEY_AUTO_DETAIL, "正在执行自动签到")
                    .apply();
        }
        if (single != null && !single.isEmpty()) {
            // 单站手动签到始终可用，不受参与总签到开关影响。
            for (String[] s : SITES) {
                if (s[0].equals(single)) { targets.add(s); break; }
            }
        } else {
            // 一键签到和自动签到共用各站点的参与开关；默认开启。
            SharedPreferences p = ctx.getSharedPreferences("signin", Context.MODE_PRIVATE);
            List<String[]> ordered = new ArrayList<>();
            String savedOrder = p.getString("site_order", "");
            if (savedOrder != null && !savedOrder.isEmpty()) {
                for (String host : savedOrder.split(",")) {
                    for (String[] s : SITES) {
                        if (s[0].equals(host) && !ordered.contains(s)) ordered.add(s);
                    }
                }
            }
            for (String[] s : SITES) if (!ordered.contains(s)) ordered.add(s);
            for (String[] s : ordered) {
                if (p.getBoolean("site_enabled_" + s[0], true)) targets.add(s);
            }
        }
        if (targets.isEmpty()) {
            if (automatic) {
                ctx.getSharedPreferences(AUTO_PREFS, Context.MODE_PRIVATE).edit()
                        .putString(KEY_AUTO_STATE, "SKIPPED")
                        .putString(KEY_AUTO_DETAIL, "没有启用的站点")
                        .putLong(KEY_AUTO_FINISHED, System.currentTimeMillis()).apply();
            }
            if (onDone != null) onDone.run();
            return;
        }
        Log.d(TAG, "start signin, targets=" + targets.size() + (automatic ? " (automatic)" : ""));

        if (automatic) {
            ctx.getSharedPreferences(AUTO_PREFS, Context.MODE_PRIVATE).edit()
                    .putLong("auto_run_started", System.currentTimeMillis()).apply();
        }
            SigninStore store = new SigninStore(ctx.getApplicationContext());
            int successes = 0;
            int failures = 0;
            final java.util.List<String> rows = new ArrayList<>();
            final java.util.List<String> failedHosts = new ArrayList<>();
            final java.util.List<String> needLoginNames = new ArrayList<>();
            final java.util.List<String> needLoginHosts = new ArrayList<>();
            final java.util.List<String> regionNames = new ArrayList<>();
            int dailySuccess = 0;
            int dailyAlready = 0;
            boolean completed = false;
            try {
                for (String[] site : targets) {
                    String host = site[0], name = site[1];
                    String endpoint = site[2], meEndpoint = site[3];
                    String balanceEndpoint = site.length > 4 ? site[4] : site[3];

                    // 今天已有成功/已签到记录就跳过请求和日志，避免重复签到、重复堆记录。
                    SigninStore.Entry today = store.successfulToday(host);
                    if (today != null && ("SUCCESS".equals(today.status)
                            || "ALREADY".equals(today.status))) {
                        double keptBalance = today.balance;
                        Log.i(TAG, host + " skipped: already recorded today");
                        broadcastResult(host, "ALREADY", keptBalance, -1,
                                "今日已有签到记录，已跳过");
                        dailyAlready++;
                        rows.add(name + " · 今日早签过");
                        if (automatic) successes++;
                        // 跳过签到也要把令牌续上，否则明天又会撞同样的过期边界
                        if (!TokenStore.hasRefresh(ctx, host)) {
                            String rt = readRefreshFromLevelDb(host);
                            if (!rt.isEmpty()) {
                                TokenStore.saveSession(ctx, host, TokenStore.token(ctx, host), rt, 0);
                            }
                        }
                        if (!TokenStore.freshFor(ctx, host, 20)) {
                            TokenStore.refresh(ctx, host);
                        }
                        continue;
                    }

                    String status = "FAIL";
                    double balance = -1, delta = -1;
                    String detail = "";
                    try {
                        // A 方案：签到前先确保令牌没过期（快到期就用 refresh_token 静默续期）
                        String token = resolveToken(host);
                        if (token.isEmpty()) {
                            status = "NO_TOKEN";
                            detail = "未登录";
                            Log.w(TAG, host + " -> NO_TOKEN");
                        } else {
                            // 老版本只存了 auth_token，refresh_token 从 WebView 的 localStorage 里补抓一次
                            if (!TokenStore.hasRefresh(ctx, host)) {
                                String rt = readRefreshFromLevelDb(host);
                                if (!rt.isEmpty()) {
                                    TokenStore.saveSession(ctx, host, token, rt, 0);
                                    Log.i(TAG, host + " adopted refresh token from storage");
                                }
                            }
                            token = TokenStore.ensureFresh(ctx, host);
                            for (int attempt = 0; ; attempt++) {
                            if ("openminds.one".equals(host)) {
                                String before = httpGet(meEndpoint, token);
                                double beforeBalance = extractBalance(before);
                                if (openMindsClaimed(before)) {
                                    status = "ALREADY";
                                    balance = beforeBalance;
                                    detail = "今日已领取";
                                } else {
                                    String resp = postCheckin(endpoint, token);
                                    status = classifyOpenMinds(resp);
                                    detail = shortMsg(resp);
                                    Log.i(TAG, host + " claim -> " + status + " " + resp);
                                    String after = httpGet(meEndpoint, token);
                                    balance = extractBalance(after);
                                    if (openMindsClaimed(after)) {
                                        status = "SUCCESS";
                                        if (beforeBalance >= 0 && balance >= beforeBalance) {
                                            delta = round2(balance - beforeBalance);
                                        }
                                        detail = openMindsAmount(resp);
                                    } else if ("SUCCESS".equals(status)) {
                                        status = "FAIL";
                                        detail = "接口返回成功，但状态未确认已领取";
                                    }
                                }
                            } else if ("jarvisai.to".equals(host)) {
                                String before = httpGet(meEndpoint, token);
                                double beforeBalance = extractBalance(before);
                                if (jarvisCheckedIn(before)) {
                                    status = "ALREADY";
                                    balance = fetchBalance(balanceEndpoint, token);
                                    if (balance < 0) balance = beforeBalance;
                                    detail = "今日已签到";
                                } else {
                                    String resp = postCheckin(endpoint, token);
                                    Log.i(TAG, host + " checkin -> " + resp);
                                    String after = httpGet(meEndpoint, token);
                                    boolean ok = jarvisCheckedIn(after);
                                    double afterBalance = fetchBalance(balanceEndpoint, token);
                                    balance = afterBalance;
                                    if (ok) {
                                        status = "SUCCESS";
                                        detail = jarvisAmount(resp);
                                        double gain = jarvisDelta(resp);
                                        if (gain >= 0) {
                                            delta = gain;
                                        } else if (beforeBalance >= 0 && afterBalance >= beforeBalance) {
                                            delta = round2(afterBalance - beforeBalance);
                                        }
                                    } else {
                                        status = "FAIL";
                                        detail = shortMsg(resp);
                                    }
                                }

                            } else if ("sub.omniai.cc".equals(host)) {
                                String before = httpGet(meEndpoint, token);
                                double beforeBalance = extractBalance(before);
                                if (omniCheckedIn(before)) {
                                    status = "ALREADY";
                                    balance = beforeBalance;
                                    detail = "今日已签到";
                                } else {
                                    String resp = postCheckin(endpoint, token);
                                    status = classifyOmni(resp);
                                    detail = shortMsg(resp);
                                    Log.i(TAG, host + " checkin -> " + status + " " + resp);
                                    String after = httpGet(meEndpoint, token);
                                    balance = extractBalance(after);
                                    if (omniCheckedIn(after)) {
                                        status = "SUCCESS";
                                        if (beforeBalance >= 0 && balance >= beforeBalance) {
                                            delta = round2(balance - beforeBalance);
                                        }
                                        detail = omniAmount(resp);
                                    } else if ("SUCCESS".equals(status)) {
                                        status = "FAIL";
                                        detail = "接口返回成功，但状态未确认已签到";
                                    }
                                }
                            } else if ("mz.rqez.cn".equals(host)) {
                                // 明珠Ai「十亿启航」：status.today_checked 表示今天是否已签，
                                // 余额是活动 Token 数（每日 1 亿）。
                                String before = httpGet(meEndpoint, token);
                                double beforeBalance = extractBalance(before);
                                if (mzCheckedIn(before)) {
                                    status = "ALREADY";
                                    balance = beforeBalance;
                                    detail = "今日已签到" + mzStreakText(before);
                                } else if (before.contains("请先登录")
                                        || before.contains("Unauthorized")
                                        || before.contains("UNAUTHORIZED")) {
                                    status = "EXPIRED";
                                    detail = "登录已过期";
                                } else {
                                    String resp = postCheckin(endpoint, token);
                                    status = classifyMz(resp);
                                    detail = shortMsg(resp);
                                    Log.i(TAG, host + " campaign checkin -> " + status + " " + resp);
                                    String after = httpGet(meEndpoint, token);
                                    double afterBalance = extractBalance(after);
                                    balance = afterBalance;
                                    if (mzCheckedIn(after)) {
                                        status = "SUCCESS";
                                        if (beforeBalance >= 0 && afterBalance >= beforeBalance) {
                                            delta = afterBalance - beforeBalance;
                                            detail = "已到账 " + mzTokensText(delta)
                                                    + " Token" + mzStreakText(after);
                                        } else {
                                            detail = "今日已签到" + mzStreakText(after);
                                        }
                                    } else if ("ALREADY".equals(status)) {
                                        detail = "今日已签到";
                                    } else if ("SUCCESS".equals(status)) {
                                        status = "FAIL";
                                        detail = "接口返回成功，但未确认签到状态";
                                    }
                                }
                            } else if ("arcabox.org".equals(host)) {
                                String before = httpGet(meEndpoint, token);
                                double beforeBalance = extractBalance(before);
                                double beforeReward = arcadeReward(before);
                                if (beforeReward > 0) {
                                    status = "ALREADY";
                                    balance = beforeBalance;
                                    delta = beforeReward;
                                    detail = "今日已签到，到账 " + trimNum(beforeReward) + " 积分";
                                } else {
                                    String resp = postCheckin(endpoint, token);
                                    status = classify(resp);
                                    detail = shortMsg(resp);
                                    Log.i(TAG, host + " points checkin -> " + status + " " + resp);
                                    String after = httpGet(meEndpoint, token);
                                    double afterBalance = extractBalance(after);
                                    double afterReward = arcadeReward(after);
                                    balance = afterBalance;
                                    if (afterReward > 0) {
                                        status = "SUCCESS";
                                        delta = afterReward;
                                        detail = "已到账 " + trimNum(afterReward) + " 积分";
                                    } else if ("ALREADY".equals(status)) {
                                        status = "ALREADY";
                                        detail = "今日已签到";
                                    } else if ("SUCCESS".equals(status)) {
                                        status = "FAIL";
                                        detail = "接口返回成功，但未确认积分到账";
                                    }
                                }
                            } else {
                                // 签到前余额（用于算本次增量）
                                double before = fetchBalance(meEndpoint, token);

                                String resp = postCheckin(endpoint, token);
                                status = classify(resp);
                                detail = shortMsg(resp);
                                Log.i(TAG, host + " checkin -> " + status + " " + resp);

                                // 签到后余额
                                double after = fetchBalance(meEndpoint, token);
                                if (after >= 0) {
                                    balance = after;
                                    if (before >= 0 && after >= before) {
                                        delta = round2(after - before);
                                    }
                                }
                            }
                                // 令牌被判失效时，用 refresh_token 续期后原站点重跑一次
                                if ("EXPIRED".equals(status) && attempt == 0
                                        && TokenStore.repair(ctx, host)) {
                                    token = TokenStore.token(ctx, host);
                                    status = "FAIL";
                                    detail = "";
                                    balance = -1;
                                    delta = -1;
                                    Log.i(TAG, host + " retry with refreshed token");
                                    continue;
                                }
                                break;
                            }
                        }
                    } catch (Exception e) {
                        status = "FAIL";
                        detail = String.valueOf(e);
                        Log.e(TAG, host + " checkin error: " + e);
                    }
                    store.add(host, name, status, balance, delta, detail);
                    broadcastResult(host, status, balance, delta, detail);
                    // B 方案「滑动续期」：当天签完之后把有效期从今天重新算 24 小时，
                    // 明天的自动签到就不会再撞在过期边界上。
                    // 刚续过的就不用再刷（避免每次签到白多两次请求）。
                    if (("SUCCESS".equals(status) || "ALREADY".equals(status))
                            && !TokenStore.freshFor(ctx, host, 20)) {
                        TokenStore.refresh(ctx, host);
                    }
                    if ("SUCCESS".equals(status)) {
                        dailySuccess++;
                        rows.add(name + " · 签到成功"
                                + (delta > 0 ? " +" + trimNum(delta) : ""));
                    } else if ("ALREADY".equals(status)) {
                        dailyAlready++;
                        rows.add(name + " · 今日早签过");
                    } else if ("EXPIRED".equals(status) || "NO_TOKEN".equals(status)) {
                        // 登录失效单独计数，不重复算进失败（重试对失效站点没意义）
                        needLoginNames.add(name);
                        needLoginHosts.add(host);
                        rows.add(name + " · 登录失效，需重新登录");
                    } else if ("REGION".equals(status)) {
                        // 地区限制：不是登录问题也不是临时失败，重试同样没用
                        regionNames.add(name);
                        rows.add(name + " · 当前地区不可用");
                    } else {
                        failedHosts.add(host);
                        rows.add(name + " · 失败：" + shortReason(detail));
                    }
                    if (automatic) {
                        if ("SUCCESS".equals(status) || "ALREADY".equals(status)) successes++;
                        else failures++;
                    }
                }
                completed = true;
            } finally {
                if (automatic) {
                    try {
                        String state = failures == 0 ? "SUCCESS" : (successes == 0 ? "FAIL" : "PARTIAL");
                        String detail = "自动签到完成：已完成 " + successes + " 个，失败 " + failures + " 个";
                        ctx.getSharedPreferences(AUTO_PREFS, Context.MODE_PRIVATE).edit()
                                .putString(KEY_AUTO_STATE, state)
                                .putString(KEY_AUTO_DETAIL, detail)
                                .putLong(KEY_AUTO_FINISHED, System.currentTimeMillis()).apply();
                        Log.i(TAG, detail);
                    } catch (Throwable e) {
                        ctx.getSharedPreferences(AUTO_PREFS, Context.MODE_PRIVATE).edit()
                                .putString(KEY_AUTO_STATE, "FAIL")
                                .putString(KEY_AUTO_DETAIL, "自动签到结束，但无法统计结果")
                                .putLong(KEY_AUTO_FINISHED, System.currentTimeMillis()).apply();
                        Log.e(TAG, "could not persist automatic signin result", e);
                    }
                }
                try {
                    ctx.sendBroadcast(new Intent(ACTION_DONE).setPackage(ctx.getPackageName()));
                } catch (Throwable ignored) {}
                // 汇总通知 + 登录失效提醒（仅整轮跑完才发，避免中途异常误导）
                if (notify && completed) {
                    try { notifySummary(ctx, automatic); } catch (Throwable e) {
                        Log.w(TAG, "notify failed: " + e);
                    }
                }
                if (onDone != null) onDone.run();
            }
        } finally {
            RUNNING.set(false);
        }
    }

    /**
     * 从数据库读今日真实状态，汇总成一条通知；同时回写首页自动签到卡的状态。
     *
     * 单一数据源：以数据库里今天的记录为准，而不是本轮内存里的局部计数，
     * 这样单站重试、跳过已签站点、地区不可用等情况都能得到正确结论。
     */
    public static void notifySummary(Context ctx, boolean automatic) {
        SigninStore store = new SigninStore(ctx);
        SharedPreferences p = ctx.getSharedPreferences("signin", Context.MODE_PRIVATE);
        List<String> rows = new ArrayList<>();
        List<String> failedHosts = new ArrayList<>();
        List<String> needLoginNames = new ArrayList<>();
        List<String> needLoginHosts = new ArrayList<>();
        List<String> regionNames = new ArrayList<>();
        int enabledCount = 0, doneCount = 0;
        for (String[] st : SITES) {
            String host = st[0], name = st[1];
            if (!p.getBoolean("site_enabled_" + host, true)) continue;
            enabledCount++;
            SigninStore.Entry e = store.latest(host);
            if (e == null) continue;
            String s = e.status == null ? "" : e.status;
            if ("SUCCESS".equals(s)) {
                doneCount++;
                rows.add(name + " · 签到成功" + (e.delta > 0 ? " +" + MainActivity.prettyNum(e, e.delta) : ""));
            } else if ("ALREADY".equals(s)) {
                doneCount++;
                rows.add(name + " · 今日早签过");
            } else if ("EXPIRED".equals(s) || "NO_TOKEN".equals(s)) {
                needLoginNames.add(name);
                needLoginHosts.add(host);
                rows.add(name + " · 登录失效，需重新登录");
            } else if ("REGION".equals(s)) {
                regionNames.add(name);
                rows.add(name + " · 当前地区不可用");
            } else if ("FAIL".equals(s)) {
                failedHosts.add(host);
                rows.add(name + " · 失败：" + shortReason(e.detail));
            }
        }
        SigninNotify.notifyResult(ctx, doneCount, enabledCount, rows, failedHosts,
                needLoginNames, needLoginHosts, regionNames, automatic);
        if (needLoginHosts.isEmpty()) SigninNotify.clearAlert(ctx);
        else SigninNotify.notifyNeedLogin(ctx, needLoginHosts);
        // 回写首页「自动签到」卡片状态（重试成功后卡片不再显示旧的失败）
        String state, detail;
        if (enabledCount == 0) { state = "SKIPPED"; detail = "没有启用的站点"; }
        else if (failedHosts.isEmpty() && needLoginHosts.isEmpty() && regionNames.isEmpty()
                && doneCount >= enabledCount) {
            state = "SUCCESS"; detail = "签到完成：已完成 " + doneCount + "/" + enabledCount + " 个";
        } else if (doneCount == 0) {
            state = "FAIL"; detail = "签到完成：已完成 0/" + enabledCount + " 个";
        } else {
            state = "PARTIAL"; detail = "签到完成：已完成 " + doneCount + "/" + enabledCount + " 个";
        }
        StringBuilder tail = new StringBuilder();
        if (!failedHosts.isEmpty()) tail.append("，失败 ").append(failedHosts.size()).append(" 个");
        if (!needLoginHosts.isEmpty()) tail.append("，").append(needLoginHosts.size()).append(" 个需重新登录");
        if (!regionNames.isEmpty()) tail.append("，").append(regionNames.size()).append(" 个地区不可用");
        if (tail.length() > 0) detail = detail + tail;
        ctx.getSharedPreferences("signin", Context.MODE_PRIVATE).edit()
                .putString("auto_last_state", state)
                .putString("auto_last_detail", detail)
                .putLong("auto_last_finished", System.currentTimeMillis()).apply();
    }
    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private static String trimNum(double v) {
        if (v == Math.floor(v) && !Double.isInfinite(v)) {
            return String.valueOf((long) v);
        }
        return String.format(java.util.Locale.US, "%.2f", v);
    }

    /** 通知用的一句话原因，太长会撑爆通知正文。 */
    private static String shortReason(String detail) {
        if (detail == null || detail.isEmpty()) return "未知原因";
        if (detail.contains("Token has expired") || detail.contains("TOKEN_EXPIRED")
                || detail.contains("登录已过期")) return "登录已过期";
        if (detail.contains("余额已经有") || detail.contains("余额已达")) return "余额已达上限";
        String t = detail.trim();
        if (t.startsWith("{")) {
            try {
                JSONObject o = new JSONObject(t);
                if (o.has("message")) t = o.optString("message");
                else if (o.has("reason")) t = o.optString("reason");
            } catch (Throwable ignored) {
            }
        }
        if (t.contains(" ")) t = t.substring(t.indexOf(' ') + 1);
        t = t.replaceAll("[\\r\\n]+", " ").trim();
        return t.length() > 24 ? t.substring(0, 24) + "…" : (t.isEmpty() ? "未知原因" : t);
    }

    /** 查 /auth/me 拿余额；失败返回 -1。 */
    private double extractBalance(String body) {
        try {
            JSONObject o = new JSONObject(body);
            if (o.has("balance")) return o.optDouble("balance", -1);
            JSONObject data = o.optJSONObject("data");
            if (data != null) {
                if (data.has("balance")) return data.optDouble("balance", -1);
                if (data.has("available_balance")) return data.optDouble("available_balance", -1);
                if (data.has("available")) return data.optDouble("available", -1);
            }
        } catch (Throwable ignored) {}
        return -1;
    }

    private double fetchBalance(String meEndpoint, String token) {
        try {
            String body = httpGet(meEndpoint, token);
            return extractBalance(body);
        } catch (Throwable e) {
            Log.w(TAG, "fetchBalance failed: " + e);
        }
        return -1;
    }

    /** 方舟Ai /api/v1/user/points：checkin.today_reward > 0 表示今日已签并给出到账积分。 */
    private double arcadeReward(String body) {
        try {
            JSONObject o = new JSONObject(body);
            JSONObject data = o.optJSONObject("data");
            if (data == null) data = o;
            JSONObject c = data.optJSONObject("checkin");
            return c == null ? -1 : c.optDouble("today_reward", -1);
        } catch (Throwable e) {
            return -1;
        }
    }

    /** 明珠Ai /campaign/api/status：today_checked 表示今天是否已签。 */
    private boolean mzCheckedIn(String body) {
        try {
            JSONObject o = new JSONObject(body);
            return o.optBoolean("today_checked", false);
        } catch (Throwable e) {
            return body.contains("\"today_checked\":true");
        }
    }

    /** 明珠Ai 连签天数文案。 */
    private String mzStreakText(String body) {
        try {
            int streak = new JSONObject(body).optInt("streak", 0);
            return streak > 0 ? "（连签 " + streak + " 天）" : "";
        } catch (Throwable e) {
            return "";
        }
    }

    /** Token 数转好读的中文：整亿显示为「1 亿」，其它原样。 */
    private String mzTokensText(double tokens) {
        if (tokens >= 100000000.0 && tokens % 100000000.0 == 0) {
            return trimNum(tokens / 100000000.0) + " 亿";
        }
        return trimNum(tokens);
    }

    /** 明珠Ai 签到接口归类。 */
    private String classifyMz(String resp) {
        if (resp.startsWith("401") || resp.contains("请先登录")
                || resp.contains("Unauthorized")) return "EXPIRED";
        if (resp.contains("今日已签到") || resp.contains("已经签到")
                || resp.contains("already")) return "ALREADY";
        if (resp.startsWith("200")) return "SUCCESS";
        return "FAIL";
    }

    /** JarvisAI /perks/api/status：checkin.done 表示今天是否已签。 */
    private boolean jarvisCheckedIn(String body) {
        try {
            JSONObject o = new JSONObject(body);
            JSONObject c = o.optJSONObject("checkin");
            return c != null && c.optBoolean("done", false);
        } catch (Throwable e) {
            return body.contains("\"done\":true");
        }
    }

    /** JarvisAI 签到响应里的到账金额。 */
    private double jarvisDelta(String resp) {
        try {
            JSONObject o = new JSONObject(resp);
            if (o.has("amount")) return o.optDouble("amount", -1);
        } catch (Throwable ignored) {}
        return -1;
    }

    private String jarvisAmount(String resp) {
        try {
            JSONObject o = new JSONObject(resp);
            if (o.optBoolean("capped", false) && o.optDouble("amount", 0) <= 0) {
                return "签到额度已达上限 $" + o.optString("cap");
            }
            if (o.has("amount")) return "已到账 $" + o.optString("amount");
        } catch (Throwable ignored) {}
        return "今日已确认签到";
    }

    private String httpGet(String endpoint, String token) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(endpoint).openConnection();
        c.setRequestMethod("GET");
        c.setConnectTimeout(10000);
        c.setReadTimeout(10000);
        c.setRequestProperty("User-Agent", UA);
        c.setRequestProperty("Authorization", "Bearer " + token);
        c.setRequestProperty("Accept", "application/json");
        int code = c.getResponseCode();
        InputStream is = (code >= 200 && code < 300) ? c.getInputStream() : c.getErrorStream();
        return readAll(is);
    }

    private void broadcastResult(String host, String status,
                                 double balance, double delta, String detail) {
        try {
            ctx.sendBroadcast(new Intent(ACTION_RESULT)
                    .setPackage(ctx.getPackageName())
                    .putExtra("host", host)
                    .putExtra("status", status)
                    .putExtra("balance", balance)
                    .putExtra("delta", delta)
                    .putExtra("detail", detail));
        } catch (Throwable e) {
            Log.w(TAG, "broadcast failed: " + e);
        }
    }

    /** 先看 prefs，没有再直接从 WebView 的 leveldb 里挖。 */
    private String resolveToken(String host) {
        String fromPrefs = getToken(host);
        if (!fromPrefs.isEmpty()) {
            Log.d(TAG, "token from prefs for " + host);
            return fromPrefs;
        }
        String fromDb = readTokenFromLevelDb(host);
        if (fromDb != null && !fromDb.isEmpty()) {
            saveToken(host, fromDb);
            Log.d(TAG, "token from leveldb for " + host);
            return fromDb;
        }
        return "";
    }

    private String readTokenFromLevelDb(String host) {
        File dir = new File(ctx.getFilesDir().getParent(),
                "app_webview/Default/Local Storage/leveldb");
        File[] files = dir.listFiles();
        if (files == null || files.length == 0) return "";
        Arrays.sort(files, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return Long.compare(b.lastModified(), a.lastModified());
            }
        });
        final String marker = "_https://" + host + "\u0000\u0001auth_token";
        for (File f : files) {
            if (!f.isFile()) continue;
            if (!(f.getName().endsWith(".log") || f.getName().endsWith(".ldb"))) continue;
            try {
                byte[] data = readAllBytes(f);
                if (data.length == 0) continue;
                String text = new String(data, StandardCharsets.ISO_8859_1);
                int idx = text.lastIndexOf(marker);
                if (idx < 0) continue;
                int from = idx + marker.length();
                int to = Math.min(text.length(), from + 1200);
                Matcher m = JWT.matcher(text.substring(from, to));
                if (m.find()) return m.group();
            } catch (Throwable e) {
                Log.w(TAG, "read " + f.getName() + " failed: " + e);
            }
        }
        return "";
    }

    /** 从 WebView 的 local storage 里挖 refresh_token（老版本只存了 auth_token，需要补一次）。 */
    private String readRefreshFromLevelDb(String host) {
        File dir = new File(ctx.getFilesDir().getParent(),
                "app_webview/Default/Local Storage/leveldb");
        File[] files = dir.listFiles();
        if (files == null || files.length == 0) return "";
        Arrays.sort(files, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return Long.compare(b.lastModified(), a.lastModified());
            }
        });
        final String marker = "_https://" + host + "\u0000\u0001refresh_token";
        final Pattern RT = Pattern.compile("rt_[0-9a-f]{20,}");
        for (File f : files) {
            if (!f.isFile()) continue;
            if (!(f.getName().endsWith(".log") || f.getName().endsWith(".ldb"))) continue;
            try {
                byte[] data = readAllBytes(f);
                if (data.length == 0) continue;
                String text = new String(data, StandardCharsets.ISO_8859_1);
                int idx = text.length();
                while (true) {
                    idx = text.lastIndexOf(marker, idx - 1);
                    if (idx < 0) break;
                    int from = idx + marker.length();
                    int to = Math.min(text.length(), from + 200);
                    Matcher m = RT.matcher(text.substring(from, to));
                    if (m.find()) return m.group();
                }
            } catch (Throwable e) {
                Log.w(TAG, "read refresh from " + f.getName() + " failed: " + e);
            }
        }
        return "";
    }

    private static byte[] readAllBytes(File f) throws Exception {
        try (InputStream is = new FileInputStream(f)) {
            byte[] buf = new byte[(int) Math.min(f.length(), 4 * 1024 * 1024)];
            int n = 0, r;
            while (n < buf.length && (r = is.read(buf, n, buf.length - n)) > 0) n += r;
            return n == buf.length ? buf : Arrays.copyOf(buf, n);
        }
    }

    private String postCheckin(String endpoint, String token) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(endpoint).openConnection();
        c.setRequestMethod("POST");
        c.setConnectTimeout(10000);
        c.setReadTimeout(10000);
        c.setRequestProperty("User-Agent", UA);
        c.setRequestProperty("Authorization", "Bearer " + token);
        c.setRequestProperty("Content-Type", "application/json");
        c.setRequestProperty("Accept", "application/json");
        c.setDoOutput(true);
        c.getOutputStream().write(new byte[0]);
        int code = c.getResponseCode();
        InputStream is = (code >= 200 && code < 300) ? c.getInputStream() : c.getErrorStream();
        return code + " " + readAll(is);
    }

    /** 归类状态。 */
    private String classify(String resp) {
        String body = resp.contains(" ") ? resp.substring(resp.indexOf(' ') + 1) : resp;
        if (body.contains("\"code\":0")) return "SUCCESS";
        if (body.contains("409") || body.contains("ALREADY")
                || body.contains("already checked")) return "ALREADY";
        if (body.contains("INVALID_TOKEN") || body.contains("Unauthorized")
                || body.contains("401")) return "EXPIRED";
        if (body.contains("region_unavailable")) return "REGION";
        return "FAIL";
    }

    /** 从响应里提取一句可读消息。 */
    private boolean openMindsClaimed(String body) {
        try {
            JSONObject o = new JSONObject(body);
            JSONObject data = o.optJSONObject("data");
            return o.optBoolean("claimed_today", false)
                    || o.optBoolean("claimedToday", false)
                    || (data != null && (data.optBoolean("claimed_today", false)
                    || data.optBoolean("claimedToday", false)));
        } catch (Throwable e) {
            return body.contains("\"claimed_today\":true");
        }
    }

    private String openMindsAmount(String resp) {
        try {
            JSONObject o = new JSONObject(resp);
            if (o.has("amount")) return "已领取 $" + o.optString("amount");
            if (o.has("data") && o.optJSONObject("data") != null
                    && o.optJSONObject("data").has("amount")) {
                return "已领取 $" + o.optJSONObject("data").optString("amount");
            }
        } catch (Throwable ignored) {}
        return "今日已确认领取";
    }

    private boolean omniCheckedIn(String body) {
        try {
            JSONObject o = new JSONObject(body);
            return o.optBoolean("checked_in", false)
                    || (o.has("data") && o.optJSONObject("data") != null
                    && o.optJSONObject("data").optBoolean("checked_in", false));
        } catch (Throwable e) {
            return body.contains("\"checked_in\":true");
        }
    }

    private String omniAmount(String resp) {
        try {
            JSONObject o = new JSONObject(resp);
            if (o.has("amount")) return "已到账 $" + o.optString("amount");
            if (o.has("data") && o.optJSONObject("data") != null
                    && o.optJSONObject("data").has("amount")) {
                return "已到账 $" + o.optJSONObject("data").optString("amount");
            }
        } catch (Throwable ignored) {}
        return "今日已确认签到";
    }

    private String classifyOmni(String resp) {
        if (resp.contains("\"amount\"")) return "SUCCESS";
        if (resp.contains("409") || resp.contains("今日已签到") || resp.contains("already")) return "ALREADY";
        if (resp.contains("401") || resp.contains("登录已过期") || resp.contains("Unauthorized")) return "EXPIRED";
        if (resp.contains("region_unavailable")) return "REGION";
        return "FAIL";
    }

    private String classifyOpenMinds(String resp) {
        if (openMindsClaimed(resp)) return "ALREADY";
        if (resp.contains("\"amount\"") || resp.contains("\"code\":0")) return "SUCCESS";
        if (resp.contains("401") || resp.contains("登录已过期") || resp.contains("Unauthorized")) return "EXPIRED";
        if (resp.contains("already") || resp.contains("今日已领") || resp.contains("claimed")) return "ALREADY";
        return "FAIL";
    }

    private String shortMsg(String resp) {
        try {
            String body = resp.contains(" ") ? resp.substring(resp.indexOf(' ') + 1) : resp;
            JSONObject o = new JSONObject(body);
            if (o.has("message")) return o.optString("message");
            if (o.has("reason")) return o.optString("reason");
            return body.length() > 120 ? body.substring(0, 120) : body;
        } catch (Throwable e) {
            return resp.length() > 120 ? resp.substring(0, 120) : resp;
        }
    }

    private static String readAll(InputStream is) throws Exception {
        if (is == null) return "";
        BufferedReader r = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = r.readLine()) != null) sb.append(line);
        return sb.toString();
    }

    private SharedPreferences prefs() {
        return ctx.getSharedPreferences("signin", Context.MODE_PRIVATE);
    }

    private String getToken(String host) {
        String t = prefs().getString("token_" + host, "");
        if (t == null || t.isEmpty() || "null".equals(t)) return "";
        return t;
    }

    private void saveToken(String host, String token) {
        prefs().edit().putString("token_" + host, token).apply();
    }
}
