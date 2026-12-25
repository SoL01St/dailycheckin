package io.github.sol01st.dailycheckin;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;

import androidx.work.Constraints;
import androidx.work.ExistingWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkManager;

import java.util.Calendar;
import java.util.concurrent.TimeUnit;

/**
 * 每日自动签到调度（WorkManager）。
 *
 * 用一次性任务 + 首次延迟排到下一个设定时刻，
 * Worker 执行完会重新排下一天，因此不需要精确闹钟权限。
 */
public final class WorkScheduler {
    public static final String WORK_NAME = "daily_signin_work";
    private WorkScheduler() {}

    public static void schedule(Context context, int hourOfDay, int minute) {
        cancelLegacyAlarm(context);
        try {
            Calendar now = Calendar.getInstance();
            Calendar target = Calendar.getInstance();
            target.set(Calendar.HOUR_OF_DAY, hourOfDay);
            target.set(Calendar.MINUTE, minute);
            target.set(Calendar.SECOND, 0);
            target.set(Calendar.MILLISECOND, 0);
            if (!target.after(now)) target.add(Calendar.DAY_OF_YEAR, 1);
            long delay = target.getTimeInMillis() - now.getTimeInMillis();

            Constraints constraints = new Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build();
            OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(SigninWorker.class)
                    .setInitialDelay(delay, TimeUnit.MILLISECONDS)
                    .setConstraints(constraints)
                    .addTag(WORK_NAME)
                    .build();
            WorkManager.getInstance(context.getApplicationContext())
                    .enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.REPLACE, request);
        } catch (Throwable e) {
            android.util.Log.w("WorkScheduler", "schedule failed: " + e);
        }
    }

    /**
     * 清理旧版本遗留的 AlarmManager 闹钟。
     *
     * 旧版用 setInexactRepeating，PendingIntent 指向已删除的 AutoSigninReceiver，
     * 留着会每天触发一次无效广播。这里按相同 requestCode/action/component 取消。
     */
    private static void cancelLegacyAlarm(Context context) {
        try {
            Intent i = new Intent("io.github.sol01st.dailycheckin.AUTO_SIGNIN");
            i.setClassName(context.getPackageName(),
                    "io.github.sol01st.dailycheckin.AutoSigninReceiver");
            PendingIntent pi = PendingIntent.getBroadcast(context, 9001, i,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
            if (am != null) am.cancel(pi);
        } catch (Throwable e) {
            android.util.Log.w("WorkScheduler", "cancel legacy alarm failed: " + e);
        }
    }

    /**
     * 自愈：开关开着但任务丢了（进程被杀/被系统清理）时补排一次。
     * 阻塞调用，别放主线程。
     */
    public static void ensureScheduled(Context ctx) {
        android.content.SharedPreferences p = ctx.getSharedPreferences("signin", Context.MODE_PRIVATE);
        if (!p.getBoolean("auto_enabled", false)) return;
        try {
            java.util.List<androidx.work.WorkInfo> infos =
                    WorkManager.getInstance(ctx.getApplicationContext())
                            .getWorkInfosForUniqueWork(WORK_NAME).get();
            boolean active = false;
            for (androidx.work.WorkInfo i : infos) if (!i.getState().isFinished()) { active = true; break; }
            if (!active) schedule(ctx, p.getInt("auto_hour", 9), p.getInt("auto_minute", 0));
        } catch (Throwable e) {
            android.util.Log.w("WorkScheduler", "ensureScheduled failed: " + e);
        }
    }

    public static void cancel(Context context) {
        try {
            WorkManager.getInstance(context.getApplicationContext()).cancelUniqueWork(WORK_NAME);
        } catch (Throwable e) {
            android.util.Log.w("WorkScheduler", "cancel failed: " + e);
        }
    }

    /** 供界面显示：下次计划时间。 */
    public static String nextRunText(Context context) {
        android.content.SharedPreferences p = context.getSharedPreferences("signin", Context.MODE_PRIVATE);
        return String.format(java.util.Locale.getDefault(), "%02d:%02d",
                p.getInt("auto_hour", 9), p.getInt("auto_minute", 0));
    }
}
