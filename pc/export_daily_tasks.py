#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""把 Obsidian「每日主线.md」里带时间的任务导出成 JSON，供手机定时拉取。
用法：python export_daily_tasks.py [--date YYYY-MM-DD] [--file 路径]
输出纯 ASCII JSON（中文转义），避免 Windows SSH 控制台编码问题。"""
import argparse
import json
import pathlib
import re
import sys
from datetime import date, datetime, timedelta

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent.parent / "lib"))
import config as cfgmod  # noqa: E402
import plan_parse  # noqa: E402

_CFG = cfgmod.load()
DEFAULT_FILE = pathlib.Path(cfgmod.get(
    _CFG, "pc", "daily_file",
    str(pathlib.Path.home() / "Documents" / "Obsidian Vault" / "每日主线.md")))

parse_time = plan_parse.parse_time
parse_range_end = plan_parse.parse_range_end
is_rule_line = plan_parse.is_rule_line
DATE_RE = re.compile(r"(\d{4})\s*[-/.年]\s*(\d{1,2})\s*[-/.月]\s*(\d{1,2})\s*日?")
BULLET_RE = re.compile(r"^\s*(?:[-*+]|\d+[.、)])\s+(?:\[[ xX]\]\s+)?(.*)$")
MARKER_RE = re.compile(
    r"^(?:\*\*|__)?\s*(?:【\s*)?(明日一件事|今日一件事|今天一件事)(?:\s*】)?"
    r"(?:\s*[（(][^）)]*[）)])?(?:\*\*|__)?\s*"
    r"(?:[：:]\s*(?:\*\*|__)?\s*(.*?)\s*(?:\*\*|__)?)?$"
)


def heading_date(text, base_date, anchor=None):
    """从标题里推日期；返回 None 表示该标题下内容不归属日期。
    子标题里的「今天/明日」相对父标题已经确定的日期（anchor），否则才相对 base_date。"""
    m = DATE_RE.search(text)
    d = None
    if m:
        try:
            d = date(int(m.group(1)), int(m.group(2)), int(m.group(3)))
        except ValueError:
            d = None
    ref = anchor or base_date
    if "今天" in text or "今日" in text:
        return d or ref
    if "明天" in text or "明日" in text:
        return d or (ref + timedelta(days=1))
    return d


def extract_tasks(path, target_date, base_date):
    """读取成功返回任务列表（可能为空）；读取失败返回 None，由调用方以非 0 退出。"""
    try:
        text = pathlib.Path(path).read_text(encoding="utf-8-sig")
    except (FileNotFoundError, OSError, UnicodeError) as e:
        sys.stderr.write(f"读取每日主线失败：{e}\n")
        return None
    lines = text.splitlines()
    section_date = None
    section_base = None
    in_tomorrow = False
    found = []
    seen = set()
    for raw in lines:
        line = raw.rstrip()
        hm_head = re.match(r"^\s{0,3}(#{1,6})\s+(.*)$", line)
        if hm_head:
            level = len(hm_head.group(1))
            head_text = hm_head.group(2)
            has_explicit_date = bool(DATE_RE.search(head_text))
            new_date = heading_date(head_text, base_date, section_base)
            if new_date is not None:
                section_date = new_date
                # 三级「今日/明日一件事」子标题只改内容归属日，不改变父节的基准日
                if level <= 2 or has_explicit_date:
                    section_base = new_date
            elif level <= 2:
                section_date = None
                section_base = None
            in_tomorrow = False
            continue
        if not line.strip():
            continue
        if line.lstrip().startswith(("#", ">", "<!--", "```")):
            continue
        bm = BULLET_RE.match(line)
        body = bm.group(1).strip() if bm else line.strip()
        if not body:
            continue
        # 支持独立的「明日一件事：」「今日一件事：」段标记（可带 **加粗** /【方括号】），
        # 也支持行内「- 明日一件事：08:00 xxx」
        inline_date = None
        marker = MARKER_RE.match(body)
        if marker:
            word, rest = marker.group(1), (marker.group(2) or "").strip()
            anchor = section_base or base_date
            if not rest:
                if word == "明日一件事":
                    in_tomorrow = True
                    section_date = anchor + timedelta(days=1)
                else:
                    in_tomorrow = False
                    section_date = anchor
                continue
            if word == "明日一件事":
                inline_date = anchor + timedelta(days=1)
            else:
                inline_date = anchor
            body = rest
        if not body:
            continue
        if inline_date is not None:
            owned_date = inline_date
        else:
            owned_date = section_date
        if owned_date != target_date:
            continue
        parsed = parse_time(body)
        if not parsed:
            continue
        hm, task = parsed
        if is_rule_line(task):
            continue
        key = (hm, task)
        if key in seen:
            continue
        seen.add(key)
        found.append({
            "time": hm,
            "task": task,
            "end": parse_range_end(body) or "",
            "line": raw.strip()[:200],
        })
    found.sort(key=lambda x: (x["time"], x["task"]))
    return found


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--date", default=None, help="目标日期 YYYY-MM-DD，默认今天")
    ap.add_argument("--file", default=str(DEFAULT_FILE), help="每日主线.md 路径")
    args = ap.parse_args()
    base_date = datetime.now().date()
    if args.date:
        target = date.fromisoformat(args.date)
    else:
        target = base_date
    tasks = extract_tasks(args.file, target, base_date)
    if tasks is None:
        return 1
    out = {
        "date": target.isoformat(),
        "generated_at": datetime.now().isoformat(timespec="seconds"),
        "tasks": [{"time": t["time"], "task": t["task"], "end": t.get("end", "")} for t in tasks],
    }
    sys.stdout.write(json.dumps(out, ensure_ascii=True))
    return 0


if __name__ == "__main__":
    sys.exit(main())
