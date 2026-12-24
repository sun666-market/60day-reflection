package com.sun.reflection60;

import org.json.JSONArray;
import org.json.JSONObject;

import java.time.LocalDate;

/**
 * Round metadata stored inside data.json:
 *   _round   = {"no":1,"start":"YYYY-MM-DD","days":14} for the active round
 *   _history = archived rounds, each with its own {no,start,end,days,archivedAt,data}
 * Day rows, _reflect and _locked remain at the top level for the active round so the
 * existing page, PlanLock and RestWindows code keep working unchanged.
 */
public final class RoundMeta {
    public static final int ROUND_DAYS = 14;
    public static final int MAX_HISTORY = 100;
    public static final LocalDate LEGACY_START = LocalDate.parse("2026-12-18");
    public static final int LEGACY_DAYS = 60;

    private RoundMeta() {}

    public static final class Round {
        public final int no;
        public final LocalDate start;
        public final int days;
        public Round(int no, LocalDate start, int days) {
            this.no = no;
            this.start = start;
            this.days = days;
        }
        public LocalDate end() { return start.plusDays(Math.max(1, days) - 1L); }
    }

    /** Active round metadata; falls back to the legacy fixed 60-day cycle for old data/tests. */
    public static Round active(JSONObject state) {
        JSONObject r = state == null ? null : state.optJSONObject("_round");
        if (r != null) {
            try {
                LocalDate start = LocalDate.parse(r.optString("start", ""));
                int days = r.optInt("days", ROUND_DAYS);
                int no = r.optInt("no", 1);
                if (days >= 1 && days <= 366 && no >= 1) {
                    return new Round(no, start, days);
                }
            } catch (Exception ignored) { }
        }
        return new Round(1, LEGACY_START, LEGACY_DAYS);
    }

    public static boolean hasValidRound(JSONObject state) {
        JSONObject r = state == null ? null : state.optJSONObject("_round");
        if (r == null) return false;
        try {
            LocalDate.parse(r.optString("start", ""));
            int days = r.optInt("days", 0);
            int no = r.optInt("no", 0);
            return days >= 1 && days <= 366 && no >= 1;
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean nonBlank(Object v) {
        return v instanceof String && !((String) v).trim().isEmpty();
    }

    /** True when the active top-level area has any user data worth archiving. */
    public static boolean hasData(JSONObject state) {
        if (state == null) return false;
        JSONObject refl = state.optJSONObject("_reflect");
        if (refl != null) {
            java.util.Iterator<String> it = refl.keys();
            while (it.hasNext()) {
                if (nonBlank(refl.opt(it.next()))) return true;
            }
        }
        JSONObject locked = state.optJSONObject("_locked");
        if (locked != null) {
            java.util.Iterator<String> it = locked.keys();
            while (it.hasNext()) {
                if (locked.optBoolean(it.next(), false)) return true;
            }
        }
        java.util.Iterator<String> it = state.keys();
        while (it.hasNext()) {
            String k = it.next();
            if (!k.matches("\\d+")) continue;
            JSONArray rows = state.optJSONArray(k);
            if (rows == null) continue;
            for (int i = 0; i < rows.length(); i++) {
                JSONObject item = rows.optJSONObject(i);
                if (item != null && (nonBlank(item.opt("content")) || nonBlank(item.opt("remark")))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static JSONObject copyObj(JSONObject o) {
        if (o == null) return null;
        try {
            return new JSONObject(o.toString());
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    private static JSONArray copyArr(JSONArray a) {
        JSONArray out = new JSONArray();
        if (a == null) return out;
        for (int i = 0; i < a.length(); i++) {
            Object v = a.opt(i);
            if (v instanceof JSONObject) out.put(copyObj((JSONObject) v));
            else if (v instanceof JSONArray) out.put(copyArr((JSONArray) v));
            else out.put(v);
        }
        return out;
    }

    /** Only the active round's day rows / reflection / lock map, deep-copied. */
    public static JSONObject snapshot(JSONObject state) {
        JSONObject out = new JSONObject();
        if (state == null) return out;
        java.util.Iterator<String> it = state.keys();
        while (it.hasNext()) {
            String k = it.next();
            if (!(k.matches("\\d+") || "_reflect".equals(k) || "_locked".equals(k))) continue;
            Object v = state.opt(k);
            try {
                if (v instanceof JSONObject) out.put(k, copyObj((JSONObject) v));
                else if (v instanceof JSONArray) out.put(k, copyArr((JSONArray) v));
                else if (v != null) out.put(k, v);
            } catch (Exception ignored) { }
        }
        return out;
    }

    private static int maxNo(JSONArray history) {
        int max = 0;
        if (history == null) return max;
        for (int i = 0; i < history.length(); i++) {
            JSONObject h = history.optJSONObject(i);
            if (h != null) max = Math.max(max, h.optInt("no", 0));
        }
        return max;
    }

    /** Keeps at most MAX_HISTORY archived rounds, dropping the oldest entries. */
    private static JSONArray capHistory(JSONArray hist) {
        if (hist == null) return new JSONArray();
        int extra = hist.length() - MAX_HISTORY;
        if (extra <= 0) return hist;
        JSONArray out = new JSONArray();
        for (int i = extra; i < hist.length(); i++) {
            Object v = hist.opt(i);
            if (v != null) out.put(v);
        }
        return out;
    }

    private static JSONObject roundJson(int no, LocalDate start, int days) throws Exception {
        JSONObject r = new JSONObject();
        r.put("no", no);
        r.put("start", start.toString());
        r.put("days", days);
        return r;
    }

    private static JSONObject archiveEntry(int no, LocalDate start, int days, JSONObject data,
                                           boolean legacy, String archivedAt) throws Exception {
        JSONObject e = new JSONObject();
        e.put("no", no);
        e.put("start", start.toString());
        e.put("end", start.plusDays(Math.max(1, days) - 1L).toString());
        e.put("days", days);
        if (legacy) e.put("legacy", true);
        e.put("archivedAt", archivedAt);
        e.put("data", data);
        return e;
    }

    /**
     * Creates the first active round (start = today, 14 days) on a fresh install, or archives
     * legacy fixed-cycle data into history and starts a new 14-day round from today.
     */
    public static JSONObject ensureInitialized(JSONObject state, LocalDate today) throws Exception {
        if (hasValidRound(state)) return state;
        JSONObject s = state == null ? new JSONObject() : state;
        JSONArray hist = copyArr(s.optJSONArray("_history"));
        int nextNo = maxNo(hist) + 1;
        if (hasData(s)) {
            String now = java.time.LocalDateTime.now().withNano(0).toString();
            hist.put(archiveEntry(nextNo, LEGACY_START, LEGACY_DAYS, snapshot(s), true, now));
            nextNo++;
        }
        hist = capHistory(hist);
        JSONObject out = new JSONObject();
        out.put("_round", roundJson(nextNo, today, ROUND_DAYS));
        if (hist.length() > 0) out.put("_history", hist);
        return out;
    }

    /** Archives the active round and opens the next 14-day round starting today. */
    public static JSONObject startNextRound(JSONObject state, LocalDate today, String archivedAt) throws Exception {
        // Uninitialized state: let ensureInitialized create/migrate the round instead of
        // archiving a freshly created empty round into history.
        if (!hasValidRound(state)) return ensureInitialized(state, today);
        JSONObject s = state;
        Round cur = active(s);
        JSONArray hist = copyArr(s.optJSONArray("_history"));
        int nextNo = Math.max(maxNo(hist), cur.no) + 1;
        hist.put(archiveEntry(cur.no, cur.start, cur.days, snapshot(s), false, archivedAt));
        hist = capHistory(hist);
        JSONObject out = new JSONObject();
        out.put("_round", roundJson(nextNo, today, ROUND_DAYS));
        out.put("_history", hist);
        return out;
    }
}
