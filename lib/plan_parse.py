#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""从一行计划文字里解析提醒时间和任务（server.py 与 export_daily_tasks.py 共用）。"""
import re

TIME_COLON = re.compile(r"(?<!\d)([01]?\d|2[0-3])\s*[:：]\s*([0-5]\d)(?!\d)")
TIME_CN = re.compile(r"(?<!\d)([01]?\d|2[0-3])\s*点\s*(半|[0-5]?\d\s*分?)?")
TIME_COLON_END = re.compile(r"(?<!\d)([01]?\d|2[0-4])\s*[:：]\s*([0-5]\d)(?!\d)")
TIME_CN_END = re.compile(r"(?<!\d)([01]?\d|2[0-4])\s*点\s*(半|[0-5]?\d\s*分?)?")
RANGE_TAIL = re.compile(
    r"^\s*[-–—~～至到]\s*\d{1,2}\s*(?:[:：]\s*\d{2}|点\s*(?:半|[0-5]?\d\s*分?)?)\s*"
)
TIME_PREFIX = re.compile(r"(上午|下午|晚上|傍晚|夜里|中午|早上|凌晨)\s*$")
LEFT_STRIP = " \t-—–~～,，:：、"
PM_WORDS = ("下午", "傍晚", "中午")
NIGHT_WORDS = ("晚上", "夜里")
AM_WORDS = ("上午", "早上", "凌晨")
SKIP_TASK_PREFIX_RE = re.compile(r"^前\s*(?:不|别|禁|不能|禁止|不要)")
SKIP_TASK_WORDS = ("不打开", "不看", "不刷", "禁用", "禁止", "别打开", "不能打开", "别刷")


def _apply_ampm(text, start, h):
    """按时间前面的「下午/晚上/上午」等词换算 12 小时制。
    晚上/夜里：12 点算 00:00，1–5 点算凌晨，6–11 点加 12。"""
    pre = re.sub(r"\s+", "", text[max(0, start - 4):start])
    if any(pre.endswith(w) for w in NIGHT_WORDS):
        if h == 12:
            return 0
        if 0 <= h <= 5:
            return h
        if h < 12:
            return h + 12
        return h
    if h < 12 and any(pre.endswith(w) for w in PM_WORDS):
        return h + 12
    if h == 12 and any(pre.endswith(w) for w in AM_WORDS):
        return 0
    return h


def _hm_from_match(m):
    if m.re is TIME_COLON:
        h, mi = int(m.group(1)), int(m.group(2))
    else:
        h = int(m.group(1))
        tail = m.group(2) or ""
        if tail == "半":
            mi = 30
        else:
            digits = re.sub(r"\D", "", tail)
            mi = int(digits) if digits else 0
            if mi > 59:
                mi = 0
    return h, mi


def parse_time(text):
    """从一行计划里找出提醒时间，返回 (HH:MM, 任务文字) 或 None。"""
    if not text:
        return None
    m = TIME_COLON.search(text)
    if not m:
        m = TIME_CN.search(text)
    if not m:
        return None
    h, mi = _hm_from_match(m)
    h = _apply_ampm(text, m.start(), h)
    if h > 23:
        return None
    start, end = m.start(), m.end()
    before = TIME_PREFIX.sub("", text[:start])
    after = RANGE_TAIL.sub("", text[end:])
    task = (before + " " + after).strip(LEFT_STRIP)
    if not task:
        task = text.strip()
    return f"{h:02d}:{mi:02d}", task


def parse_range_end(text):
    """如果时间后面跟着「-15:00 / 到 15点」这样的结束时间，返回结束 HH:MM。"""
    if not text:
        return None
    first = TIME_COLON.search(text) or TIME_CN.search(text)
    if not first:
        return None
    sh, smi = _hm_from_match(first)
    sh = _apply_ampm(text, first.start(), sh)
    start_min = sh * 60 + smi
    rest = text[first.end():]
    sep = re.match(r"^\s*[-–—~～至到]\s*", rest)
    if not sep:
        return None
    tail = rest[sep.end():]
    second = TIME_COLON_END.match(tail) or TIME_CN_END.match(tail)
    if not second:
        return None
    eh, emi = _hm_from_match(second)
    if eh == 24:
        if emi != 0:
            return None
        end_min = 24 * 60
    else:
        eh = _apply_ampm(tail, second.start(), eh)
        pre_b = re.sub(r"\s+", "", tail[max(0, second.start() - 4):second.start()])
        first_pre = re.sub(r"\s+", "", text[max(0, first.start() - 4):first.start()])
        if (any(first_pre.endswith(w) for w in NIGHT_WORDS)
                and not any(pre_b.endswith(w) for w in PM_WORDS + NIGHT_WORDS + AM_WORDS)
                and eh == 12):
            # 「晚上12:00-12:30」：结束时间沿用前面的「晚上」，12 点算 00 点
            eh = 0
        end_min = eh * 60 + emi
    if end_min <= start_min:
        prefix = re.sub(r"\s+", "", text[max(0, first.start() - 4):first.start()])
        pm_prefix = any(prefix.endswith(w) for w in PM_WORDS + NIGHT_WORDS)
        if (pm_prefix or start_min < 13 * 60) and end_min + 12 * 60 > start_min:
            # 下午/晚上开头，或中午/上午/无前缀的 9:00-5:00、12:00-1:00：结束时间按同日下午算
            end_min += 12 * 60
        else:
            end_min += 24 * 60
    end_min %= 24 * 60
    return f"{end_min // 60:02d}:{end_min % 60:02d}"


def is_rule_line(task):
    if not task:
        return True
    t = task.strip()
    if SKIP_TASK_PREFIX_RE.match(t):
        return True
    head = t[:12]
    return any(w in head for w in SKIP_TASK_WORDS)
