package com.sun.reflection60;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

public final class GuardConfig {
    private static final String PREFS = "guard_config";
    private static final String KEY = "config";
    public static final String DEFAULT_REMINDERS =
            "07:30 早读 20 分钟\n12:40 午睡 20-30 分钟\n22:20 填写 14 天反思";
    public static final String[] DEFAULT_RESTRICTED = {
            "com.ss.android.ugc.aweme", // 抖音（强制受限）
            "com.xingin.xhs",          // 小红书
            "tv.danmaku.bili",         // B站
            "com.smile.gifmaker",      // 快手
            "com.dragon.read",         // 番茄免费小说（强制受限）
            "com.tencent.tmgp.sgame",  // 王者荣耀（强制受限）
            "com.sina.weibo",          // 微博
            "com.zhihu.android"        // 知乎
    };

    private GuardConfig() {}

    public static JSONObject defaults(Context ctx) {
        JSONObject cfg = new JSONObject();
        try {
            cfg.put("enabled", false);
            cfg.put("initialized", true);
            JSONObject restricted = new JSONObject();
            for (String pkg : DEFAULT_RESTRICTED) {
                if (PackageUtils.isInstalled(ctx, pkg)) restricted.put(pkg, 20);
            }
            cfg.put("restricted", restricted);
            cfg.put("positive", new JSONArray());
            cfg.put("rewardRatio", 0.5);
            cfg.put("maxRewardMinutes", 60);
            cfg.put("enforceRestWindow", false);
            cfg.put("focusUntil", 0L);
            cfg.put("focusAllowPositive", true);
            cfg.put("awakeEnabled", false);
            cfg.put("awakeGrants", new JSONObject());
            cfg.put("autoJumpPackage", "");
            cfg.put("earlySleepEnabled", false);
            cfg.put("earlySleepStart", "22:30");
            cfg.put("earlySleepEnd", "07:00");
            cfg.put("resetHour", 3);
            cfg.put("reminders", DEFAULT_REMINDERS);
            GuardPolicy.enforceProtected(cfg);
        } catch (Exception ignored) { }
        return cfg;
    }

    public static JSONObject load(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String raw = sp.getString(KEY, null);
        if (raw == null) {
            JSONObject cfg = defaults(ctx);
            save(ctx, cfg);
            return cfg;
        }
        try {
            JSONObject cfg = new JSONObject(raw);
            GuardPolicy.enforceProtected(cfg);
            return cfg;
        } catch (Exception e) {
            JSONObject cfg = defaults(ctx);
            save(ctx, cfg);
            return cfg;
        }
    }

    public static void save(Context ctx, JSONObject cfg) {
        GuardPolicy.enforceProtected(cfg);
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        sp.edit().putString(KEY, cfg.toString()).apply();
    }

    public static List<String> reminderLines(JSONObject cfg) {
        List<String> out = new ArrayList<>();
        String raw = cfg == null ? "" : cfg.optString("reminders", DEFAULT_REMINDERS);
        for (String line : raw.split("\\r?\\n")) {
            String s = line.trim();
            if (!s.isEmpty()) out.add(s);
        }
        return out;
    }

    public static List<String[]> parsedReminders(JSONObject cfg) {
        List<String[]> out = new ArrayList<>();
        List<String> lines = reminderLines(cfg);
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("^(\\d{1,2}):(\\d{2})\\s+(.+)$").matcher(line);
            if (!m.matches()) continue;
            int h = Integer.parseInt(m.group(1));
            int mi = Integer.parseInt(m.group(2));
            if (h < 0 || h > 23 || mi < 0 || mi > 59) continue;
            String hm = String.format(java.util.Locale.ROOT, "%02d:%02d", h, mi);
            out.add(new String[]{String.valueOf(i), hm, m.group(3).trim()});
        }
        return out;
    }
}
