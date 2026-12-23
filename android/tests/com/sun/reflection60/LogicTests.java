package com.sun.reflection60;

import org.json.JSONArray;
import org.json.JSONObject;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Platform-independent JVM tests for RestWindows, PlanLock and GuardPolicy. */
public final class LogicTests {
    private static int passed = 0;

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
        passed++;
    }

    private static String ranges(List<int[]> rs) {
        StringBuilder sb = new StringBuilder();
        for (int[] r : rs) sb.append('[').append(r[0]).append(',').append(r[1]).append(']');
        return sb.toString();
    }

    private static void eqRanges(String input, String expected) {
        List<int[]> rs = RestWindows.restRanges(input);
        String got = ranges(rs);
        check(got.equals(expected), "restRanges(" + input + ") got " + got + " expected " + expected);
    }

    private static void testRestRanges() {
        eqRanges("14:00-15:00 休息", "[840,900]");
        eqRanges("下午1点到3点休息", "[780,900]");
        eqRanges("11点到1点休息", "[660,780]");
        eqRanges("晚上11点到1点休息", "[1380,1500]");
        eqRanges("下午2点到12点休息", "[840,1440]");
        eqRanges("22到23点休息", "[1320,1380]");
        eqRanges("12点半到1点半休息", "[750,810]");
        eqRanges("09:00 数学，14:00 休息", "[840,870]");
        eqRanges("休息 14:00", "[840,870]");
        eqRanges("22:00-23:00 休息，14:00-15:00 放松", "[840,900][1320,1380]");
        eqRanges("09:00 数学作业", "");
        eqRanges("", "");
        // Cases from tests/test_smoke.py in the repository (devices/common/rest_windows.py).
        eqRanges("14:00 写论文 22:00 休息", "[1320,1350]");
        eqRanges("14:00 休息 15:00 写作业", "[840,870]");
        eqRanges("14:00 写作业 15:00 休息", "[900,930]");
        eqRanges("12:40-13:10 午睡", "[760,790]");
        eqRanges("22:00-24:00 休息", "[1320,1440]");
        eqRanges("晚上11:00-1:00 休息", "[1380,1500]");
        eqRanges("晚上12:00-1:00 休息", "[0,60]");
        eqRanges("晚上12:00-12:30 休息", "[0,30]");
        eqRanges("晚上0:00-1:00 休息", "[0,60]");
        eqRanges("上午9:00-5:00 休息", "[540,1020]");
        eqRanges("9:00-5:00 休息", "[540,1020]");
        eqRanges("晚上9:00-5:00 休息", "[1260,1740]");
        eqRanges("12:00-1:00 午睡", "[720,780]");
        eqRanges("12:00-2:00 午睡", "[720,840]");
        eqRanges("12:30-1:30 午睡", "[750,810]");
        eqRanges("晚上1点到2点休息", "[60,120]");
        eqRanges("23:00-01:00 休息", "[1380,1500]");
    }

    private static void testWindowsFor() throws Exception {
        JSONObject data = new JSONObject();
        JSONArray day1 = new JSONArray();
        day1.put(new JSONObject().put("content", "14:00-15:00 休息"));
        data.put("1", day1);
        List<int[]> w = RestWindows.windowsFor(LocalDate.parse("2026-12-18"), data, new JSONObject());
        check(ranges(w).equals("[840,900]"), "windowsFor day1: " + ranges(w));

        // Python parity: windows_for only reads the target day's rows, never the previous day.
        JSONObject data2 = new JSONObject();
        JSONArray prev = new JSONArray();
        prev.put(new JSONObject().put("content", "23:00-01:00 休息"));
        data2.put("1", prev);
        List<int[]> w2 = RestWindows.windowsFor(LocalDate.parse("2026-12-19"), data2, new JSONObject());
        check(ranges(w2).equals(""), "windowsFor ignores previous day's plan: " + ranges(w2));

        // daily_tasks.json rest task (single time -> 30 min).
        JSONObject daily = new JSONObject();
        daily.put("date", "2026-12-19");
        JSONArray tasks = new JSONArray();
        tasks.put(new JSONObject().put("time", "12:30").put("end", "").put("task", "午休"));
        daily.put("tasks", tasks);
        List<int[]> w3 = RestWindows.windowsFor(LocalDate.parse("2026-12-19"), new JSONObject(), daily);
        check(ranges(w3).equals("[750,780]"), "windowsFor daily single: " + ranges(w3));

        // daily_tasks.json for a different date is ignored (Python parity).
        JSONObject dailyPrev = new JSONObject();
        dailyPrev.put("date", "2026-12-18");
        JSONArray pt = new JSONArray();
        pt.put(new JSONObject().put("time", "23:30").put("end", "00:30").put("task", "休息"));
        dailyPrev.put("tasks", pt);
        List<int[]> w4 = RestWindows.windowsFor(LocalDate.parse("2026-12-19"), new JSONObject(), dailyPrev);
        check(ranges(w4).equals(""), "windowsFor ignores other date's daily: " + ranges(w4));
    }

    private static void testStatusPayload() throws Exception {
        JSONObject data = new JSONObject();
        JSONArray rows = new JSONArray();
        rows.put(new JSONObject().put("content", "14:00-15:00 休息"));
        data.put("1", rows);
        JSONObject st = RestWindows.statusPayload(LocalDate.parse("2026-12-18"),
                LocalTime.of(14, 30, 0), data, new JSONObject());
        check(st.getBoolean("in_rest"), "status in_rest");
        check("15:00".equals(st.getString("current_end")), "status current_end: " + st.opt("current_end"));
        check(st.getInt("rest_left_sec") == 1800, "status rest_left_sec");
        check(st.getInt("remaining_min") == 30, "status remaining_min");
        check(st.getJSONArray("windows").length() == 1, "status windows length");
        JSONObject st2 = RestWindows.statusPayload(LocalDate.parse("2026-12-18"),
                LocalTime.of(13, 0, 0), data, new JSONObject());
        check(!st2.getBoolean("in_rest"), "status not in rest");
        check("14:00".equals(st2.getString("next_start")), "status next_start");
        check(st2.getInt("wait_sec") == 3600, "status wait_sec");
    }

    private static void testPlanLock() throws Exception {
        JSONObject prev = new JSONObject("{\"_locked\":{\"1\":true},\"1\":[{\"content\":\"14:00 数学\",\"actual\":\"\"}]}");
        JSONObject same = new JSONObject("{\"_locked\":{\"1\":true},\"1\":[{\"content\":\"14:00 数学\",\"actual\":\"做完了\"}]}");
        PlanLock.checkPlanLock(prev, same);
        passed++;
        JSONObject changed = new JSONObject("{\"_locked\":{\"1\":true},\"1\":[{\"content\":\"14:00 英语\",\"actual\":\"\"}]}");
        boolean threw = false;
        try { PlanLock.checkPlanLock(prev, changed); } catch (PlanLock.LockedException e) { threw = true; }
        check(threw, "plan content change must throw");
        threw = false;
        JSONObject unlocked = new JSONObject("{\"_locked\":{},\"1\":[{\"content\":\"14:00 数学\"}]}");
        try { PlanLock.checkPlanLock(prev, unlocked); } catch (PlanLock.LockedException e) { threw = true; }
        check(threw, "unlocking plan must throw");
        JSONObject addRow = new JSONObject("{\"_locked\":{\"1\":true},\"1\":[{\"content\":\"14:00 数学\"},{\"content\":\"15:00 休息\"}]}");
        threw = false;
        try { PlanLock.checkPlanLock(prev, addRow); } catch (PlanLock.LockedException e) { threw = true; }
        check(threw, "adding plan row must throw");
    }

    private static GuardPolicy.Decision eval(JSONObject cfg, String pkg, long now, int nowMin,
                                             List<int[]> wins, Map<String, Long> usage) {
        Set<String> essential = new HashSet<>(Arrays.asList("com.android.settings"));
        return GuardPolicy.evaluate(cfg, pkg, "com.sun.reflection60", essential, now, nowMin, wins, usage);
    }

    private static JSONObject baseCfg() throws Exception {
        JSONObject cfg = new JSONObject();
        cfg.put("restricted", new JSONObject().put("com.douyin", 30));
        cfg.put("positive", new JSONArray().put("com.reading"));
        cfg.put("rewardRatio", 0.5);
        cfg.put("maxRewardMinutes", 60);
        cfg.put("enforceRestWindow", false);
        cfg.put("focusUntil", 0L);
        cfg.put("focusAllowPositive", true);
        cfg.put("awakeEnabled", false);
        cfg.put("awakeGrants", new JSONObject());
        cfg.put("earlySleepEnabled", false);
        cfg.put("earlySleepStart", "22:30");
        cfg.put("earlySleepEnd", "07:00");
        return cfg;
    }

    private static void testPolicyQuota() throws Exception {
        JSONObject cfg = baseCfg();
        long now = 1_700_000_000_000L;
        Map<String, Long> usage = new HashMap<>();
        usage.put("com.douyin", 29 * 60000L);
        check(eval(cfg, "com.douyin", now, 600, new ArrayList<>(), usage).action == GuardPolicy.ALLOW,
                "29min < 30min allowed");
        usage.put("com.douyin", 30 * 60000L);
        GuardPolicy.Decision d = eval(cfg, "com.douyin", now, 600, new ArrayList<>(), usage);
        check(d.action == GuardPolicy.BLOCK && "quota".equals(d.code), "30min blocked by quota");
        usage.clear();
        check(eval(cfg, "com.douyin", now, 600, new ArrayList<>(), usage).action == GuardPolicy.ALLOW,
                "unused app allowed");
        usage.put("com.other", 999 * 60000L);
        check(eval(cfg, "com.other", now, 600, new ArrayList<>(), usage).action == GuardPolicy.ALLOW,
                "unrestricted app allowed");
        check(eval(cfg, "com.android.settings", now, 600, new ArrayList<>(), usage).action == GuardPolicy.ALLOW,
                "essential allowed");
    }

    private static void testPolicyRewardPool() throws Exception {
        JSONObject cfg = baseCfg();
        long now = 1_700_000_000_000L;
        Map<String, Long> usage = new HashMap<>();
        // 20min positive * 0.5 = 10min reward; base 30 + reward 10 = 40min allowed (< 40)
        usage.put("com.reading", 20 * 60000L);
        usage.put("com.douyin", 39 * 60000L);
        check(eval(cfg, "com.douyin", now, 600, new ArrayList<>(), usage).action == GuardPolicy.ALLOW,
                "39min with 10min reward allowed");
        usage.put("com.douyin", 40 * 60000L);
        GuardPolicy.Decision d = eval(cfg, "com.douyin", now, 600, new ArrayList<>(), usage);
        check(d.action == GuardPolicy.BLOCK, "40min with reward exhausted blocked: " + d.detail);

        // Another restricted app's overage consumes the shared reward pool.
        cfg.getJSONObject("restricted").put("com.kuaishou", 20);
        usage.put("com.douyin", 32 * 60000L); // own overage 2
        usage.put("com.kuaishou", 27 * 60000L); // other overage 7 -> pool left 3 -> allow
        check(eval(cfg, "com.douyin", now, 600, new ArrayList<>(), usage).action == GuardPolicy.ALLOW,
                "32min allowed after other app consumed 7min pool");
        usage.put("com.douyin", 33 * 60000L); // own overage 3 == pool left 3 -> block (exclusive)
        d = eval(cfg, "com.douyin", now, 600, new ArrayList<>(), usage);
        check(d.action == GuardPolicy.BLOCK, "33min blocked when pool exactly exhausted");
        usage.put("com.kuaishou", 28 * 60000L); // other overage 8 -> pool left 2 -> block at own overage 3
        d = eval(cfg, "com.douyin", now, 600, new ArrayList<>(), usage);
        check(d.action == GuardPolicy.BLOCK, "shared pool exhausted by other app blocks");
        cfg.getJSONObject("restricted").remove("com.kuaishou");

        cfg.put("rewardRatio", 2.0);
        cfg.put("maxRewardMinutes", 15);
        usage.clear();
        usage.put("com.reading", 30 * 60000L); // 60min raw, capped to 15
        usage.put("com.douyin", 44 * 60000L);  // overage 14 -> pool left 1 -> 44 < 45 allow
        check(eval(cfg, "com.douyin", now, 600, new ArrayList<>(), usage).action == GuardPolicy.ALLOW,
                "reward cap allows 44min");
        usage.put("com.douyin", 45 * 60000L);
        check(eval(cfg, "com.douyin", now, 600, new ArrayList<>(), usage).action == GuardPolicy.BLOCK,
                "reward cap blocks 45min");
    }

    private static void testPolicyRestAndSleep() throws Exception {
        JSONObject cfg = baseCfg();
        cfg.put("enforceRestWindow", true);
        long now = 1_700_000_000_000L;
        Map<String, Long> usage = new HashMap<>();
        check("rest".equals(eval(cfg, "com.douyin", now, 900, new ArrayList<>(), usage).code),
                "no rest window blocks");
        List<int[]> wins = new ArrayList<>();
        wins.add(new int[]{840, 900});
        check(eval(cfg, "com.douyin", now, 869, wins, usage).action == GuardPolicy.ALLOW,
                "inside rest window allowed");
        check("rest".equals(eval(cfg, "com.douyin", now, 900, wins, usage).code),
                "exclusive end blocks");
        check(eval(cfg, "com.other", now, 900, new ArrayList<>(), usage).action == GuardPolicy.ALLOW,
                "unrestricted not affected by rest window");

        cfg.put("enforceRestWindow", false);
        cfg.put("earlySleepEnabled", true);
        check("sleep".equals(eval(cfg, "com.douyin", now, 23 * 60, wins, usage).code),
                "early sleep blocks 23:00");
        check("sleep".equals(eval(cfg, "com.douyin", now, 6 * 60 + 59, wins, usage).code),
                "early sleep blocks 06:59");
        check(eval(cfg, "com.douyin", now, 7 * 60, wins, usage).action == GuardPolicy.ALLOW,
                "early sleep ends at 07:00");
        check(eval(cfg, "com.other", now, 23 * 60, wins, usage).action == GuardPolicy.ALLOW,
                "early sleep only restricted");
    }

    private static void testPolicyFocusAndAwake() throws Exception {
        JSONObject cfg = baseCfg();
        long now = 1_700_000_000_000L;
        cfg.put("focusUntil", now + 600000L);
        Map<String, Long> usage = new HashMap<>();
        check("focus".equals(eval(cfg, "com.douyin", now, 600, new ArrayList<>(), usage).code),
                "focus blocks restricted");
        check("focus".equals(eval(cfg, "com.other", now, 600, new ArrayList<>(), usage).code),
                "focus blocks non-whitelisted app");
        check(eval(cfg, "com.reading", now, 600, new ArrayList<>(), usage).action == GuardPolicy.ALLOW,
                "focus allows positive by default");
        cfg.put("focusAllowPositive", false);
        check("focus".equals(eval(cfg, "com.reading", now, 600, new ArrayList<>(), usage).code),
                "focus can block positive");
        cfg.put("focusUntil", 0L);

        cfg.put("awakeEnabled", true);
        GuardPolicy.Decision d = eval(cfg, "com.other", now, 600, new ArrayList<>(), usage);
        check(d.action == GuardPolicy.AWAKE_PROMPT, "awake prompts non-essential");
        JSONObject g = new JSONObject().put("purpose", "查资料").put("until", now + 1000L);
        cfg.getJSONObject("awakeGrants").put("com.other", g);
        check(eval(cfg, "com.other", now, 600, new ArrayList<>(), usage).action == GuardPolicy.ALLOW,
                "active awake grant allows");
        cfg.getJSONObject("awakeGrants").put("com.other",
                new JSONObject().put("purpose", "x").put("until", now - 1L));
        check(eval(cfg, "com.other", now, 600, new ArrayList<>(), usage).action == GuardPolicy.AWAKE_PROMPT,
                "expired awake grant prompts again");
        cfg.put("earlySleepEnabled", true);
        cfg.getJSONObject("awakeGrants").put("com.douyin",
                new JSONObject().put("purpose", "x").put("until", now + 60000L));
        check("sleep".equals(eval(cfg, "com.douyin", now, 23 * 60, new ArrayList<>(), usage).code),
                "early sleep overrides awake grant for restricted");
    }

    public static void main(String[] args) throws Exception {
        testRestRanges();
        testWindowsFor();
        testStatusPayload();
        testPlanLock();
        testPolicyQuota();
        testPolicyRewardPool();
        testPolicyRestAndSleep();
        testPolicyFocusAndAwake();
        System.out.println("JAVA_LOGIC_TESTS_OK " + passed + " checks");
    }
}
