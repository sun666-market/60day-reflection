#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""算出今天允许玩娱乐应用的时间段（只认写了「休息」的时间段）。
读取 14 天反思 data.json + 每日主线 daily_tasks.json，输出每行 HHMM-HHMM。
用法：python3 rest_windows.py [--date YYYY-MM-DD] [--data 路径] [--daily 路径]
"""
import argparse
import json
import os
import pathlib
import re
import sys
from datetime import date, datetime, timedelta

BASE = pathlib.Path(__file__).resolve().parent
for _cand in (BASE / "lib", BASE.parent / "lib", BASE.parent.parent / "lib", BASE.parent.parent.parent / "lib"):
    if (_cand / "config.py").exists():
        sys.path.insert(0, str(_cand))
        break
import config as cfgmod  # noqa: E402

_CFG = cfgmod.load()
START = date.fromisoformat(cfgmod.get(_CFG, "general", "start_date", "2026-12-18"))
DAYS = cfgmod.get_int(_CFG, "general", "days", 60)
REST_WORDS = ("休息", "午休", "午睡", "放松")
SINGLE_REST_MINUTES = 30

TOKEN_RE = re.compile(
    r"(?<!\d)(?:([01]?\d|2[0-4])\s*[:：]\s*([0-5]\d)"
    r"|([01]?\d|2[0-3])\s*点\s*(半|[0-5]?\d\s*分?)?)"
)
SEP_RE = re.compile(r"^\s*[-–—~～至到]\s*$")
PM_WORDS = ("下午", "傍晚", "中午")
NIGHT_WORDS = ("晚上", "夜里")
AM_WORDS = ("上午", "早上", "凌晨")


def _tokens(text):
    out = []
    for m in TOKEN_RE.finditer(text):
        if m.group(1) is not None:
            h, mi = int(m.group(1)), int(m.group(2))
            if h == 24 and mi != 0:
                continue
        else:
            h = int(m.group(3))
            tail = m.group(4) or ""
            if tail == "半":
                mi = 30
            else:
                digits = re.sub(r"\D", "", tail)
                mi = int(digits) if digits else 0
                if mi > 59:
                    mi = 0
        pre = re.sub(r"\s+", "", text[max(0, m.start() - 4):m.start()])
        night = any(pre.endswith(w) for w in NIGHT_WORDS)
        pm_word = any(pre.endswith(w) for w in PM_WORDS)
        am = any(pre.endswith(w) for w in AM_WORDS)
        explicit_ampm = night or pm_word or am
        raw_h = h
        if night:
            if h == 12:
                h, pm = 0, False
            elif 0 <= h <= 5:
                pm = False
            elif h < 12:
                h, pm = h + 12, True
            else:
                pm = True
        elif pm_word:
            if h < 12:
                h += 12
            pm = True
        elif am and h == 12:
            h, pm = 0, False
        else:
            pm = False
        out.append({
            "start": m.start(), "end": m.end(), "min": h * 60 + mi,
            "h": raw_h, "pm": pm, "night": night, "explicit": explicit_ampm,
        })
    return out


def _fmt(minutes):
    minutes %= 24 * 60
    return f"{minutes // 60:02d}{minutes % 60:02d}"


def rest_ranges(text):
    """返回 text 里带「休息」字样的时间段 [(start_min, end_min), ...]。"""
    if not text:
        return []
    text = str(text)
    toks = _tokens(text)
    if not toks:
        return []
    windows = []
    n = len(toks)
    for i in range(n - 1):
        a, b = toks[i], toks[i + 1]
        between = text[a["end"]:b["start"]]
        if not SEP_RE.match(between):
            continue
        after_end = toks[i + 2]["start"] if i + 2 < n else len(text)
        after = text[b["end"]:after_end]
        before = text[:a["start"]] if i == 0 else ""
        if not any(w in after for w in REST_WORDS) and not any(w in before for w in REST_WORDS):
            continue
        s, e = a["min"], b["min"]
        if a.get("night") and not b.get("explicit") and b.get("h") == 12:
            # 「晚上12:00-12:30」：结束时间沿用前面的「晚上」，12 点算 00 点
            e -= 12 * 60
        if e <= s:
            if a["pm"] or b["pm"]:
                cand = e + 12 * 60
                e = cand if cand > s else e + 24 * 60
            elif s < 13 * 60 and e + 12 * 60 > s:
                # 中午/上午/无前缀的 9:00-5:00、12:00-1:00：结束时间按同日下午算
                e += 12 * 60
            else:
                e += 24 * 60
        if e > s:
            windows.append((s, e))
    if not windows and any(w in text for w in REST_WORDS):
        # 只有单个时间 + 「休息」：按 30 分钟算；多个时间时只认紧跟在那个时间后面的「休息」
        n = len(toks)
        for i, t in enumerate(toks):
            seg_end = toks[i + 1]["start"] if i + 1 < n else len(text)
            seg = text[t["end"]:seg_end]
            if i == 0:
                seg = text[:t["start"]] + seg
            if any(w in seg for w in REST_WORDS):
                windows.append((t["min"], t["min"] + SINGLE_REST_MINUTES))
    return windows


def load_json(path, default):
    try:
        return json.loads(pathlib.Path(path).read_text(encoding="utf-8"))
    except Exception:
        return default


def active_round(state):
    """读取 data.json 的 _round；没有时按 config.ini 的旧版固定周期兜底。"""
    if isinstance(state, dict) and isinstance(state.get("_round"), dict):
        raw = state["_round"]
        try:
            start = date.fromisoformat(str(raw.get("start", "")))
            days = int(raw.get("days"))
            no = int(raw.get("no"))
            if 1 <= days <= 366 and no >= 1:
                return start, days
        except Exception:
            pass
    return START, DAYS


def windows_for(target, data_path, daily_path):
    out = []
    state = load_json(data_path, {})
    r_start, r_days = active_round(state)
    day = (target - r_start).days + 1
    if 1 <= day <= r_days:
        rows = state.get(str(day)) if isinstance(state, dict) else None
        if isinstance(rows, list):
            for item in rows:
                if isinstance(item, dict):
                    out.extend(rest_ranges(item.get("content", "")))
    daily = load_json(daily_path, {})
    if isinstance(daily, dict) and daily.get("date") == target.isoformat():
        for item in daily.get("tasks") or []:
            if not isinstance(item, dict):
                continue
            task = str(item.get("task", ""))
            if not any(w in task for w in REST_WORDS):
                continue
            hm = str(item.get("time", ""))
            m = re.match(r"^(\d{2}):(\d{2})$", hm)
            if not m:
                continue
            s = int(m.group(1)) * 60 + int(m.group(2))
            end = str(item.get("end", "") or "")
            me = re.match(r"^(\d{2}):(\d{2})$", end)
            if me:
                e = int(me.group(1)) * 60 + int(me.group(2))
                if e <= s:
                    e += 24 * 60
            else:
                e = s + SINGLE_REST_MINUTES
            out.append((s, e))
    # 合并重叠/相接的时间段
    if not out:
        return []
    out.sort()
    merged = [list(out[0])]
    for s, e in out[1:]:
        if s <= merged[-1][1]:
            merged[-1][1] = max(merged[-1][1], e)
        else:
            merged.append([s, e])
    return [(s, e) for s, e in merged]


def main():
    install_dir = pathlib.Path(os.environ.get("REFLECTION_DIR", str(BASE)))
    ap = argparse.ArgumentParser()
    ap.add_argument("--date", default=None)
    ap.add_argument("--data", default=str(install_dir / "data.json"))
    ap.add_argument("--daily", default=str(install_dir / "daily_tasks.json"))
    args = ap.parse_args()
    target = date.fromisoformat(args.date) if args.date else datetime.now().date()
    wins = windows_for(target, args.data, args.daily)
    for s, e in wins:
        sys.stdout.write(f"{_fmt(s)}-{_fmt(e)}\n")


if __name__ == "__main__":
    main()
