#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""60 天反思 本地网页服务：监听本机端口，数据存同目录 data.json。
所有个人路径/端口/周期/SSH 主机都从 config.ini 读取（见 config.example.ini）。
同时：
1. 扫描「计划做什么」里带时间的行（如 14:00 写论文），到点在手机弹提醒。
2. 定时从电脑「每日主线.md」拉取带时间的任务，到点弹提醒。
3. 每周日 23:30 把本周反思整理成一页周复盘，发给电脑写进 Obsidian 日记/。
4. 每周日自动备份 data.json 到本机 backups/ 和电脑 backups/，并周日多次弹提醒。
5. 手机把 data.json 推到电脑中转，平板只读拉取（以手机为准）。"""
import hashlib
import http.server
import json
import os
import pathlib
import re
import socket
import socketserver
import subprocess
import sys
import threading
import time
from datetime import date, datetime, time as dtime, timedelta

BASE = pathlib.Path(__file__).resolve().parent
for _cand in (BASE / "lib", BASE.parent.parent / "lib"):
    if (_cand / "config.py").exists():
        sys.path.insert(0, str(_cand))
        break
import config as cfgmod  # noqa: E402
import plan_parse  # noqa: E402

CFG = cfgmod.load()
TITLE = cfgmod.get(CFG, "general", "title", "60 天反思")
START = date.fromisoformat(cfgmod.get(CFG, "general", "start_date", "2026-12-18"))
DAYS = cfgmod.get_int(CFG, "general", "days", 60)
HOST = cfgmod.get(CFG, "server", "host", "127.0.0.1")
PORT = cfgmod.get_int(CFG, "server", "port", 8765)

DATA = BASE / "data.json"
FIRED = BASE / "fired.json"
DAILY = BASE / "daily_tasks.json"
WEEKLY_DIR = BASE / "weekly"
WEEKLY_DONE = BASE / "weekly_done.json"
DIARY_SYNC = BASE / "diary_sync.json"
SYNC_LOG = BASE / "sync.log"
BACKUP_DIR = BASE / "backups"
BACKUP_DONE = BASE / "backup_done.json"
ROLE_FILE = BASE / "role.txt"
PHONE_SYNC_META = BASE / "phone_sync.json"
MIRROR_INTERVAL = 10
SAVE_REMIND_TIMES = tuple(cfgmod.get_list(CFG, "reminders", "save_times", "14:00,19:00,22:00"))
SYNC_OK_INTERVAL = 60
SYNC_FAIL_INTERVAL = 120

HOME = os.environ.get("HOME") or "/data/data/com.termux/files/home"
PREFIX = os.environ.get("PREFIX") or "/data/data/com.termux/files/usr"
PY_EXE = cfgmod.get(CFG, "pc", "python_exe", "python")
PC_ROOT = cfgmod.get(CFG, "pc", "root", "").replace("\\", "/").rstrip("/")
SSH_HOSTS = cfgmod.get_list(CFG, "ssh", "hosts", "pc-lan,pc-ts")
_ssh_to = [int(x) for x in cfgmod.get_list(CFG, "ssh", "connect_timeout", "6,4") if x.isdigit()]
SSH_TIMEOUTS = [_ssh_to[i] if i < len(_ssh_to) else 6 for i in range(max(1, len(SSH_HOSTS)))]
SSH_CONFIG = os.path.expanduser(cfgmod.get(CFG, "ssh", "config", "~/.ssh/config"))

WEEK_RE = re.compile(r"^\d{4}-W\d{2}$")
DATE_RE = re.compile(r"^\d{4}-\d{2}-\d{2}$")

_fired_lock = threading.Lock()
_log_lock = threading.Lock()
_phone_sync_lock = threading.Lock()
_write_lock = threading.Lock()
_last_push_sha = None


def pc_script(name):
    """电脑端脚本路径：<pc.root>/pc/<name>（root 为空时只用文件名）。"""
    return f"{PC_ROOT}/pc/{name}" if PC_ROOT else name


parse_time = plan_parse.parse_time


def read_json(path, default):
    try:
        return json.loads(path.read_text(encoding="utf-8"))
    except Exception:
        return default


def write_json(path, obj):
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_suffix(path.suffix + ".tmp")
    tmp.write_text(json.dumps(obj, ensure_ascii=False), encoding="utf-8")
    os.replace(tmp, path)


def log(msg):
    try:
        with _log_lock:
            if SYNC_LOG.exists() and SYNC_LOG.stat().st_size > 200_000:
                SYNC_LOG.write_text("", encoding="utf-8")
            with SYNC_LOG.open("a", encoding="utf-8") as f:
                f.write(f"{datetime.now().strftime('%m-%d %H:%M:%S')} {msg}\n")
    except Exception:
        pass


def termux_env():
    env = dict(os.environ)
    env["HOME"] = HOME
    env["PREFIX"] = PREFIX
    env["PATH"] = PREFIX + "/bin:" + HOME + "/bin:" + env.get("PATH", "")
    return env


def load_fired():
    d = read_json(FIRED, {})
    return d if isinstance(d, dict) else {}


def save_fired(fired, today):
    cutoff = (today - timedelta(days=1)).isoformat()
    pruned = {k: v for k, v in fired.items() if k.split("|", 1)[0] >= cutoff}
    tmp = FIRED.with_suffix(".json.tmp")
    tmp.write_text(json.dumps(pruned, ensure_ascii=False), encoding="utf-8")
    os.replace(tmp, FIRED)


def fire_raw(nid, title, content, vibrate=600):
    env = termux_env()
    try:
        subprocess.run(
            ["termux-notification", "--id", str(nid), "--title", title,
             "--content", content, "--priority", "high", "--vibrate", str(vibrate), "--sound"],
            env=env, timeout=10, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
            stdin=subprocess.DEVNULL,
        )
        subprocess.run(["termux-vibrate", "-d", str(vibrate), "-f"], env=env, timeout=5,
                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                       stdin=subprocess.DEVNULL)
    except Exception:
        pass


def fire_notification(day, row, title, content):
    fire_raw(10000 + (day - 1) * 100 + (row % 100), title, content)


def ssh_run(remote_cmd, input_bytes=None, timeout=15, as_bytes=False):
    """从手机/平板 SSH 到电脑执行命令；按 config.ini 的 hosts 顺序尝试。"""
    env = termux_env()
    for i, host in enumerate(SSH_HOSTS):
        conn_timeout = SSH_TIMEOUTS[i] if i < len(SSH_TIMEOUTS) else 6
        args = [
            "ssh", "-F", SSH_CONFIG,
            "-o", "BatchMode=yes",
            "-o", f"ConnectTimeout={conn_timeout}",
            "-o", "ServerAliveInterval=5",
            "-o", "ServerAliveCountMax=1",
            host, remote_cmd,
        ]
        try:
            if input_bytes is None:
                p = subprocess.run(args, env=env, timeout=timeout, stdin=subprocess.DEVNULL,
                                   stdout=subprocess.PIPE, stderr=subprocess.PIPE)
            else:
                p = subprocess.run(args, env=env, timeout=timeout, input=input_bytes,
                                   stdout=subprocess.PIPE, stderr=subprocess.PIPE)
            if p.returncode == 0:
                out = p.stdout if as_bytes else p.stdout.decode("utf-8", "replace")
                return True, out, p.stderr.decode("utf-8", "replace")
        except Exception:
            continue
    return False, (b"" if as_bytes else ""), "ssh failed"


def get_role():
    """tablet = 平板（只读，自动同步手机）；phone = 手机（数据源头）。以 config.ini 为准。"""
    role = cfgmod.get(CFG, "server", "role", "phone").strip().lower()
    return "tablet" if role == "tablet" else "phone"


def _valid_state(raw):
    try:
        obj = json.loads(raw.decode("utf-8"))
    except Exception:
        return None
    return obj if isinstance(obj, dict) else None


def push_phone_data():
    """手机：把本地 data.json 推给电脑中转文件（内容没变不发）。"""
    if get_role() != "phone":
        return True
    global _last_push_sha
    with _phone_sync_lock:
        try:
            raw = DATA.read_bytes()
        except Exception:
            return True
        if _valid_state(raw) is None:
            return False
        digest = hashlib.sha1(raw).hexdigest()
        if _last_push_sha == digest:
            return True
        remote = f'"{PY_EXE}" -X utf8 "{pc_script("phone_sync.py")}" --set'
        ok, out, _err = ssh_run(remote, input_bytes=raw, timeout=15)
        sent = False
        if ok:
            try:
                sent = bool(json.loads(out.strip()).get("ok"))
            except Exception:
                sent = False
        if not sent:
            return False
        _last_push_sha = digest
        write_json(PHONE_SYNC_META, {
            "last_push_sha": digest,
            "at": datetime.now().isoformat(timespec="seconds"),
        })
        log("phone data pushed")
        return True


def pull_phone_snapshot():
    """平板：从电脑中转文件拉取手机 data.json，有变化就覆盖本地 data.json。"""
    if get_role() != "tablet":
        return True
    with _phone_sync_lock:
        remote = f'"{PY_EXE}" -X utf8 "{pc_script("phone_sync.py")}" --get'
        ok, raw, _err = ssh_run(remote, timeout=15, as_bytes=True)
        if not ok or not isinstance(raw, (bytes, bytearray)):
            return False
        raw = bytes(raw)
        if _valid_state(raw) is None:
            return False
        try:
            old = DATA.read_bytes()
        except Exception:
            old = b""
        if old == raw:
            return True
        tmp = DATA.with_suffix(".json.tmp")
        tmp.write_bytes(raw)
        os.replace(tmp, DATA)
        log("phone data synced")
        return True


def phone_sync_loop():
    """手机盯本地改动并推送；平板定期拉取手机快照。"""
    time.sleep(3)
    while True:
        try:
            if get_role() == "tablet":
                ok = pull_phone_snapshot()
                time.sleep(MIRROR_INTERVAL if ok else 15)
            else:
                ok = push_phone_data()
                time.sleep(3 if ok else 10)
        except Exception:
            time.sleep(10)


def fetch_daily(date_s):
    """拉取指定日期的每日主线定时任务，成功后覆盖本地缓存。"""
    if not DATE_RE.match(date_s):
        return False
    remote = f'"{PY_EXE}" -X utf8 "{pc_script("export_daily_tasks.py")}" --date {date_s}'
    ok, out, _err = ssh_run(remote)
    if not ok:
        return False
    try:
        data = json.loads(out.strip())
        if data.get("date") != date_s:
            return False
        tasks = []
        for item in data.get("tasks", []):
            hm = str(item.get("time", ""))
            task = str(item.get("task", "")).strip()
            end = str(item.get("end", "") or "")
            if re.match(r"^\d{2}:\d{2}$", hm) and task:
                entry = {"time": hm, "task": task}
                if re.match(r"^\d{2}:\d{2}$", end):
                    entry["end"] = end
                tasks.append(entry)
        old = read_json(DAILY, {})
        write_json(DAILY, {
            "date": date_s,
            "fetched_at": datetime.now().isoformat(timespec="seconds"),
            "tasks": tasks,
        })
        if old.get("date") != date_s or old.get("tasks") != tasks:
            log(f"daily sync {date_s}: {len(tasks)} tasks")
        return True
    except Exception:
        return False


def check_due(now=None):
    now = now or datetime.now()
    today = now.date()
    now_hm = now.strftime("%H:%M")
    with _fired_lock:
        fired = load_fired()
        changed = False
        ref_hm_tasks = set()
        # 1) 反思表里的「时间 任务」
        day = (today - START).days + 1
        if 1 <= day <= DAYS:
            state = read_json(DATA, {})
            rows = state.get(str(day)) if isinstance(state, dict) else None
            if isinstance(rows, list):
                for i, item in enumerate(rows):
                    if not isinstance(item, dict):
                        continue
                    content = str(item.get("content", "") or "").strip()
                    parsed = parse_time(content)
                    if not parsed:
                        continue
                    hm, task = parsed
                    if hm != now_hm:
                        continue
                    if plan_parse.is_rule_line(task):
                        continue
                    ref_hm_tasks.add((hm, task))
                    key = f"{today.isoformat()}|{hm}|{i}|{content}"
                    if key in fired:
                        continue
                    fire_notification(day, i, "任务提醒", f"{hm} {task}")
                    fired[key] = now.isoformat(timespec="seconds")
                    changed = True
        # 2) 电脑「每日主线.md」同步来的任务
        daily = read_json(DAILY, {})
        if isinstance(daily, dict) and daily.get("date") == today.isoformat():
            tasks = daily.get("tasks")
            if isinstance(tasks, list):
                for i, item in enumerate(tasks):
                    if not isinstance(item, dict):
                        continue
                    hm = str(item.get("time", ""))
                    task = str(item.get("task", "")).strip()
                    if hm != now_hm or not task or plan_parse.is_rule_line(task):
                        continue
                    key = f"{today.isoformat()}|main|{hm}|{task}"
                    if key in fired:
                        continue
                    if (hm, task) in ref_hm_tasks:
                        # 反思表里同一时间同一任务已提醒，不再重复弹
                        fired[key] = now.isoformat(timespec="seconds")
                        changed = True
                        continue
                    fire_raw(20000 + (i % 100), "每日主线提醒", f"{hm} {task}")
                    fired[key] = now.isoformat(timespec="seconds")
                    changed = True
        # 3) 每周日多次第二大脑同步提醒
        if today.weekday() == 6:
            for idx, slot in enumerate(SAVE_REMIND_TIMES):
                if now_hm != slot:
                    continue
                key = f"{today.isoformat()}|saveremind|{slot}"
                if key in fired:
                    continue
                fire_raw(
                    30000 + idx,
                    "每周第二大脑提醒",
                    "记得把本周内容传到第二大脑（Obsidian）里面，顺便确认「60 天反思」今天内容已保存。",
                )
                fired[key] = now.isoformat(timespec="seconds")
                changed = True
        if changed:
            save_fired(fired, today)


def week_bounds(d):
    monday = d - timedelta(days=d.weekday())
    return monday, monday + timedelta(days=6)


def week_id_of(d):
    iso = d.isocalendar()
    return f"{iso[0]}-W{iso[1]:02d}"


def one_line(s):
    return re.sub(r"\s*\n\s*", " / ", str(s or "").strip())


def get_reflection(state, day):
    """取某天的每日反思文本（存在 state["_reflect"][day]）。"""
    if not isinstance(state, dict):
        return ""
    refl = state.get("_reflect")
    if not isinstance(refl, dict):
        return ""
    text = refl.get(str(day))
    if not isinstance(text, str):
        return ""
    return text.strip()


def build_weekly_md(week_start, now=None):
    now = now or datetime.now()
    week_end = week_start + timedelta(days=6)
    wid = week_id_of(week_start)
    state = read_json(DATA, {})
    period_days = []
    days_with_records = []
    total_plan = 0
    total_remark = 0
    body_parts = []
    for offset in range(7):
        d = week_start + timedelta(days=offset)
        if not (START <= d <= START + timedelta(days=DAYS - 1)):
            continue
        period_days.append(d)
        day = (d - START).days + 1
        rows = state.get(str(day)) if isinstance(state, dict) else None
        items = []
        if isinstance(rows, list):
            for item in rows:
                if not isinstance(item, dict):
                    continue
                content = one_line(item.get("content", ""))
                remark = one_line(item.get("remark", ""))
                if content or remark:
                    items.append((content, remark))
        reflection = get_reflection(state, day)
        if not items and not reflection:
            continue
        days_with_records.append(d)
        lines = [f"### {d.month}.{d.day:02d} 周{'一二三四五六日'[d.weekday()]}"]
        for content, remark in items:
            if content:
                total_plan += 1
                lines.append(f"- 计划：{content}")
                if remark:
                    total_remark += 1
                    lines.append(f"  - 实际：{remark}")
            else:
                total_remark += 1
                lines.append(f"- 实际：{remark}")
        if reflection:
            lines.append(f"- 反思：{one_line(reflection)}")
        body_parts.append("\n".join(lines))
    missing = [d for d in period_days if d not in days_with_records]
    missing_text = "、".join(f"{d.month}.{d.day:02d}" for d in missing) if missing else "无"
    period_text = "、".join(f"{d.month}.{d.day:02d}" for d in period_days) if period_days else "无"
    range_text = f"{week_start.month}.{week_start.day:02d}–{week_end.month}.{week_end.day:02d}"
    header = [
        "---",
        "type: 周复盘",
        f"week: {wid}",
        f"range: {week_start.isoformat()} ~ {week_end.isoformat()}",
        "source: 60天反思",
        f'generated: "{now.strftime("%Y-%m-%d %H:%M")}"',
        "---",
        "",
        f"# 周复盘 · {wid}（{range_text}）",
        "",
        f"> 自动整理自「{TITLE}」 · 生成于 {now.strftime('%Y-%m-%d %H:%M')}",
        "",
        "## 概况",
        "",
        f"- 本周在周期内的日子：{period_text}（共 {len(period_days)} 天）",
        f"- 有记录的天数：{len(days_with_records)} / {len(period_days)}",
        f"- 计划条目：{total_plan} 条 · 写了实际/备注：{total_remark} 条",
        f"- 没填的日子：{missing_text}",
        "",
        "## 每日记录",
        "",
    ]
    if body_parts:
        header.append("\n\n".join(body_parts))
    else:
        header.append("本周还没有记录。")
    header.append("")
    return "\n".join(header)


def generate_weekly_if_due(now=None):
    now = now or datetime.now()
    target = None
    if now.weekday() == 6 and now.time() >= dtime(23, 30):
        target = now.date() - timedelta(days=6)
    elif now.weekday() == 0 and now.time() < dtime(12, 0):
        target = now.date() - timedelta(days=7)
    if target is None:
        return None
    if target + timedelta(days=6) < START or target > START + timedelta(days=DAYS - 1):
        return None
    wid = week_id_of(target)
    done = read_json(WEEKLY_DONE, {})
    if isinstance(done, dict) and wid in done:
        return None
    md = build_weekly_md(target, now)
    WEEKLY_DIR.mkdir(parents=True, exist_ok=True)
    path = WEEKLY_DIR / f"{wid}.md"
    path.write_text(md, encoding="utf-8", newline="\n")
    if not isinstance(done, dict):
        done = {}
    done[wid] = {"generated_at": now.isoformat(timespec="seconds"), "status": "pending"}
    write_json(WEEKLY_DONE, done)
    log(f"weekly generated {wid}")
    return wid


def send_pending_weekly():
    if not WEEKLY_DIR.exists():
        return True
    ok_all = True
    for path in sorted(WEEKLY_DIR.glob("*.md")):
        wid = path.stem
        if not WEEK_RE.match(wid):
            continue
        try:
            raw = path.read_bytes()
        except Exception:
            continue
        remote = f'"{PY_EXE}" -X utf8 "{pc_script("receive_weekly.py")}" --week {wid}'
        ok, out, _err = ssh_run(remote, input_bytes=raw)
        sent = False
        if ok:
            try:
                sent = bool(json.loads(out.strip()).get("ok"))
            except Exception:
                sent = False
        if sent:
            sent_dir = WEEKLY_DIR / "sent"
            sent_dir.mkdir(parents=True, exist_ok=True)
            try:
                os.replace(path, sent_dir / path.name)
            except Exception:
                pass
            done = read_json(WEEKLY_DONE, {})
            if not isinstance(done, dict):
                done = {}
            info = done.get(wid) if isinstance(done.get(wid), dict) else {}
            info["status"] = "sent"
            info["sent_at"] = datetime.now().isoformat(timespec="seconds")
            done[wid] = info
            write_json(WEEKLY_DONE, done)
            log(f"weekly sent {wid}")
            fire_raw(30050, "周复盘已生成", f"{wid} 已写入 Obsidian：日记/周复盘-{wid}.md")
        else:
            ok_all = False
    return ok_all


def build_daily_block(d, state):
    """把某天的反思整理成日记里的一段 Markdown；没内容返回 None。"""
    day = (d - START).days + 1
    if not (1 <= day <= DAYS):
        return None
    rows = state.get(str(day)) if isinstance(state, dict) else None
    lines = []
    if isinstance(rows, list):
        for item in rows:
            if not isinstance(item, dict):
                continue
            content = one_line(item.get("content", ""))
            remark = one_line(item.get("remark", ""))
            if content:
                lines.append(f"- 计划：{content}")
                if remark:
                    lines.append(f"  - 实际：{remark}")
            elif remark:
                lines.append(f"- 实际：{remark}")
    reflection = get_reflection(state, day)
    if not lines and not reflection:
        return None
    if reflection:
        if lines:
            lines.append("")
        lines.append("**今日反思**")
        lines.append("")
        lines.extend(reflection.splitlines())
    return "\n".join(lines) + "\n"


def sync_dailies(now=None):
    """把今天及以前填过的反思同步成 Obsidian 日记/YYYY-MM-DD.md（内容没变不发）。"""
    now = now or datetime.now()
    today = now.date()
    state = read_json(DATA, {})
    if not isinstance(state, dict):
        return True
    synced = read_json(DIARY_SYNC, {})
    if not isinstance(synced, dict):
        synced = {}
    ok_all = True
    for day_num in range(1, DAYS + 1):
        d = START + timedelta(days=day_num - 1)
        if d > today:
            continue
        body = build_daily_block(d, state)
        if not body:
            continue
        ds = d.isoformat()
        digest = hashlib.sha1(body.encode("utf-8")).hexdigest()
        if synced.get(ds) == digest:
            continue
        if not DATE_RE.match(ds):
            continue
        remote = f'"{PY_EXE}" -X utf8 "{pc_script("receive_daily.py")}" --date {ds}'
        ok, out, _err = ssh_run(remote, input_bytes=body.encode("utf-8"))
        sent = False
        if ok:
            try:
                sent = bool(json.loads(out.strip()).get("ok"))
            except Exception:
                sent = False
        if sent:
            synced[ds] = digest
            write_json(DIARY_SYNC, synced)
            log(f"daily note synced {ds}")
        else:
            ok_all = False
            break
    return ok_all


def target_backup_sunday(now):
    """周日 23:30 后备份当天，周一 12:00 前补备份上一次周日的数据。"""
    if now.weekday() == 6 and now.time() >= dtime(23, 30):
        return now.date()
    if now.weekday() == 0 and now.time() < dtime(12, 0):
        return now.date() - timedelta(days=1)
    return None


def send_backup(date_s, raw):
    """把备份数据经 SSH 发给电脑 receive_backup.py，成功返回 True。"""
    remote = f'"{PY_EXE}" -X utf8 "{pc_script("receive_backup.py")}" --date {date_s}'
    ok, out, _err = ssh_run(remote, input_bytes=raw)
    if not ok:
        return False
    try:
        return bool(json.loads(out.strip()).get("ok"))
    except Exception:
        return False


def backup_weekly_if_due(now=None):
    """每周自动备份 data.json 到本机 backups/ 和电脑 backups/，PC 离线时下轮重试。"""
    now = now or datetime.now()
    done = read_json(BACKUP_DONE, {})
    if not isinstance(done, dict):
        done = {}
    target = target_backup_sunday(now)
    if target is not None:
        wid = week_id_of(target)
        info = done.get(wid) if isinstance(done.get(wid), dict) else {}
        if info.get("status") != "sent":
            raw = None
            try:
                raw = DATA.read_bytes()
                json.loads(raw.decode("utf-8"))
            except Exception:
                raw = None
            if raw is not None:
                try:
                    BACKUP_DIR.mkdir(parents=True, exist_ok=True)
                    local_path = BACKUP_DIR / f"data-{target.isoformat()}.json"
                    tmp = local_path.with_suffix(".json.tmp")
                    tmp.write_bytes(raw)
                    os.replace(tmp, local_path)
                except Exception:
                    pass
                if send_backup(target.isoformat(), raw):
                    done[wid] = {
                        "status": "sent",
                        "date": target.isoformat(),
                        "at": now.isoformat(timespec="seconds"),
                    }
                    write_json(BACKUP_DONE, done)
                    log(f"weekly backup sent {wid} {target.isoformat()}")
                elif info.get("status") != "pending":
                    done[wid] = {"status": "pending", "date": target.isoformat()}
                    write_json(BACKUP_DONE, done)
                    log(f"weekly backup pending {wid}")
    ok_all = True
    changed = False
    for wid, info in list(done.items()):
        if not isinstance(info, dict) or info.get("status") != "pending":
            continue
        date_s = str(info.get("date", ""))
        if not DATE_RE.match(date_s):
            continue
        try:
            raw = (BACKUP_DIR / f"data-{date_s}.json").read_bytes()
            json.loads(raw.decode("utf-8"))
        except Exception:
            ok_all = False
            continue
        if send_backup(date_s, raw):
            info["status"] = "sent"
            info["at"] = now.isoformat(timespec="seconds")
            done[wid] = info
            changed = True
            log(f"weekly backup sent {wid} {date_s}")
        else:
            ok_all = False
    if changed:
        write_json(BACKUP_DONE, done)
    return ok_all


def scheduler_loop():
    while True:
        try:
            check_due()
        except Exception:
            pass
        time.sleep(5)


def sync_loop():
    time.sleep(2)
    while True:
        ok = True
        try:
            now = datetime.now()
            daily_ok = fetch_daily(now.date().isoformat())
            if get_role() == "tablet":
                # 平板只读、以手机为准：日记/周复盘/周备份只由手机执行
                ok = daily_ok
            else:
                generate_weekly_if_due(now)
                weekly_ok = send_pending_weekly()
                diary_ok = sync_dailies(now)
                backup_ok = backup_weekly_if_due(now)
                ok = weekly_ok and diary_ok and backup_ok and daily_ok
        except Exception:
            ok = False
        time.sleep(SYNC_OK_INTERVAL if ok else SYNC_FAIL_INTERVAL)


class Handler(http.server.BaseHTTPRequestHandler):
    def _send(self, code, body, ctype):
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        if self.path == "/" or self.path.startswith("/index.html"):
            f = BASE / "index.html"
            if f.exists():
                self._send(200, f.read_bytes(), "text/html; charset=utf-8")
            else:
                self._send(404, b"not found", "text/plain; charset=utf-8")
        elif self.path == "/api/role":
            self._send(200, json.dumps({"role": get_role()}).encode("utf-8"),
                       "application/json; charset=utf-8")
        elif self.path == "/api/meta":
            meta = {
                "title": TITLE,
                "start_date": START.isoformat(),
                "days": DAYS,
                "role": get_role(),
            }
            self._send(200, json.dumps(meta, ensure_ascii=False).encode("utf-8"),
                       "application/json; charset=utf-8")
        elif self.path.startswith("/api/data"):
            try:
                body = DATA.read_bytes()
            except FileNotFoundError:
                body = b"{}"
            self._send(200, body, "application/json; charset=utf-8")
        else:
            self._send(404, b"not found", "text/plain; charset=utf-8")

    def do_POST(self):
        if not self.path.startswith("/api/data"):
            self._send(404, b"not found", "text/plain; charset=utf-8")
            return
        if get_role() == "tablet":
            body = json.dumps({"error": "readonly", "message": "平板只读，请到手机修改"},
                              ensure_ascii=False).encode("utf-8")
            self._send(409, body, "application/json; charset=utf-8")
            return
        ctype = (self.headers.get("Content-Type") or "").split(";", 1)[0].strip().lower()
        if ctype != "application/json":
            self._send(415, b'{"error":"need application/json"}', "application/json; charset=utf-8")
            return
        if self.headers.get("Sec-Fetch-Site") in ("cross-site", "same-site"):
            self._send(403, b'{"error":"forbidden origin"}', "application/json; charset=utf-8")
            return
        origin = self.headers.get("Origin")
        if origin:
            from urllib.parse import urlsplit
            o = urlsplit(origin)
            host = (self.headers.get("Host") or "").lower()
            if o.netloc.lower() != host or (o.hostname or "").lower() not in ("127.0.0.1", "localhost", "::1"):
                self._send(403, b'{"error":"forbidden origin"}', "application/json; charset=utf-8")
                return
        try:
            n = int(self.headers.get("Content-Length", "0"))
        except ValueError:
            n = -1
        if n < 0 or n > 2_000_000:
            self._send(413 if n > 2_000_000 else 400, b'{"error":"bad length"}', "application/json; charset=utf-8")
            return
        raw = self.rfile.read(n)
        try:
            obj = json.loads(raw.decode("utf-8"))
        except Exception:
            self._send(400, b'{"error":"bad json"}', "application/json; charset=utf-8")
            return
        if not isinstance(obj, dict):
            self._send(400, b'{"error":"need json object"}', "application/json; charset=utf-8")
            return
        tmp = DATA.with_suffix(".json.tmp")
        with _write_lock:
            tmp.write_bytes(raw)
            os.replace(tmp, DATA)
        self._send(200, b'{"ok":true}', "application/json; charset=utf-8")
        if get_role() == "phone":
            threading.Thread(target=push_phone_data, daemon=True).start()

    def log_message(self, fmt, *args):
        pass


class Server(socketserver.ThreadingTCPServer):
    allow_reuse_address = True
    daemon_threads = True
    address_family = socket.AF_INET6 if HOST == "::1" else socket.AF_INET


if __name__ == "__main__":
    if HOST not in ("127.0.0.1", "localhost", "::1"):
        sys.stderr.write("出于安全考虑，[server] host 只能填 127.0.0.1 / localhost / ::1\n")
        sys.exit(1)
    threading.Thread(target=scheduler_loop, daemon=True).start()
    threading.Thread(target=sync_loop, daemon=True).start()
    threading.Thread(target=phone_sync_loop, daemon=True).start()
    with Server((HOST, PORT), Handler) as httpd:
        httpd.serve_forever()
