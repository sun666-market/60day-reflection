package com.sun.reflection60;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public final class ReminderReceiver extends BroadcastReceiver {
    public static final String CHANNEL_REMINDERS = "reminders";

    @Override
    public void onReceive(Context context, Intent intent) {
        String hm = intent == null ? null : intent.getStringExtra(ReminderScheduler.EXTRA_HM);
        String text = intent == null ? null : intent.getStringExtra(ReminderScheduler.EXTRA_TEXT);
        int index = intent == null ? 0 : intent.getIntExtra(ReminderScheduler.EXTRA_INDEX, 0);
        if (hm == null || text == null) return;
        // Drop stale alarms whose reminder line was edited or removed after scheduling.
        boolean stillConfigured = false;
        for (String[] item : GuardConfig.parsedReminders(GuardConfig.load(context))) {
            if (String.valueOf(index).equals(item[0]) && hm.equals(item[1]) && text.equals(item[2])) {
                stillConfigured = true;
                break;
            }
        }
        if (!stillConfigured) return;
        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_REMINDERS, "定时提醒",
                    NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription("60 天反思的早读、午睡、填表等定时提醒");
            ch.enableVibration(true);
            nm.createNotificationChannel(ch);
            Intent open = new Intent(context, MainActivity.class);
            open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pi = PendingIntent.getActivity(context, 8000 + index, open,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification n = new Notification.Builder(context, CHANNEL_REMINDERS)
                    .setSmallIcon(R.drawable.ic_stat_guard)
                    .setContentTitle("60 天反思 · " + hm)
                    .setContentText(text)
                    .setStyle(new Notification.BigTextStyle().bigText(text))
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .setCategory(Notification.CATEGORY_REMINDER)
                    .build();
            try { nm.notify(7000 + index, n); } catch (SecurityException ignored) { }
        }
        ReminderScheduler.scheduleOne(context, index, hm, text);
    }
}
