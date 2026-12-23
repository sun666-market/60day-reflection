package com.sun.reflection60;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Pure blocking policy shared by GuardService and JVM unit tests.
 *
 * Order of rules: essential/self -> focus -> early sleep (restricted only)
 * -> awake mode (grant or prompt) -> restricted app quota / rest windows.
 */
public final class GuardPolicy {
    public static final int ALLOW = 0;
    public static final int BLOCK = 1;
    public static final int AWAKE_PROMPT = 2;

    private GuardPolicy() {}

    public static final class Decision {
        public final int action;
        public final String code;
        public final String title;
        public final String detail;
        public final long usedMs;
        public final long quotaMs;
        public final long poolLeftMs;

        Decision(int action, String code, String title, String detail,
                 long usedMs, long quotaMs, long poolLeftMs) {
            this.action = action; this.code = code; this.title = title; this.detail = detail;
            this.usedMs = usedMs; this.quotaMs = quotaMs; this.poolLeftMs = poolLeftMs;
        }

        static Decision allow() { return new Decision(ALLOW, "allow", "", "", 0, 0, 0); }
    }

    public static Set<String> positiveSet(JSONObject cfg) {
        Set<String> out = new HashSet<>();
        if (cfg == null) return out;
        JSONArray arr = cfg.optJSONArray("positive");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                String p = arr.optString(i, "");
                if (!p.isEmpty()) out.add(p);
            }
        }
        return out;
    }

    public static boolean inTimeWindow(String start, String end, int nowMinute) {
        Integer s = RestWindows.parseHm(start);
        Integer e = RestWindows.parseHm(end);
        if (s == null || e == null || s.equals(e)) return false;
        if (s < e) return nowMinute >= s && nowMinute < e;
        return nowMinute >= s || nowMinute < e;
    }

    public static Decision evaluate(JSONObject cfg, String pkg, String selfPkg,
                                    Set<String> essential, long nowMs, int nowMinute,
                                    List<int[]> restWindows, Map<String, Long> usageMs) {
        if (cfg == null || pkg == null) return Decision.allow();
        if (pkg.equals(selfPkg) || (essential != null && essential.contains(pkg))) {
            return Decision.allow();
        }
        JSONObject restricted = cfg.optJSONObject("restricted");
        if (restricted == null) restricted = new JSONObject();
        boolean isRestricted = restricted.has(pkg);
        long baseMinutes = isRestricted ? restricted.optLong(pkg, 30) : -1;
        Set<String> positive = positiveSet(cfg);
        boolean isPositive = positive.contains(pkg);

        long focusUntil = cfg.optLong("focusUntil", 0);
        if (focusUntil > nowMs) {
            boolean focusAllowPositive = cfg.optBoolean("focusAllowPositive", true);
            if (isPositive && focusAllowPositive) return Decision.allow();
            long left = focusUntil - nowMs;
            long mins = (left + 59999) / 60000;
            return new Decision(BLOCK, "focus", "专注模式进行中",
                    "专注还剩 " + mins + " 分钟，结束前只能使用正向应用或返回桌面。", 0, 0, 0);
        }

        if (cfg.optBoolean("earlySleepEnabled", false) && isRestricted
                && inTimeWindow(cfg.optString("earlySleepStart", "22:30"),
                                cfg.optString("earlySleepEnd", "07:00"), nowMinute)) {
            return new Decision(BLOCK, "sleep", "早睡锁定中",
                    "现在是早睡时段（" + cfg.optString("earlySleepStart", "22:30") + "–"
                            + cfg.optString("earlySleepEnd", "07:00") + "），明早再打开吧。", 0, 0, 0);
        }

        if (cfg.optBoolean("awakeEnabled", false)) {
            JSONObject grants = cfg.optJSONObject("awakeGrants");
            JSONObject grant = grants == null ? null : grants.optJSONObject(pkg);
            if (grant != null && grant.optLong("until", 0) > nowMs) {
                return Decision.allow();
            }
            return new Decision(AWAKE_PROMPT, "awake", "清醒模式",
                    "打开这个应用前，先写下使用目的和时长。", 0, 0, 0);
        }

        if (!isRestricted) return Decision.allow();

        if (cfg.optBoolean("enforceRestWindow", false)
                && !RestWindows.inRest(restWindows, nowMinute)) {
            return new Decision(BLOCK, "rest", "现在不是休息时段",
                    "今天的反思计划里没有正在进行的休息时间窗。可以在「专注设置」里调整规则。", 0, 0, 0);
        }

        long usedMs = usageMs == null ? 0 : Math.max(0, usageMs.getOrDefault(pkg, 0L));
        long baseMs = Math.max(0, baseMinutes) * 60000L;

        long positiveMs = 0;
        if (usageMs != null) {
            for (String p : positive) positiveMs += Math.max(0, usageMs.getOrDefault(p, 0L));
        }
        double ratio = cfg.optDouble("rewardRatio", 0.5);
        if (Double.isNaN(ratio) || ratio < 0) ratio = 0;
        if (ratio > 10) ratio = 10;
        int maxReward = Math.max(0, cfg.optInt("maxRewardMinutes", 60));
        long rewardMinutes = (long) Math.floor((positiveMs / 60000.0) * ratio);
        rewardMinutes = Math.min(maxReward, rewardMinutes);
        long rewardMs = rewardMinutes * 60000L;

        // Pool consumed by OTHER restricted apps' overage; this app's own overage is
        // compared against the remaining pool below (avoid double counting it).
        long poolUsedMs = 0;
        Iterator<String> it = restricted.keys();
        while (it.hasNext()) {
            String k = it.next();
            if (k.equals(pkg)) continue;
            long b = Math.max(0, restricted.optLong(k, 30)) * 60000L;
            long u = usageMs == null ? 0 : Math.max(0, usageMs.getOrDefault(k, 0L));
            if (u > b) poolUsedMs += u - b;
        }
        long poolLeftMs = Math.max(0, rewardMs - poolUsedMs);
        long allowedMs = baseMs + poolLeftMs;
        long remainingPoolMs = Math.max(0, poolLeftMs - Math.max(0, usedMs - baseMs));

        if (usedMs < allowedMs) {
            return new Decision(ALLOW, "allow", "", "", usedMs, allowedMs, remainingPoolMs);
        }
        String detail = "今天已用 " + String.format(Locale.ROOT, "%.1f", usedMs / 60000.0)
                + " 分钟，基础额度 " + Math.max(0, baseMinutes) + " 分钟"
                + (remainingPoolMs > 0 ? "，奖励池剩余 " + (remainingPoolMs / 60000) + " 分钟" : "")
                + "。";
        return new Decision(BLOCK, "quota", "今日额度已用完", detail, usedMs, allowedMs, remainingPoolMs);
    }
}
