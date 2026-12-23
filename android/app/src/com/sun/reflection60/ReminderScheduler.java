package com.sun.reflection60;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import org.json.JSONObject;

import java.util.Calendar;
import java.util.List;

public final class ReminderScheduler {
    public static final String ACTION_REMINDER = "com.sun.reflection60.REMINDER";
    public static final String EXTRA_INDEX = "index";
    public static final String EXTRA_HM = "hm";
    public static final String EXTRA_TEXT = "text";

    private ReminderScheduler() {}

    public static void scheduleAll(Context ctx) {
        JSONObject cfg = GuardConfig.load(ctx);
        List<String[]> list = GuardConfig.parsedReminders(cfg);
        // Cancel previously scheduled slots first so removed reminders don't keep firing.
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am != null) {
            Intent base = new Intent(ctx, ReminderReceiver.class);
            base.setAction(ACTION_REMINDER);
            int flags = PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_IMMUTABLE;
            for (int i = 0; i < 128; i++) {
                try {
                    PendingIntent old = PendingIntent.getBroadcast(ctx, 5000 + i, base, flags);
                    if (old != null) {
                        am.cancel(old);
                        old.cancel();
                    }
                } catch (Exception ignored) { }
            }
        }
        for (String[] item : list) {
            int index;
            try { index = Integer.parseInt(item[0]); } catch (Exception e) { continue; }
            if (index < 0 || index >= 128) continue;
            scheduleOne(ctx, index, item[1], item[2]);
        }
    }

    public static void scheduleOne(Context ctx, int index, String hm, String text) {
        Integer minutes = RestWindows.parseHm(hm);
        if (minutes == null) return;
        Calendar cal = Calendar.getInstance();
        cal.set(Calendar.HOUR_OF_DAY, minutes / 60);
        cal.set(Calendar.MINUTE, minutes % 60);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        if (cal.getTimeInMillis() <= System.currentTimeMillis() + 1000L) {
            cal.add(Calendar.DAY_OF_YEAR, 1);
        }
        Intent intent = new Intent(ctx, ReminderReceiver.class);
        intent.setAction(ACTION_REMINDER);
        intent.putExtra(EXTRA_INDEX, index);
        intent.putExtra(EXTRA_HM, hm);
        intent.putExtra(EXTRA_TEXT, text);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        PendingIntent pi = PendingIntent.getBroadcast(ctx, 5000 + index, intent, flags);
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        long trigger = cal.getTimeInMillis();
        try {
            if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, pi);
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, pi);
            }
        } catch (SecurityException e) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, pi);
        }
    }
}
