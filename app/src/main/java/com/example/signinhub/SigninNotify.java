package io.github.sol01st.dailycheckin;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;

/**
 * 签到结果通知。
 *
 * 两种通知：
 *  - 汇总通知（每次签到结束）：今天完成了几个 / 失败了几个 / 需要重新登录几个，
 *    可展开看每个站点的明细，带「重试失败项」。
 *  - 登录失效提醒（有站点登录失效）：单独一条，带该站的「去登录」直达按钮。
 *
 * 用词：只保留「已完成」，不再区分「成功」和「已签」——对用户来说二者都是
 * "今天这个站已经签完了"，区分只会让人困惑。明细里才说明是这次刚签到还是今天早签过。
 */
public final class SigninNotify {
    private static final String TAG = "SigninNotify";
    private static final String CH_RESULT = "signin_result";
    private static final String CH_ALERT = "signin_alert";
    public static final int ID_RESULT = 2001;
    public static final int ID_ALERT = 2002;

    /** 动作：重试失败的站点 */
    public static final String ACTION_RETRY = "io.github.sol01st.dailycheckin.RETRY";
    /** 动作：打开 App */
    public static final String ACTION_OPEN = "io.github.sol01st.dailycheckin.OPEN";

    private SigninNotify() {}

    private static NotificationManager nm(Context c) {
        return (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
    }

    private static void ensureChannels(Context c) {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager m = nm(c);
        if (m == null) return;
        if (m.getNotificationChannel(CH_RESULT) == null) {
            NotificationChannel ch = new NotificationChannel(
                    CH_RESULT, "签到结果", NotificationManager.IMPORTANCE_DEFAULT);
            ch.setShowBadge(true);
            ch.enableVibration(false);
            ch.setSound(null, null);
            m.createNotificationChannel(ch);
        }
        if (m.getNotificationChannel(CH_ALERT) == null) {
            NotificationChannel ch = new NotificationChannel(
                    CH_ALERT, "登录失效提醒", NotificationManager.IMPORTANCE_HIGH);
            ch.setShowBadge(true);
            m.createNotificationChannel(ch);
        }
    }

    private static PendingIntent openApp(Context c) {
        Intent i = new Intent(c, MainActivity.class)
                .setAction(ACTION_OPEN)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return PendingIntent.getActivity(c, 0, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /**
     * 发送一次签到的汇总结果。
     *
     * @param rows   每行明细，形如「ApiFuli · 签到成功」
     * @param failed 失败站点 host
     * @param needLogin 登录失效站点显示名
     */
    public static void notifyResult(Context c, int done, int total,
                                    List<String> rows, List<String> failed,
                                    List<String> needLogin, List<String> needLoginHosts,
                                    List<String> region, boolean automatic) {
        try {
            ensureChannels(c);
            NotificationManager m = nm(c);
            if (m == null) return;
            if (region == null) region = new ArrayList<>();
            if (failed == null) failed = new ArrayList<>();
            if (needLogin == null) needLogin = new ArrayList<>();

            String prefix = automatic ? "自动签到完成" : "签到完成";
            StringBuilder t = new StringBuilder(prefix);
            if (!failed.isEmpty()) t.append(" · ").append(failed.size()).append(" 个失败");
            if (!needLogin.isEmpty()) t.append(" · ").append(needLogin.size()).append(" 个需要重新登录");
            if (!region.isEmpty()) t.append(" · ").append(region.size()).append(" 个地区不可用");
            if (failed.isEmpty() && needLogin.isEmpty() && region.isEmpty()) {
                t.append(" · 今日全部完成");
            }
            String title = t.toString();
            StringBuilder sb = new StringBuilder();
            sb.append("今日 ").append(done).append("/").append(total).append(" 已完成");
            if (!failed.isEmpty()) sb.append(" · 失败 ").append(failed.size());
            if (!needLogin.isEmpty()) sb.append(" · 待登录 ").append(needLogin.size());
            if (!region.isEmpty()) sb.append(" · 地区不可用 ").append(region.size());

            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(c, CH_RESULT)
                    : new Notification.Builder(c);
            b.setSmallIcon(R.drawable.ic_stat_signin)
                    .setContentTitle(title)
                    .setContentText(sb.toString())
                    .setStyle(new Notification.BigTextStyle().bigText(buildDetail(sb.toString(), rows)))
                    .setContentIntent(openApp(c))
                    .setAutoCancel(true)
                    .setWhen(System.currentTimeMillis())
                    .setShowWhen(true);
            if (Build.VERSION.SDK_INT < 26) {
                b.setPriority(Notification.PRIORITY_DEFAULT);
            }

            // 需要重新登录的站点：每个站给一个「去登录」直达按钮（最多 3 个，避免通知被刷太长）
            if (needLoginHosts != null) {
                int n = 0;
                for (String h : needLoginHosts) {
                    if (n++ >= 3) break;
                    Intent li = new Intent(c, WebActivity.class)
                            .putExtra("url", MainActivity.loginUrlOf(h))
                            .putExtra("mode", "relogin")
                            .putExtra("host", h)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    PendingIntent lp = PendingIntent.getActivity(c, 100 + n, li,
                            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
                    b.addAction(new Notification.Action.Builder(
                            Icon.createWithResource(c, R.drawable.ic_stat_alert),
                            "登录 " + MainActivity.nameOf(h), lp).build());
                }
            }

            List<String> retry = new ArrayList<>();
            retry.addAll(failed);
            if (!retry.isEmpty()) {
                Intent ri = new Intent(c, SigninService.class)
                        .setAction(ACTION_RETRY)
                        .putExtra("retry_hosts", retry.toArray(new String[0]));
                PendingIntent rp = PendingIntent.getForegroundService(c, 1, ri,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
                b.addAction(new Notification.Action.Builder(
                        Icon.createWithResource(c, R.drawable.ic_stat_retry),
                        "重试失败项（" + retry.size() + "）", rp).build());
            }

            m.notify(ID_RESULT, b.build());
        } catch (Throwable e) {
            Log.w(TAG, "notifyResult failed: " + e);
        }
    }

    private static String buildDetail(String summary, List<String> rows) {
        StringBuilder sb = new StringBuilder(summary);
        for (String r : rows) sb.append('\n').append(r);
        return sb.toString();
    }

    /** 登录失效提醒：单独一条高优先级通知，带「去登录」直达按钮。 */
    public static void notifyNeedLogin(Context c, List<String> hosts) {
        if (hosts == null || hosts.isEmpty()) return;
        try {
            ensureChannels(c);
            NotificationManager m = nm(c);
            if (m == null) return;
            StringBuilder names = new StringBuilder();
            for (String h : hosts) {
                if (names.length() > 0) names.append('、');
                names.append(MainActivity.nameOf(h));
            }
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(c, CH_ALERT)
                    : new Notification.Builder(c);
            b.setSmallIcon(R.drawable.ic_stat_alert)
                    .setContentTitle(hosts.size() + " 个站点登录已失效")
                    .setContentText(names + " 无法签到，点下面的按钮重新登录")
                    .setStyle(new Notification.BigTextStyle()
                            .bigText(names + " 无法签到。点对应的「登录」按钮，"
                                    + "重新登录一次就会恢复，之后令牌会自动续期。"))
                    .setContentIntent(openApp(c))
                    .setAutoCancel(true)
                    .setWhen(System.currentTimeMillis());
            if (Build.VERSION.SDK_INT < 26) {
                b.setPriority(Notification.PRIORITY_HIGH);
            }
            int n = 0;
            for (String h : hosts) {
                if (n >= 3) break;
                n++;
                Intent li = new Intent(c, WebActivity.class)
                        .putExtra("url", MainActivity.loginUrlOf(h))
                        .putExtra("mode", "relogin")
                        .putExtra("host", h)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                PendingIntent lp = PendingIntent.getActivity(c, 200 + n, li,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
                b.addAction(new Notification.Action.Builder(
                        Icon.createWithResource(c, R.drawable.ic_stat_alert),
                        "登录 " + MainActivity.nameOf(h), lp).build());
            }
            m.notify(ID_ALERT, b.build());
        } catch (Throwable e) {
            Log.w(TAG, "notifyNeedLogin failed: " + e);
        }
    }

    /** 全部顺利时清掉旧的失效提醒，避免红点一直挂着。 */
    public static void clearAlert(Context c) {
        try {
            NotificationManager m = nm(c);
            if (m != null) m.cancel(ID_ALERT);
        } catch (Throwable ignored) {}
    }
}