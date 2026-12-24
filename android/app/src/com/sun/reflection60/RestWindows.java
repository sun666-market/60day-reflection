package com.sun.reflection60;

import org.json.JSONArray;
import org.json.JSONObject;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Java port of devices/common/rest_windows.py. Keep parsing and window selection
 * behavior in sync with the Python version (verified against tests/test_smoke.py).
 */
public final class RestWindows {
    // Legacy fallback used only when data has no _round metadata (old data/tests).
    public static final LocalDate START = RoundMeta.LEGACY_START;
    public static final int DAYS = RoundMeta.LEGACY_DAYS;
    private static final String[] REST_WORDS = {"休息", "午休", "午睡", "放松"};
    private static final int SINGLE_REST_MINUTES = 30;

    private static final Pattern LEAD_POINT = Pattern.compile(
            "(?<!\\d)([01]?\\d|2[0-3])\\s*((?:[-–—~～至到]\\s*)+)(?=(?:[01]?\\d|2[0-3])\\s*点)");
    private static final Pattern TOKEN_RE = Pattern.compile(
            "(?<!\\d)(?:([01]?\\d|2[0-4])\\s*[:：]\\s*([0-5]\\d)"
                    + "|([01]?\\d|2[0-3])\\s*点\\s*(半|[0-5]?\\d\\s*分?)?)");
    private static final Pattern SEP_RE = Pattern.compile("^\\s*[-–—~～到至]\\s*$");
    private static final String[] PM_WORDS = {"下午", "傍晚", "中午"};
    private static final String[] NIGHT_WORDS = {"晚上", "夜里"};
    private static final String[] AM_WORDS = {"上午", "早上", "凌晨"};

    private RestWindows() {}

    private static final class Token {
        final int start, end, min, rawH;
        final boolean pm, night, explicit;
        Token(int start, int end, int min, int rawH, boolean pm, boolean night, boolean explicit) {
            this.start = start;
            this.end = end;
            this.min = min;
            this.rawH = rawH;
            this.pm = pm;
            this.night = night;
            this.explicit = explicit;
        }
    }

    public static Integer parseHm(String text) {
        if (text == null) return null;
        Matcher m = Pattern.compile("^(\\d{2}):(\\d{2})$").matcher(text);
        if (!m.matches()) return null;
        int h = Integer.parseInt(m.group(1));
        int mi = Integer.parseInt(m.group(2));
        if (h < 0 || h > 23 || mi < 0 || mi > 59) return null;
        return h * 60 + mi;
    }

    private static boolean hasRestWord(String s) {
        if (s == null) return false;
        for (String w : REST_WORDS) if (s.contains(w)) return true;
        return false;
    }

    private static boolean endsWithAny(String s, String[] words) {
        for (String w : words) if (s.endsWith(w)) return true;
        return false;
    }

    private static boolean hasExplicitSuffix(String pre) {
        return endsWithAny(pre, PM_WORDS) || endsWithAny(pre, NIGHT_WORDS) || endsWithAny(pre, AM_WORDS);
    }

    private static List<Token> tokens(String text) {
        List<Token> out = new ArrayList<>();
        Matcher m = TOKEN_RE.matcher(text);
        while (m.find()) {
            int h, mi;
            boolean colonForm = m.group(1) != null;
            if (colonForm) {
                h = Integer.parseInt(m.group(1));
                mi = Integer.parseInt(m.group(2));
                if (h == 24 && mi != 0) continue;
            } else {
                h = Integer.parseInt(m.group(3));
                String tail = m.group(4) == null ? "" : m.group(4).trim();
                if ("半".equals(tail)) {
                    mi = 30;
                } else {
                    String digits = tail.replaceAll("\\D", "");
                    mi = digits.isEmpty() ? 0 : Integer.parseInt(digits);
                    if (mi > 59) mi = 0;
                }
            }
            int rawH = h;
            String pre = text.substring(Math.max(0, m.start() - 4), m.start()).replaceAll("\\s+", "");
            boolean night = endsWithAny(pre, NIGHT_WORDS);
            boolean pmWord = endsWithAny(pre, PM_WORDS);
            boolean am = endsWithAny(pre, AM_WORDS);
            boolean explicit = night || pmWord || am;
            boolean pm;
            if (night) {
                if (h == 12) {
                    h = 0;
                    pm = false;
                } else if (h >= 0 && h <= 5) {
                    pm = false;
                } else if (h < 12) {
                    h += 12;
                    pm = true;
                } else {
                    pm = true;
                }
            } else if (pmWord) {
                if (h < 12) h += 12;
                pm = true;
            } else if (am && h == 12) {
                h = 0;
                pm = false;
            } else {
                pm = false;
            }
            out.add(new Token(m.start(), m.end(), h * 60 + mi, rawH, pm, night, explicit));
        }
        return out;
    }

    public static String fmt(int minutes) {
        minutes = ((minutes % 1440) + 1440) % 1440;
        return String.format(java.util.Locale.ROOT, "%02d%02d", minutes / 60, minutes % 60);
    }

    public static String hm(int minutes) {
        minutes = ((minutes % 1440) + 1440) % 1440;
        return String.format(java.util.Locale.ROOT, "%02d:%02d", minutes / 60, minutes % 60);
    }

    public static List<int[]> restRanges(String rawText) {
        List<int[]> windows = new ArrayList<>();
        if (rawText == null || rawText.isEmpty()) return windows;
        String text = LEAD_POINT.matcher(rawText).replaceAll("$1点$2");
        List<Token> toks = tokens(text);
        if (toks.isEmpty()) return windows;
        int n = toks.size();
        for (int i = 0; i < n - 1; i++) {
            Token a = toks.get(i), b = toks.get(i + 1);
            String between = text.substring(a.end, b.start);
            if (!SEP_RE.matcher(between).matches()) continue;
            int afterEnd = (i + 2 < n) ? toks.get(i + 2).start : text.length();
            String after = text.substring(b.end, afterEnd);
            String before = (i == 0) ? text.substring(0, a.start) : "";
            if (!hasRestWord(after) && !hasRestWord(before)) continue;
            int s = a.min, e = b.min;
            if (a.night && !b.explicit && b.rawH == 12) {
                // 「晚上12:00-12:30」：结束时间沿用前面的「晚上」，12 点算 00 点
                e -= 12 * 60;
            }
            if (e <= s) {
                if (a.pm || b.pm) {
                    int cand = e + 12 * 60;
                    e = cand > s ? cand : e + 24 * 60;
                } else if (s < 13 * 60 && e + 12 * 60 > s) {
                    // 中午/上午/无前缀的 9:00-5:00、12:00-1:00：结束时间按同日下午算
                    e += 12 * 60;
                } else {
                    e += 24 * 60;
                }
            }
            if (e > s) windows.add(new int[]{s, e});
        }
        if (windows.isEmpty() && hasRestWord(text)) {
            // 只有单个时间 + 「休息」：按 30 分钟算；多个时间时只认紧跟在那个时间后面的「休息」
            for (int i = 0; i < n; i++) {
                Token t = toks.get(i);
                int segEnd = (i + 1 < n) ? toks.get(i + 1).start : text.length();
                String seg = text.substring(t.end, segEnd);
                if (i == 0) seg = text.substring(0, t.start) + seg;
                if (hasRestWord(seg)) {
                    windows.add(new int[]{t.min, t.min + SINGLE_REST_MINUTES});
                }
            }
        }
        sortRanges(windows);
        return windows;
    }

    private static void sortRanges(List<int[]> windows) {
        Collections.sort(windows, new Comparator<int[]>() {
            @Override public int compare(int[] a, int[] b) {
                int c = Integer.compare(a[0], b[0]);
                return c != 0 ? c : Integer.compare(a[1], b[1]);
            }
        });
    }

    private static JSONObject safeObj(JSONObject o) {
        return o == null ? new JSONObject() : o;
    }

    /** Returns merged rest windows for target date using the active round in data._round. */
    public static List<int[]> windowsFor(LocalDate target, JSONObject data, JSONObject daily) {
        RoundMeta.Round round = RoundMeta.active(data);
        return windowsFor(target, data, daily, round.start, round.days);
    }

    /** Returns merged rest windows [startMinute,endMinute] for target date in a given round. */
    public static List<int[]> windowsFor(LocalDate target, JSONObject data, JSONObject daily,
                                         LocalDate roundStart, int roundDays) {
        List<int[]> out = new ArrayList<>();
        if (target == null || roundStart == null || roundDays < 1) return out;
        long day = ChronoUnit.DAYS.between(roundStart, target) + 1;
        if (day >= 1 && day <= roundDays) {
            JSONArray rows = safeObj(data).optJSONArray(String.valueOf(day));
            if (rows != null) {
                for (int i = 0; i < rows.length(); i++) {
                    JSONObject item = rows.optJSONObject(i);
                    if (item != null) out.addAll(restRanges(item.optString("content", "")));
                }
            }
        }
        JSONObject d = safeObj(daily);
        if (target.toString().equals(d.optString("date", ""))) {
            JSONArray tasks = d.optJSONArray("tasks");
            if (tasks != null) {
                for (int i = 0; i < tasks.length(); i++) {
                    JSONObject item = tasks.optJSONObject(i);
                    if (item == null) continue;
                    String task = item.optString("task", "");
                    if (!hasRestWord(task)) continue;
                    Integer s = parseHm(item.optString("time", ""));
                    if (s == null) continue;
                    String endText = item.optString("end", "");
                    Integer e = endText.isEmpty() ? null : parseHm(endText);
                    if (e != null) {
                        if (e <= s) e += 1440;
                    } else {
                        e = s + SINGLE_REST_MINUTES;
                    }
                    out.add(new int[]{s, e});
                }
            }
        }
        if (out.isEmpty()) return out;
        sortRanges(out);
        List<int[]> merged = new ArrayList<>();
        int[] first = {out.get(0)[0], out.get(0)[1]};
        merged.add(first);
        for (int i = 1; i < out.size(); i++) {
            int[] cur = out.get(i);
            int[] last = merged.get(merged.size() - 1);
            if (cur[0] <= last[1]) {
                last[1] = Math.max(last[1], cur[1]);
            } else {
                merged.add(new int[]{cur[0], cur[1]});
            }
        }
        return merged;
    }

    public static boolean inRest(List<int[]> windows, int nowMinute) {
        if (windows == null) return false;
        for (int[] w : windows) {
            int end = Math.min(w[1], 1440);
            if (w[0] <= nowMinute && nowMinute < end) return true;
        }
        return false;
    }

    /** Same fields as status_payload() in phone/server.py; uses data._round. */
    public static JSONObject statusPayload(LocalDate date, LocalTime time, JSONObject data, JSONObject daily) throws Exception {
        RoundMeta.Round round = RoundMeta.active(data);
        return statusPayload(date, time, data, daily, round.start, round.days);
    }

    public static JSONObject statusPayload(LocalDate date, LocalTime time, JSONObject data, JSONObject daily,
                                           LocalDate roundStart, int roundDays) throws Exception {
        List<int[]> wins = windowsFor(date, data, daily, roundStart, roundDays);
        int totalMin = 0;
        JSONArray wjson = new JSONArray();
        for (int[] w : wins) {
            totalMin += Math.max(0, Math.min(w[1], 1440) - w[0]);
            wjson.put(new JSONArray().put(fmt(w[0])).put(fmt(w[1])));
        }
        int nowSec = time.getHour() * 3600 + time.getMinute() * 60 + time.getSecond();
        boolean inRest = false;
        int curE = 0;
        String curHe = null;
        int restLeft = 0;
        Integer nextS60 = null;
        int nextE = 0;
        String nextHs = null, nextHe = null;
        int remSec = 0;
        for (int[] w : wins) {
            int s = w[0], e = w[1];
            int s60 = s * 60, e60 = e * 60;
            String hs = hm(s), he = hm(e);
            if (s60 <= nowSec && nowSec < e60) {
                inRest = true;
                curE = e;
                curHe = he;
                restLeft = e60 - nowSec;
            } else if (nextS60 == null && s60 > nowSec) {
                nextS60 = s60;
                nextE = e;
                nextHs = hs;
                nextHe = he;
            }
            int lo = Math.max(s60, nowSec);
            int hi = Math.min(e60, 86400);
            if (hi > lo) remSec += hi - lo;
        }
        JSONObject out = new JSONObject();
        out.put("ok", true);
        out.put("now", String.format(java.util.Locale.ROOT, "%02d:%02d", time.getHour(), time.getMinute()));
        out.put("date", date.toString());
        out.put("in_rest", inRest);
        out.put("current_end", curHe != null ? curHe : JSONObject.NULL);
        out.put("current_end_next_day", curHe != null && curE >= 1440);
        out.put("rest_left_sec", restLeft);
        out.put("next_start", nextHs != null ? nextHs : JSONObject.NULL);
        out.put("next_end", nextHe != null ? nextHe : JSONObject.NULL);
        out.put("next_end_next_day", nextHe != null && nextE >= 1440);
        out.put("wait_sec", nextS60 != null ? (nextS60 - nowSec) : JSONObject.NULL);
        out.put("windows", wjson);
        out.put("total_min", totalMin);
        out.put("remaining_min", (remSec + 59) / 60);
        return out;
    }
}
