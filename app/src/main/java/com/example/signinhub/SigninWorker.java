package io.github.sol01st.dailycheckin;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

/**
 * 每日自动签到任务。
 *
 * 由 WorkManager 在后台调度，不依赖精确闹钟权限；
 * 执行完立刻排下一天，形成每日循环。
 */
public class SigninWorker extends Worker {
    private static final String TAG = "SigninWorker";
    private static final String PREFS = "signin";

    public SigninWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
    }

    @NonNull
    @Override
    public Result doWork() {
        Context ctx = getApplicationContext();
        android.content.SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        boolean enabled = p.getBoolean("auto_enabled", false);
        if (!enabled) {
            Log.i(TAG, "automatic signin disabled, skip");
            return Result.success();
        }
        long now = System.currentTimeMillis();
        p.edit().putLong("auto_last_trigger", now)
                .putString("auto_last_state", "RUNNING")
                .putString("auto_last_detail", "自动签到已触发").apply();
        Log.i(TAG, "automatic signin triggered at " + now);
        // 令牌续期交给 SigninEngine 内部直接调 /auth/refresh 完成（纯 HTTP，可靠且快）。
        // 不再启动隐藏 WebView 让前端 JS 去换——那条路依赖页面加载和 JS 时序，经常跑不完，
        // 正是"隔几天就登录失效"的老根因。
        try {
            new SigninEngine(ctx).execute(null, true, null);
        } catch (Throwable e) {
            Log.e(TAG, "automatic signin failed", e);
            p.edit().putString("auto_last_state", "FAIL")
                    .putString("auto_last_detail", "自动签到失败：" + e.getClass().getSimpleName())
                    .putLong("auto_last_finished", System.currentTimeMillis()).apply();
        }
        // 无论成败都排下一天，避免一次失败后彻底断链
        WorkScheduler.schedule(ctx, p.getInt("auto_hour", 9), p.getInt("auto_minute", 0));
        return Result.success();
    }
}
