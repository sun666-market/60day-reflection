package com.sun.reflection60;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import org.json.JSONObject;

public final class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent == null ? "" : String.valueOf(intent.getAction());
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)
                && !Intent.ACTION_TIME_CHANGED.equals(action)
                && !Intent.ACTION_TIMEZONE_CHANGED.equals(action)) {
            return;
        }
        try {
            ReminderScheduler.scheduleAll(context);
            boolean canStartService = Intent.ACTION_BOOT_COMPLETED.equals(action)
                    || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action);
            if (canStartService) {
                JSONObject cfg = GuardConfig.load(context);
                if (cfg.optBoolean("enabled", false)) {
                    Intent svc = new Intent(context, GuardService.class);
                    if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(svc);
                    else context.startService(svc);
                }
            }
        } catch (Exception ignored) { }
    }
}
