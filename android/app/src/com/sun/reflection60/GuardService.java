package com.sun.reflection60;

import android.app.AppOpsManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStats;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.Process;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Foreground service that polls the foreground app and applies GuardPolicy. */
public final class GuardService extends Service {
    public static final String ACTION_STOP = "com.sun.reflection60.action.STOP";
    private static final String CHANNEL_GUARD = "guard";
    private static final int NOTIF_ID = 4201;
    private static final long TICK_MS = 1000L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private OverlayController overlay;
    private UsageStatsManager usm;
    private PowerManager power;
    private PackageManager pm;
    private SharedPreferences ledgerPrefs;
    private JSONObject tracker;
    private String trackerDayKey = "";
    private long lastTickMs = 0L;
    private String lastTickPkg = null;
    private long ledgerSaveAt = 0L;
    // Incremental UsageEvents aggregation since the day's reset boundary.
    private String eventDayKey = "";
    private long eventStartMs = 0L;
    private long eventCursorMs = 0L;
    private String eventFg = null;
    private long eventFgSinceMs = 0L;
    private boolean eventQueryOk = true;
    private final Map<String, Long> eventUsage = new HashMap<>();
    // Package currently covered by our overlay, and when that coverage started.
    private String overlayPkg = "";
    private long overlaySince = 0L;
    private String lastFg = null;
    private boolean fgInit = false;
    private long fgCursorMs = 0L;
    private long lastJumpAt = 0L;
    private long lastNotifAt = 0L;
    private String lastNotifText = "";
    private boolean stopping = false;
    private Set<String> essential = new HashSet<>();
    private long essentialAt = 0L;
    private String dataCacheKey = "";
    private JSONObject dataCache = new JSONObject();
    private String dailyCacheKey = "";
    private JSONObject dailyCache = new JSONObject();

    private final Runnable tickRunnable = new Runnable() {
        @Override public void run() {
            if (stopping) return;
            try {
                tick();
            } catch (Exception e) {
                updateNotification("守护遇到异常：" + e.getClass().getSimpleName(), true);
            }
            if (!stopping) handler.postDelayed(this, TICK_MS);
        }
    };

    public static void start(Context ctx) {
        Intent i = new Intent(ctx, GuardService.class);
        if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
        else ctx.startService(i);
    }

    public static void stop(Context ctx) {
        try { ctx.stopService(new Intent(ctx, GuardService.class)); } catch (Exception ignored) { }
    }

    @Override public void onCreate() {
        super.onCreate();
        overlay = new OverlayController(this);
        usm = (UsageStatsManager) getSystemService(Context.USAGE_STATS_SERVICE);
        power = (PowerManager) getSystemService(Context.POWER_SERVICE);
        pm = getPackageManager();
        ledgerPrefs = getSharedPreferences("usage_ledger", Context.MODE_PRIVATE);
        loadTracker();
        createChannel();
        startForegroundCompat("守护正在启动…");
        essential = PackageUtils.essentialPackages(this);
        essentialAt = System.currentTimeMillis();
        handler.post(tickRunnable);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopping = true;
            cleanup();
            stopSelf();
            return START_NOT_STICKY;
        }
        JSONObject cfg = GuardConfig.load(this);
        if (!cfg.optBoolean("enabled", false)) {
            stopping = true;
            cleanup();
            stopSelf();
            return START_NOT_STICKY;
        }
        return START_STICKY;
    }

    @Override public void onDestroy() {
        stopping = true;
        handler.removeCallbacks(tickRunnable);
        cleanup();
        super.onDestroy();
    }

    private void cleanup() {
        if (overlay != null) overlay.hide();
        saveTracker(true);
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    private void createChannel() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(CHANNEL_GUARD, "专注守护",
                NotificationManager.IMPORTANCE_LOW);
        ch.setDescription("常驻通知：显示守护状态与当前拦截信息");
        ch.setShowBadge(false);
        ch.setSound(null, null);
        ch.enableVibration(false);
        nm.createNotificationChannel(ch);
    }

    private Notification buildNotification(String text) {
        Intent open = new Intent(this, SettingsActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 4202, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent actionIntent = new Intent(this, MainActivity.class);
        actionIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent actionPi = PendingIntent.getActivity(this, 4203, actionIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL_GUARD)
                .setSmallIcon(R.drawable.ic_stat_guard)
                .setContentTitle("14 天专注守护")
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(pi)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_SERVICE)
                .addAction(0, "打开反思", actionPi)
                .build();
    }

    private void startForegroundCompat(String text) {
        Notification n = buildNotification(text);
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(NOTIF_ID, n);
            }
            lastNotifText = text;
            lastNotifAt = System.currentTimeMillis();
        } catch (Exception ignored) { }
    }

    private void updateNotification(String text, boolean force) {
        long now = System.currentTimeMillis();
        if (!force && text.equals(lastNotifText) && now - lastNotifAt < 10000L) return;
        lastNotifText = text;
        lastNotifAt = now;
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        try {
            nm.notify(NOTIF_ID, buildNotification(text));
        } catch (Exception ignored) { }
    }

    private boolean hasUsageAccess() {
        try {
            AppOpsManager ops = (AppOpsManager) getSystemService(Context.APP_OPS_SERVICE);
            int mode = ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(), getPackageName());
            if (mode == AppOpsManager.MODE_DEFAULT) {
                return checkCallingOrSelfPermission(android.Manifest.permission.PACKAGE_USAGE_STATS)
                        == PackageManager.PERMISSION_GRANTED;
            }
            return mode == AppOpsManager.MODE_ALLOWED;
        } catch (Exception e) {
            return false;
        }
    }

    private void tick() {
        JSONObject cfg = GuardConfig.load(this);
        if (!cfg.optBoolean("enabled", false)) {
            stopping = true;
            cleanup();
            stopSelf();
            return;
        }
        if (!overlay.canDraw()) {
            overlay.hide();
            syncOverlayBlocked(System.currentTimeMillis());
            updateNotification("缺少「显示在其他应用上层」权限，无法软拦截。点此打开设置。", false);
            return;
        }
        if (!hasUsageAccess()) {
            overlay.hide();
            syncOverlayBlocked(System.currentTimeMillis());
            updateNotification("缺少「使用情况访问」权限，无法统计前台应用。点此打开设置。", false);
            return;
        }
        long now = System.currentTimeMillis();
        if (power != null && !power.isInteractive()) {
            overlay.hide();
            syncOverlayBlocked(now);
            updateEventAggregate(now);
            closeEventForeground(now);
            lastFg = null;
            lastTickMs = 0L;
            lastTickPkg = null;
            updateNotification("屏幕关闭，守护待机中", false);
            return;
        }
        if (now - essentialAt > 60000L) {
            essential = PackageUtils.essentialPackages(this);
            essentialAt = now;
        }
        int resetHour = Math.max(0, Math.min(23, cfg.optInt("resetHour", 3)));
        String overlayAtStart = overlay.showingPackage();
        String pkg = detectForeground(now);
        if (pkg == null) {
            // No foreground app (e.g. paused without a resumed event): never leave a stale block overlay.
            overlay.hide();
            syncOverlayBlocked(now);
            lastTickMs = 0L;
            lastTickPkg = null;
            return;
        }
        String dayKey = dayKey(now, resetHour);
        trackUsage(pkg, now, dayKey, overlayAtStart);
        Map<String, Long> usage = usageMap(now, dayKey, resetHour);
        List<int[]> wins = RestWindows.windowsFor(LocalDate.now(), loadData(), loadDaily());
        LocalTime lt = LocalTime.now();
        int nowMinute = lt.getHour() * 60 + lt.getMinute();
        GuardPolicy.Decision d = GuardPolicy.evaluate(cfg, pkg, getPackageName(), essential,
                now, nowMinute, wins, usage, PackageUtils.isProtectedApp(this, pkg));
        String label = PackageUtils.label(this, pkg);

        if (d.action == GuardPolicy.ALLOW) {
            overlay.hide();
            syncOverlayBlocked(now);
            String text = allowNotificationText(cfg, pkg, label, usage, now);
            updateNotification(text, false);
            return;
        }
        if (d.action == GuardPolicy.AWAKE_PROMPT) {
            overlay.showAwakePrompt(pkg, label, new OverlayController.OnAwakeGrant() {
                @Override public void onGrant(String p, String purpose, int minutes) {
                    grantAwake(p, purpose, minutes);
                }
            }, this::goHome);
            syncOverlayBlocked(now);
            updateNotification("清醒模式：等待写明「" + label + "」的使用目的", true);
            return;
        }
        // BLOCK
        String jumpPkg = cfg.optString("autoJumpPackage", "");
        boolean jumpValid = !jumpPkg.isEmpty() && !jumpPkg.equals(pkg)
                && PackageUtils.isInstalled(this, jumpPkg);
        if ("quota".equals(d.code) && jumpValid && now - lastJumpAt > 30000L) {
            if (launchPackage(jumpPkg)) {
                overlay.hide();
                syncOverlayBlocked(now);
                lastJumpAt = now;
                updateNotification("已达到额度，自动跳转到「" + PackageUtils.label(this, jumpPkg) + "」", true);
                return;
            }
        }
        final String finalJumpPkg = jumpValid ? jumpPkg : null;
        overlay.showBlock(pkg, label, d,
                jumpValid ? PackageUtils.label(this, jumpPkg) : null,
                this::goHome,
                finalJumpPkg == null ? null : () -> launchPackage(finalJumpPkg));
        syncOverlayBlocked(now);
        updateNotification("已拦截「" + label + "」· " + d.title + " · " + d.detail, true);
    }

    private String allowNotificationText(JSONObject cfg, String pkg, String label,
                                         Map<String, Long> usage, long now) {
        JSONObject grants = cfg.optJSONObject("awakeGrants");
        JSONObject grant = grants == null ? null : grants.optJSONObject(pkg);
        if (grant != null && grant.optLong("until", 0) > now) {
            long left = grant.optLong("until", 0) - now;
            return "清醒模式 · " + label + " · " + grant.optString("purpose", "")
                    + " · 剩余 " + fmtCountdown(left);
        }
        JSONObject restricted = cfg.optJSONObject("restricted");
        if (restricted != null && restricted.has(pkg)) {
            long baseMin = Math.max(0, restricted.optLong(pkg, 30));
            long usedMs = usage.getOrDefault(pkg, 0L);
            return "守护中 · " + label + " · 今日已用 "
                    + String.format(Locale.ROOT, "%.1f", usedMs / 60000.0)
                    + " / 基础额度 " + baseMin + " 分钟";
        }
        return "守护中 · 当前：" + label;
    }

    private String fmtCountdown(long ms) {
        long sec = Math.max(0, ms / 1000);
        long m = sec / 60, s = sec % 60;
        if (m >= 60) return (m / 60) + " 小时 " + (m % 60) + " 分";
        return String.format(Locale.ROOT, "%d:%02d", m, s);
    }

    private void grantAwake(String pkg, String purpose, int minutes) {
        long now = System.currentTimeMillis();
        syncOverlayBlocked(now);
        JSONObject cfg = GuardConfig.load(this);
        JSONObject grants = cfg.optJSONObject("awakeGrants");
        if (grants == null) grants = new JSONObject();
        JSONObject cleaned = new JSONObject();
        Iterator<String> it = grants.keys();
        while (it.hasNext()) {
            String k = it.next();
            JSONObject g = grants.optJSONObject(k);
            if (g != null && g.optLong("until", 0) > now) {
                try { cleaned.put(k, g); } catch (Exception ignored) { }
            }
        }
        try {
            JSONObject g = new JSONObject();
            g.put("purpose", purpose);
            g.put("until", now + minutes * 60000L);
            cleaned.put(pkg, g);
            cfg.put("awakeGrants", cleaned);
            GuardConfig.save(this, cfg);
        } catch (Exception ignored) { }
        overlay.hide();
        updateNotification("清醒模式 · " + PackageUtils.label(this, pkg) + " · " + purpose
                + " · " + minutes + " 分钟", true);
    }

    private void goHome() {
        try {
            Intent home = new Intent(Intent.ACTION_MAIN);
            home.addCategory(Intent.CATEGORY_HOME);
            home.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(home);
        } catch (Exception ignored) { }
        overlay.hide();
        syncOverlayBlocked(System.currentTimeMillis());
        lastTickMs = 0L;
        lastTickPkg = null;
    }

    private boolean launchPackage(String pkg) {
        try {
            Intent i = pm.getLaunchIntentForPackage(pkg);
            if (i == null) return false;
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            startActivity(i);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private String detectForeground(long now) {
        if (!fgInit) {
            // Service (re)start: replay a wide window once so an app already open for a
            // long time is detected even without a fresh RESUME event.
            fgInit = true;
            boolean saw = false;
            try {
                saw = applyForegroundEvents(usm.queryEvents(Math.max(0L, now - 24L * 3600L * 1000L), now));
            } catch (Exception ignored) { }
            if (!saw) lastFg = guessForegroundFromStats(now);
            fgCursorMs = now;
            return lastFg;
        }
        long begin = Math.max(0L, fgCursorMs - 1500L);
        try {
            if (begin < now) applyForegroundEvents(usm.queryEvents(begin, now));
        } catch (Exception ignored) { }
        fgCursorMs = now;
        return lastFg;
    }

    /** Replays foreground transitions in order; events are idempotent if the window overlaps. */
    private boolean applyForegroundEvents(UsageEvents events) {
        if (events == null) return false;
        UsageEvents.Event e = new UsageEvents.Event();
        boolean sawAny = false;
        while (events.getNextEvent(e)) {
            int type = e.getEventType();
            if (type == 1) { // MOVE_TO_FOREGROUND / ACTIVITY_RESUMED
                lastFg = e.getPackageName();
                sawAny = true;
            } else if (type == 2 || type == 23) { // ACTIVITY_PAUSED / ACTIVITY_STOPPED
                if (lastFg != null && lastFg.equals(e.getPackageName())) {
                    lastFg = null;
                    sawAny = true;
                }
            } else if (type == 16 || type == 17) { // screen off / keyguard shown
                lastFg = null;
                sawAny = true;
            }
        }
        return sawAny;
    }

    private String guessForegroundFromStats(long now) {
        try {
            List<UsageStats> list = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY,
                    now - 24L * 3600L * 1000L, now);
            if (list == null) return null;
            String best = null;
            long bestAt = -1L;
            for (UsageStats s : list) {
                if (s == null) continue;
                long at = s.getLastTimeUsed();
                if (at > bestAt && s.getTotalTimeInForeground() > 0L) {
                    bestAt = at;
                    best = s.getPackageName();
                }
            }
            return best;
        } catch (Exception e) {
            return null;
        }
    }

    private void loadTracker() {
        String raw = ledgerPrefs.getString("ledger", null);
        if (raw != null) {
            try { tracker = new JSONObject(raw); } catch (Exception e) { tracker = null; }
        }
        if (tracker == null) {
            tracker = new JSONObject();
            try {
                tracker.put("dayKey", "");
                tracker.put("usage", new JSONObject());
                tracker.put("blocked", new JSONObject());
            } catch (Exception ignored) { }
        }
        trackerDayKey = tracker.optString("dayKey", "");
    }

    private void saveTracker(boolean force) {
        if (tracker == null || ledgerPrefs == null) return;
        long now = System.currentTimeMillis();
        if (!force && now - ledgerSaveAt < 5000L) return;
        ledgerSaveAt = now;
        try { ledgerPrefs.edit().putString("ledger", tracker.toString()).apply(); }
        catch (Exception ignored) { }
    }

    public static String dayKey(long nowMs, int resetHour) {
        LocalDateTime dt = LocalDateTime.ofInstant(Instant.ofEpochMilli(nowMs), ZoneId.systemDefault());
        LocalDate d = dt.toLocalDate();
        if (dt.getHour() < resetHour) d = d.minusDays(1);
        return d.toString();
    }

    private void trackUsage(String pkg, long now, String dayKey, String overlayAtStart) {
        JSONObject usage;
        JSONObject blocked;
        if (!dayKey.equals(trackerDayKey)) {
            usage = new JSONObject();
            blocked = new JSONObject();
            try {
                tracker = new JSONObject();
                tracker.put("dayKey", dayKey);
                tracker.put("usage", usage);
                tracker.put("blocked", blocked);
            } catch (Exception ignored) { }
            trackerDayKey = dayKey;
            lastTickMs = 0L;
            lastTickPkg = null;
            if (!overlayPkg.isEmpty()) overlaySince = now;
            saveTracker(true);
            usage = tracker.optJSONObject("usage");
            blocked = tracker.optJSONObject("blocked");
            if (usage == null || blocked == null) return;
        } else {
            usage = tracker.optJSONObject("usage");
            if (usage == null) {
                usage = new JSONObject();
                try { tracker.put("usage", usage); } catch (Exception ignored) { }
            }
            blocked = tracker.optJSONObject("blocked");
            if (blocked == null) {
                blocked = new JSONObject();
                try { tracker.put("blocked", blocked); } catch (Exception ignored) { }
            }
        }
        long dt = now - lastTickMs;
        boolean coveredByOverlay = overlayAtStart != null && !overlayAtStart.isEmpty()
                && overlayAtStart.equals(lastTickPkg);
        if (lastTickMs > 0L && lastTickPkg != null && dt > 0L && dt <= 5000L
                && !coveredByOverlay) {
            try {
                long cur = usage.optLong(lastTickPkg, 0L);
                usage.put(lastTickPkg, cur + dt);
            } catch (Exception ignored) { }
        }
        lastTickPkg = pkg;
        lastTickMs = now;
        saveTracker(false);
    }

    /** Accrues overlay-covered time into the tracker's blocked ledger. */
    private void syncOverlayBlocked(long now) {
        String cur = overlay == null ? "" : overlay.showingPackage();
        if (cur == null) cur = "";
        if (!overlayPkg.isEmpty() && overlaySince > 0L && now > overlaySince) {
            long ms = now - overlaySince;
            // Guard against a stalled tick (e.g. device doze) over-subtracting usage.
            if (ms > 10000L) ms = 10000L;
            addBlockedMs(overlayPkg, ms);
            overlaySince = now;
        }
        if (!cur.equals(overlayPkg)) {
            overlayPkg = cur;
            overlaySince = cur.isEmpty() ? 0L : now;
            if (cur.isEmpty()) saveTracker(false);
        }
    }

    private void addBlockedMs(String pkg, long ms) {
        if (tracker == null || pkg == null || pkg.isEmpty() || ms <= 0L) return;
        JSONObject blocked = tracker.optJSONObject("blocked");
        if (blocked == null) {
            blocked = new JSONObject();
            try { tracker.put("blocked", blocked); } catch (Exception ignored) { return; }
        }
        try {
            blocked.put(pkg, blocked.optLong(pkg, 0L) + ms);
        } catch (Exception ignored) { }
    }

    private void initEventAggregate(String dayKey, long startMs, long now) {
        eventDayKey = dayKey;
        eventStartMs = startMs;
        eventCursorMs = startMs;
        eventUsage.clear();
        eventFg = null;
        eventFgSinceMs = startMs;
        eventQueryOk = true;
        try {
            UsageEvents ev = usm.queryEvents(Math.max(0L, startMs - 12L * 3600L * 1000L), now);
            if (ev != null) {
                UsageEvents.Event e = new UsageEvents.Event();
                while (ev.getNextEvent(e)) {
                    long ts = e.getTimeStamp();
                    if (ts < startMs) {
                        applyPreStartEvent(e);
                    } else if (ts <= now) {
                        applyForegroundEvent(e, ts);
                    }
                }
                eventQueryOk = true;
                eventCursorMs = now;
            } else {
                eventQueryOk = false;
            }
        } catch (Exception e) {
            eventQueryOk = false;
        }
    }

    private void applyPreStartEvent(UsageEvents.Event e) {
        int type = e.getEventType();
        String pkg = e.getPackageName();
        if (type == 1) {
            eventFg = pkg;
        } else if (type == 2 || type == 23) {
            if (eventFg != null && eventFg.equals(pkg)) eventFg = null;
        } else if (type == 16 || type == 17) { // screen off / keyguard shown
            eventFg = null;
        }
    }

    private void applyForegroundEvent(UsageEvents.Event e, long ts) {
        int type = e.getEventType();
        String pkg = e.getPackageName();
        long t = Math.max(ts, eventStartMs);
        if (type == 1) { // MOVE_TO_FOREGROUND / ACTIVITY_RESUMED
            if (eventFg == null) {
                eventFg = pkg;
                eventFgSinceMs = t;
            } else if (!eventFg.equals(pkg)) {
                addEventUsage(eventFg, t - eventFgSinceMs);
                eventFg = pkg;
                eventFgSinceMs = t;
            }
        } else if (type == 2 || type == 23) { // PAUSED / STOPPED
            if (eventFg != null && eventFg.equals(pkg)) {
                addEventUsage(eventFg, t - eventFgSinceMs);
                eventFg = null;
            }
        } else if (type == 16 || type == 17) { // screen off / keyguard shown
            if (eventFg != null) {
                addEventUsage(eventFg, t - eventFgSinceMs);
                eventFg = null;
            }
        }
    }

    private void addEventUsage(String pkg, long ms) {
        if (pkg == null || pkg.isEmpty() || ms <= 0L) return;
        Long cur = eventUsage.get(pkg);
        eventUsage.put(pkg, (cur == null ? 0L : cur) + ms);
    }

    private void updateEventAggregate(long now) {
        if (eventDayKey.isEmpty() || eventStartMs <= 0L || now <= eventCursorMs) return;
        try {
            UsageEvents ev = usm.queryEvents(eventCursorMs, now);
            if (ev != null) {
                UsageEvents.Event e = new UsageEvents.Event();
                while (ev.getNextEvent(e)) {
                    long ts = e.getTimeStamp();
                    if (ts < eventCursorMs || ts > now) continue;
                    applyForegroundEvent(e, ts);
                }
                eventQueryOk = true;
                eventCursorMs = now;
            } else {
                eventQueryOk = false;
            }
        } catch (Exception e) {
            eventQueryOk = false;
        }
    }

    private void closeEventForeground(long now) {
        if (eventFg != null) {
            long end = Math.max(now, eventFgSinceMs);
            addEventUsage(eventFg, end - eventFgSinceMs);
            eventFg = null;
        }
        if (!eventDayKey.isEmpty()) {
            eventCursorMs = Math.max(eventCursorMs, now);
            eventFgSinceMs = eventCursorMs;
        }
    }

    private Map<String, Long> usageMap(long now, String dayKey, int resetHour) {
        LocalDate d = LocalDate.parse(dayKey);
        long start = d.atStartOfDay(ZoneId.systemDefault()).plusHours(resetHour)
                .toInstant().toEpochMilli();
        if (!dayKey.equals(eventDayKey) || eventStartMs != start) {
            initEventAggregate(dayKey, start, now);
        } else {
            updateEventAggregate(now);
        }
        JSONObject blocked = tracker == null ? null : tracker.optJSONObject("blocked");
        Map<String, Long> out = new HashMap<>();
        if (eventQueryOk) {
            Map<String, Long> snap = new HashMap<>(eventUsage);
            if (eventFg != null && now > eventFgSinceMs) {
                Long cur = snap.get(eventFg);
                snap.put(eventFg, (cur == null ? 0L : cur) + (now - eventFgSinceMs));
            }
            Iterator<String> it = snap.keySet().iterator();
            while (it.hasNext()) {
                String k = it.next();
                long t = snap.get(k);
                long blk = blocked == null ? 0L : blocked.optLong(k, 0L);
                long v = t - blk;
                if (v > 0L) out.put(k, v);
            }
        }
        if (out.isEmpty()) {
            // Fallback when UsageEvents is unavailable: the tick ledger already
            // skips overlay-covered intervals, so do not subtract blocked again.
            JSONObject usage = tracker == null ? null : tracker.optJSONObject("usage");
            if (usage != null && dayKey.equals(tracker.optString("dayKey", ""))) {
                Iterator<String> it = usage.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    long t = usage.optLong(k, 0L);
                    if (t > 0L) out.put(k, t);
                }
            }
        }
        return out;
    }

    private JSONObject loadData() {
        return loadCachedJson(new File(getFilesDir(), "data.json"), true);
    }

    private JSONObject loadDaily() {
        return loadCachedJson(new File(getFilesDir(), "daily_tasks.json"), false);
    }

    private JSONObject loadCachedJson(File f, boolean isData) {
        if (!f.exists() || !f.isFile()) {
            if (isData) { dataCacheKey = ""; dataCache = new JSONObject(); return dataCache; }
            dailyCacheKey = ""; dailyCache = new JSONObject(); return dailyCache;
        }
        String key = f.lastModified() + ":" + f.length();
        if (isData && key.equals(dataCacheKey)) return dataCache;
        if (!isData && key.equals(dailyCacheKey)) return dailyCache;
        JSONObject parsed = new JSONObject();
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[(int) Math.min(f.length(), 2_000_000L)];
            int off = 0, n;
            while (off < buf.length && (n = in.read(buf, off, buf.length - off)) > 0) off += n;
            String text = new String(buf, 0, off, "UTF-8");
            parsed = new JSONObject(text);
        } catch (Exception e) {
            parsed = new JSONObject();
        }
        if (isData) { dataCacheKey = key; dataCache = parsed; return parsed; }
        dailyCacheKey = key; dailyCache = parsed; return parsed;
    }
}
