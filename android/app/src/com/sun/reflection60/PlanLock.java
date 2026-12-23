package com.sun.reflection60;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;

/** Server-side plan lock check mirroring check_plan_lock() in phone/server.py. */
public final class PlanLock {
    private PlanLock() {}

    public static final class LockedException extends IllegalArgumentException {
        public LockedException(String message) { super(message); }
    }

    private static List<String> fingerprint(JSONObject obj, String day) {
        if (obj == null) return null;
        JSONArray rows = obj.optJSONArray(day);
        if (rows == null) return null;
        List<String> out = new ArrayList<>();
        for (int i = 0; i < rows.length(); i++) {
            Object item = rows.opt(i);
            if (!(item instanceof JSONObject)) return null;
            JSONObject row = (JSONObject) item;
            if (row.has("content")) {
                Object content = row.opt("content");
                if (!(content instanceof String)) return null;
                out.add((String) content);
            } else {
                out.add("");
            }
        }
        return out;
    }

    public static void checkPlanLock(JSONObject prev, JSONObject next) {
        if (prev == null || next == null) return;
        JSONObject prevLocked = prev.optJSONObject("_locked");
        if (prevLocked == null) return;
        JSONObject newLocked = next.optJSONObject("_locked");
        if (newLocked == null) newLocked = new JSONObject();
        Iterator<String> it = prevLocked.keys();
        while (it.hasNext()) {
            String day = it.next();
            if (!prevLocked.optBoolean(day, false)) continue;
            if (!newLocked.optBoolean(day, false)) {
                throw new LockedException("day " + day + " plan is locked");
            }
            if (!Objects.equals(fingerprint(prev, day), fingerprint(next, day))) {
                throw new LockedException("day " + day + " plan content is locked");
            }
        }
    }
}
