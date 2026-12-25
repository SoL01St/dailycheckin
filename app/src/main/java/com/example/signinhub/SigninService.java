package io.github.sol01st.dailycheckin;

import android.app.Service;
import android.content.Intent;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;

/**
 * 前台静默签到 Service（手动触发时使用）。
 *
 * 实际签到逻辑在 SigninEngine 里，与 WorkManager 自动签到共用。
 */
public class SigninService extends Service {
    private static final String TAG = "SigninService";
    private static final int NOTI_ID = 1001;
    private static final String CHANNEL_ID = "signin_bg";
    private static final String PREFS = "signin";
    private static final String KEY_AUTO_STATE = "auto_last_state";
    private static final String KEY_AUTO_DETAIL = "auto_last_detail";
    private static final String KEY_AUTO_FINISHED = "auto_last_finished";

    /** 广播：每完成一个站点发一次。 */
    public static final String ACTION_RESULT = "io.github.sol01st.dailycheckin.RESULT";
    /** 广播：全部完成。 */
    public static final String ACTION_DONE = "io.github.sol01st.dailycheckin.DONE";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean done = false;

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            startForeground(NOTI_ID, buildQuietNotification());
        } catch (Throwable e) {
            Log.w(TAG, "startForeground failed: " + e);
        }

        final boolean automatic = intent != null && intent.getBooleanExtra("auto_signin", false);
        final String single = intent != null ? intent.getStringExtra("host") : null;
        final String[] retryHosts = intent != null
                ? intent.getStringArrayExtra("retry_hosts") : null;

        if (automatic) {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putString(KEY_AUTO_STATE, "RUNNING")
                    .putString(KEY_AUTO_DETAIL, "正在执行自动签到")
                    .apply();
        }

        new Thread(() -> {
            try {
                if (retryHosts != null && retryHosts.length > 0) {
                    // 通知里的「重试失败项」：逐个站点静默重试，最后统一发一条汇总通知
                    SigninEngine engine = new SigninEngine(getApplicationContext());
                    for (String host : retryHosts) {
                        engine.execute(host, false, null, false);
                    }
                    try { SigninEngine.notifySummary(getApplicationContext(), false); } catch (Throwable ignored) {}
                } else {
                    new SigninEngine(getApplicationContext()).execute(single, automatic, () ->
                            handler.post(this::cleanup));
                    return;
                }
            } catch (Throwable e) {
                Log.e(TAG, "signin failed", e);
                if (automatic) {
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                            .putString(KEY_AUTO_STATE, "FAIL")
                            .putString(KEY_AUTO_DETAIL, "自动签到失败：" + e.getClass().getSimpleName())
                            .putLong(KEY_AUTO_FINISHED, System.currentTimeMillis()).apply();
                }
            }
            handler.post(this::cleanup);
        }).start();
        return START_NOT_STICKY;
    }

    private android.app.Notification buildQuietNotification() {
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            android.app.NotificationManager nm =
                    (android.app.NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null && nm.getNotificationChannel(CHANNEL_ID) == null) {
                android.app.NotificationChannel ch = new android.app.NotificationChannel(
                        CHANNEL_ID, "签到", android.app.NotificationManager.IMPORTANCE_MIN);
                ch.setShowBadge(false);
                ch.enableVibration(false);
                ch.setSound(null, null);
                nm.createNotificationChannel(ch);
            }
        }
        android.app.Notification.Builder b = (android.os.Build.VERSION.SDK_INT >= 26)
                ? new android.app.Notification.Builder(this, CHANNEL_ID)
                : new android.app.Notification.Builder(this);
        return b.setContentTitle("正在签到")
                .setContentText("后台静默签到中…")
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setPriority(android.app.Notification.PRIORITY_MIN)
                .setOngoing(true)
                .build();
    }

    private void cleanup() {
        if (done) return;
        done = true;
        try { stopForeground(true); } catch (Throwable ignored) {}
        stopSelf();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
