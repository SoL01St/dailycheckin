package io.github.sol01st.dailycheckin;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/** 重启后按用户设置恢复每日自动签到，不修改开关状态。 */
public class BootReceiver extends BroadcastReceiver {
    private static final String TAG = "AutoSignin";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) return;
        android.content.SharedPreferences p = context.getSharedPreferences("signin", Context.MODE_PRIVATE);
        if (p.getBoolean("auto_enabled", false)) {
            WorkScheduler.schedule(context, p.getInt("auto_hour", 9), p.getInt("auto_minute", 0));
            Log.i(TAG, "boot: automatic signin rescheduled at "
                    + p.getInt("auto_hour", 9) + ":" + p.getInt("auto_minute", 0));
        } else {
            Log.i(TAG, "boot: automatic signin remains disabled");
        }
    }
}
