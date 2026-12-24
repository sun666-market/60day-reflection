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

    /** These apps can never be removed from the restricted list from settings. */
    public static final String[] PROTECTED_RESTRICTED = {
            // 短视频 / 视频娱乐
            "com.ss.android.ugc.aweme",        // 抖音
            "com.ss.android.ugc.aweme.lite",   // 抖音极速版
            "com.ss.android.ugc.live",         // 抖音火山版
            "com.smile.gifmaker",              // 快手
            "com.kuaishou.nebula",             // 快手极速版
            "com.tencent.weishi",              // 腾讯微视
            "com.ss.android.article.video",    // 西瓜视频
            "com.baidu.haokan",                // 好看视频
            "tv.danmaku.bili",                 // 哔哩哔哩
            "tv.danmaku.bilibilihd",           // 哔哩哔哩HD
            "com.tencent.qqlive",              // 腾讯视频
            "com.qiyi.video",                  // 爱奇艺
            "com.youku.phone",                 // 优酷
            "com.hunantv.imgo.activity",       // 芒果TV
            // 小说 / 短剧 / 听书
            "com.dragon.read",                 // 番茄免费小说
            "com.xs.fm",                       // 番茄畅听
            "com.kmxs.reader",                 // 七猫免费小说
            "com.qidian.QDReader",             // 起点读书
            "com.shuqi.reader",                // 书旗小说
            "org.zidong.read",                 // 七猫小说（旧包名）
            // 游戏（系统分类为 GAME 的会另外自动识别）
            "com.tencent.tmgp.sgame",          // 王者荣耀
            "com.tencent.tmgp.pubgmhd",        // 和平精英
            "com.tencent.tmgp.pubgm",          // 和平精英（旧包名）
            "com.tencent.jkchess",             // 金铲铲之战
            "com.tencent.lolm",                // 英雄联盟手游
            "com.tencent.tmgp.cf",             // 穿越火线
            "com.tencent.tmgp.speedmobile",    // QQ飞车
            "com.tencent.KiHan",               // 火影忍者
            "com.qqgame.hlddz",                // 欢乐斗地主
            "com.miHoYo.Yuanshen",             // 原神
            "com.miHoYo.hkrpg",                // 崩坏：星穹铁道
            "com.miHoYo.Nap",                  // 绝区零
            "com.miHoYo.bh3",                  // 崩坏3
            "com.netease.party",               // 蛋仔派对
            "com.netease.mc",                  // 我的世界（网易）
            "com.mojang.minecraftpe",          // 我的世界（国际）
            "com.netease.sky",                 // 光遇
            "com.netease.dwrg",                // 第五人格
            "com.netease.onmyoji",             // 阴阳师
            "com.netease.g78na.gb",            // 梦幻西游
            "com.supercell.clashofclans",      // 部落冲突
            "com.supercell.clashroyale",       // 皇室战争
            "com.supercell.brawlstars",        // 荒野乱斗
            "com.ChillyRoom.DungeonShooter"    // 元气骑士
    };
    /** 名称包含这些关键词的娱乐应用也强制受限（兜底未列出的游戏/小说/短视频）。 */
    public static final String[] PROTECTED_LABEL_KEYWORDS = {
            "抖音", "快手", "微视", "短视频", "视频", "直播",
            "小说", "短剧", "漫画", "听书", "番剧", "书旗", "掌阅", "起点读书", "晋江",
            "哔哩哔哩",
            "游戏", "斗地主", "麻将", "棋牌", "消消乐", "传奇", "吃鸡", "三国杀", "狼人杀",
            "象棋", "台球", "跑酷", "部落冲突", "皇室战争", "蛋仔", "光遇", "第五人格",
            "阴阳师", "原神", "崩坏", "绝区零", "和平精英", "王者荣耀", "金铲铲", "英雄联盟",
            "元气骑士", "迷你世界", "我的世界", "植物大战僵尸", "贪吃蛇", "飞车", "火影忍者",
            "明日方舟", "三角洲行动", "永劫无间"
    };
    public static final int PROTECTED_DEFAULT_MINUTES = 20;
    public static final int PROTECTED_MAX_MINUTES = 120;

    private GuardPolicy() {}

    public static boolean isProtectedRestricted(String pkg) {
        if (pkg == null) return false;
        for (String p : PROTECTED_RESTRICTED) if (p.equals(pkg)) return true;
        return false;
    }

    public static boolean isProtectedByLabel(String label) {
        if (label == null || label.isEmpty()) return false;
        String l = label.trim();
        for (String k : PROTECTED_LABEL_KEYWORDS) if (l.contains(k)) return true;
        return false;
    }

    /** Static list OR system GAME category OR entertainment label keyword. */
    public static boolean isProtectedApp(String pkg, String label, boolean isGame) {
        return isGame || isProtectedRestricted(pkg) || isProtectedByLabel(label);
    }

    public static int clampProtectedMinutes(long mins) {
        if (mins <= 0) return PROTECTED_DEFAULT_MINUTES;
        return (int) Math.min(PROTECTED_MAX_MINUTES, mins);
    }

    /** Forces the protected apps to stay restricted with a capped daily base quota. */
    public static void enforceProtected(JSONObject cfg) {
        if (cfg == null) return;
        try {
            JSONObject restricted = cfg.optJSONObject("restricted");
            if (restricted == null) restricted = new JSONObject();
            JSONArray positive = cfg.optJSONArray("positive");
            JSONArray keptPositive = new JSONArray();
            Set<String> seen = new HashSet<>();
            if (positive != null) {
                for (int i = 0; i < positive.length(); i++) {
                    String p = positive.optString(i, "");
                    if (!p.isEmpty() && !isProtectedRestricted(p) && seen.add(p)) keptPositive.put(p);
                }
            }
            for (String pkg : PROTECTED_RESTRICTED) {
                long cur = restricted.has(pkg)
                        ? restricted.optLong(pkg, PROTECTED_DEFAULT_MINUTES)
                        : PROTECTED_DEFAULT_MINUTES;
                restricted.put(pkg, clampProtectedMinutes(cur));
            }
            cfg.put("restricted", restricted);
            cfg.put("positive", keptPositive);
        } catch (Exception ignored) { }
    }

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
        return evaluate(cfg, pkg, selfPkg, essential, nowMs, nowMinute, restWindows, usageMs, false);
    }

    public static Decision evaluate(JSONObject cfg, String pkg, String selfPkg,
                                    Set<String> essential, long nowMs, int nowMinute,
                                    List<int[]> restWindows, Map<String, Long> usageMs,
                                    boolean protectedHint) {
        if (cfg == null || pkg == null) return Decision.allow();
        if (pkg.equals(selfPkg) || (essential != null && essential.contains(pkg))) {
            return Decision.allow();
        }
        JSONObject restricted = cfg.optJSONObject("restricted");
        if (restricted == null) restricted = new JSONObject();
        boolean protectedApp = protectedHint || isProtectedRestricted(pkg);
        boolean isRestricted = protectedApp || restricted.has(pkg);
        long baseMinutes;
        if (protectedApp) {
            long cur = restricted.has(pkg) ? restricted.optLong(pkg, PROTECTED_DEFAULT_MINUTES)
                    : PROTECTED_DEFAULT_MINUTES;
            baseMinutes = clampProtectedMinutes(cur);
        } else {
            baseMinutes = isRestricted ? restricted.optLong(pkg, 30) : -1;
        }
        Set<String> positive = positiveSet(cfg);
        boolean isPositive = !isRestricted && positive.contains(pkg);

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
