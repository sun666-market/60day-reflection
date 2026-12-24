#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""14 天反思 本地网页服务：监听本机端口，数据存同目录 data.json。
所有个人路径/端口/周期/SSH 主机都从 config.ini 读取（见 config.example.ini）。
同时：
1. 扫描「计划做什么」里带时间的行（如 14:00 写论文），到点在手机弹提醒。
2. 定时从电脑「每日主线.md」拉取带时间的任务，到点弹提醒。
3. 每周日 23:30 把本周反思整理成一页周复盘，发给电脑写进 Obsidian 日记/。
4. 每周日自动备份 data.json 到本机 backups/ 和电脑 backups/，并周日多次弹提醒。
5. 手机把 data.json 推到电脑中转，平板只读拉取（以手机为准）。"""
import copy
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
TITLE = cfgmod.get(CFG, "general", "title", "该干正事了")
# 兼容旧 config.ini 里遗留的「60 天」标题
TITLE = str(TITLE).replace("60 天", "14 天").replace("60天", "14天")
ROUND_DAYS = 14
MAX_HISTORY = 100
MAX_BODY = 24_000_000
MAX_DATA_FILE = 24_000_000
# 旧版固定周期配置：只在 data.json 没有 _round 时作为兜底/迁移来源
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
_last_due_data_error = None


def _valid_round_meta(raw):
    """解析并校验 {"no","start","days"}；无效返回 None。"""
    if not isinstance(raw, dict):
        return None
    try:
        start = date.fromisoformat(str(raw.get("start", "")))
        days = int(raw.get("days"))
        no = int(raw.get("no"))
    except Exception:
        return None
    if days < 1 or days > 366 or no < 1:
        return None
    return {"no": no, "start": start, "days": days}


def active_round(state=None):
    """当前轮次；没有 _round 时按旧版固定周期兜底（兼容旧数据/测试）。"""
    if state is None:
        state = read_state()
    meta = _valid_round_meta(state.get("_round")) if isinstance(state, dict) else None
    if meta is not None:
        return meta
    return {"no": 1, "start": START, "days": DAYS}


def _round_has_data(state):
    if not isinstance(state, dict):
        return False
    refl = state.get("_reflect")
    if isinstance(refl, dict):
        for v in refl.values():
            if isinstance(v, str) and v.strip():
                return True
    locked = state.get("_locked")
    if isinstance(locked, dict):
        for v in locked.values():
            if v:
                return True
    for k, rows in state.items():
        if not re.fullmatch(r"\d+", str(k)) or not isinstance(rows, list):
            continue
        for item in rows:
            if not isinstance(item, dict):
                continue
            for field in ("content", "remark"):
                v = item.get(field)
                if isinstance(v, str) and v.strip():
                    return True
    return False


def _round_snapshot(state):
    out = {}
    if not isinstance(state, dict):
        return out
    for k, v in state.items():
        if re.fullmatch(r"\d+", str(k)) or k in ("_reflect", "_locked"):
            out[k] = copy.deepcopy(v)
    return out


def _round_history(state):
    hist = state.get("_history") if isinstance(state, dict) else None
    return copy.deepcopy(hist) if isinstance(hist, list) else []


def _max_history_no(hist):
    m = 0
    for item in hist if isinstance(hist, list) else []:
        if isinstance(item, dict):
            try:
                m = max(m, int(item.get("no", 0)))
            except Exception:
                pass
    return m


def _archive_entry(no, start, days, data, legacy, archived_at):
    entry = {
        "no": no,
        "start": start.isoformat(),
        "end": (start + timedelta(days=max(1, days) - 1)).isoformat(),
        "days": days,
        "archivedAt": archived_at,
        "data": data,
    }
    if legacy:
        entry["legacy"] = True
    return entry


def _round_meta_json(no, start, days):
    return {"no": no, "start": start.isoformat(), "days": days}


def _cap_history(hist):
    if not isinstance(hist, list):
        return []
    if len(hist) <= MAX_HISTORY:
        return hist
    return hist[-MAX_HISTORY:]


def _ensure_round_state(state, today, now_iso):
    """首次运行建立第 1 轮（今天=第 1 天，14 天）；旧数据归档到 _history 后从今天开新轮。"""
    if isinstance(state, dict) and _valid_round_meta(state.get("_round")) is not None:
        return state
    s = state if isinstance(state, dict) else {}
    hist = _round_history(s)
    next_no = _max_history_no(hist) + 1
    if _round_has_data(s):
        meta = active_round(s)
        hist.append(_archive_entry(next_no, meta["start"], meta["days"],
                                   _round_snapshot(s), True, now_iso))
        next_no += 1
    hist = _cap_history(hist)
    out = {"_round": _round_meta_json(next_no, today, ROUND_DAYS)}
    if hist:
        out["_history"] = hist
    return out


def ensure_round_initialized(today=None):
    """手机端启动时调用：保证 data.json 里已有当前轮次（必要时迁移旧数据）。"""
    today = today or date.today()
    now_iso = datetime.now().isoformat(timespec="seconds")
    with _write_lock:
        prev = read_state()
        out = _ensure_round_state(prev, today, now_iso)
        if out is not prev:
            write_state(out, backup=True)
        return out


def _next_round_state(state, today, archived_at):
    s = state if isinstance(state, dict) else {}
    # 未初始化（或旧数据）时不归档刚生成的空轮，只做初始化/迁移。
    if _valid_round_meta(s.get("_round")) is None:
        return _ensure_round_state(s, today, archived_at)
    cur = active_round(s)
    hist = _round_history(s)
    next_no = max(_max_history_no(hist), cur["no"]) + 1
    hist.append(_archive_entry(cur["no"], cur["start"], cur["days"],
                               _round_snapshot(s), False, archived_at))
    hist = _cap_history(hist)
    return {
        "_round": _round_meta_json(next_no, today, ROUND_DAYS),
        "_history": hist,
    }


def start_next_round(today=None, archived_at=None):
    """归档当前轮次并从今天开启下一轮 14 天（保留全部历史）。"""
    today = today or date.today()
    archived_at = archived_at or datetime.now().isoformat(timespec="seconds")
    with _write_lock:
        prev = read_state()
        out = _next_round_state(prev, today, archived_at)
        write_state(out, backup=True)
        return out


def pc_script(name):
    """电脑端脚本路径：<pc.root>/pc/<name>（root 为空时只用文件名）。"""
    return f"{PC_ROOT}/pc/{name}" if PC_ROOT else name


parse_time = plan_parse.parse_time


class DataLoadError(Exception):
    def __init__(self, code, message=""):
        super().__init__(message or code)
        self.code = code


def data_error_message(code):
    if code in ("data_corrupt", "data_unreadable"):
        return "数据文件无法读取，已停止操作以保护原有数据"
    return "数据文件过大，已停止操作以保护原有数据"


def read_state(path=None):
    """严格读取 data.json：不存在=空状态；损坏/过大/不可读抛 DataLoadError（绝不返回 {} 覆盖原数据）。"""
    path = path or DATA
    try:
        st = path.stat()
    except FileNotFoundError:
        return {}
    except OSError as e:
        raise DataLoadError("data_unreadable", str(e))
    if not path.is_file():
        raise DataLoadError("data_unreadable", "not a regular file")
    if st.st_size > MAX_DATA_FILE:
        raise DataLoadError("data_too_large", "file too large")
    try:
        raw = path.read_bytes()
    except OSError as e:
        raise DataLoadError("data_unreadable", str(e))
    if len(raw) > MAX_DATA_FILE:
        raise DataLoadError("data_too_large", "file too large")
    if not raw:
        raise DataLoadError("data_corrupt", "empty file")
    try:
        obj = json.loads(raw.decode("utf-8"))
    except Exception as e:
        raise DataLoadError("data_corrupt", str(e))
    if not isinstance(obj, dict):
        raise DataLoadError("data_corrupt", "not a json object")
    return obj


def backup_data_file():
    """轮次切换前把 data.json 复制为 data.json.bak，便于异常时人工恢复。"""
    try:
        if not DATA.is_file():
            return
        raw = DATA.read_bytes()
        if len(raw) > MAX_DATA_FILE:
            return
        tmp = DATA.with_name(DATA.name + ".bak.tmp")
        tmp.write_bytes(raw)
        os.replace(tmp, DATA.with_name(DATA.name + ".bak"))
    except Exception:
        pass


def encode_state(obj):
    raw = json.dumps(obj, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    if len(raw) > MAX_DATA_FILE:
        raise DataLoadError("data_too_large", "data too large")
    return raw


def write_state(obj, backup=False):
    raw = encode_state(obj)
    if backup:
        backup_data_file()
    DATA.parent.mkdir(parents=True, exist_ok=True)
    tmp = DATA.with_suffix(".json.tmp")
    tmp.write_bytes(raw)
    os.replace(tmp, DATA)


def _round_mismatch(prev, client_round):
    """页面带来的 _round 与服务端当前轮次不一致（缺失/过期标签页/丢响应）时返回 True。"""
    if not isinstance(prev, dict):
        return False
    sm = _valid_round_meta(prev.get("_round"))
    if sm is None:
        return False
    if client_round is None:
        return True
    cm = _valid_round_meta(client_round)
    if cm is None:
        return True
    return cm["no"] != sm["no"] or cm["start"] != sm["start"] or cm["days"] != sm["days"]


def read_json(path, default):
    try:
        return json.loads(path.read_text(encoding="utf-8"))
    except Exception:
        return default


def write_json(path, obj):
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_suffix(path.suffix + ".tmp")
    tmp.write_text(json.dumps(obj, ensure_ascii=False, separators=(",", ":")), encoding="utf-8")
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
        global _last_due_data_error
        try:
            state = read_state()
            _last_due_data_error = None
            rnd = active_round(state)
            day = (today - rnd["start"]).days + 1
            if 1 <= day <= rnd["days"]:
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
        except DataLoadError as e:
            # 数据文件坏了不能拖垮电脑主线提醒和周日提醒；只跳过反思表提醒并记一次日志。
            if _last_due_data_error != e.code:
                _last_due_data_error = e.code
                log(f"check_due skipped reflection reminders: data {e.code}")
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
                    "记得把本周内容传到第二大脑（Obsidian）里面，顺便确认「该干正事了」今天内容已保存。",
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


def _round_day_at(state, d):
    """查找日期 d 所属的轮次与第几天：优先当前轮，其次历史归档轮。返回 (data, day_num) 或 None。"""
    if not isinstance(state, dict):
        return None
    meta = _valid_round_meta(state.get("_round"))
    if meta is not None:
        r_start, r_days = meta["start"], meta["days"]
    else:
        r_start, r_days = START, max(1, DAYS)
    if r_start <= d <= r_start + timedelta(days=r_days - 1):
        return state, (d - r_start).days + 1
    hist = state.get("_history")
    if isinstance(hist, list):
        for h in reversed(hist):
            if not isinstance(h, dict):
                continue
            try:
                h_start = date.fromisoformat(str(h.get("start", "")))
                h_days = int(h.get("days"))
            except Exception:
                continue
            if h_days < 1 or h_days > 366:
                continue
            if h_start <= d <= h_start + timedelta(days=h_days - 1):
                data = h.get("data")
                return (data if isinstance(data, dict) else {}), (d - h_start).days + 1
    return None


def _round_dates(state, upto=None):
    """当前轮 + 历史轮次里所有（可选的 <= upto）日期，升序去重。"""
    ranges = []
    if isinstance(state, dict):
        hist = state.get("_history")
        if isinstance(hist, list):
            for h in hist:
                if not isinstance(h, dict):
                    continue
                try:
                    h_start = date.fromisoformat(str(h.get("start", "")))
                    h_days = int(h.get("days"))
                except Exception:
                    continue
                if 1 <= h_days <= 366:
                    ranges.append((h_start, h_days))
        meta = _valid_round_meta(state.get("_round"))
        if meta is not None:
            ranges.append((meta["start"], meta["days"]))
        else:
            ranges.append((START, max(1, DAYS)))
    days = set()
    for r_start, r_days in ranges:
        for i in range(r_days):
            d = r_start + timedelta(days=i)
            if upto is None or d <= upto:
                days.add(d)
    return sorted(days)


def build_weekly_md(week_start, now=None):
    now = now or datetime.now()
    week_end = week_start + timedelta(days=6)
    wid = week_id_of(week_start)
    state = read_state()
    period_days = []
    days_with_records = []
    total_plan = 0
    total_remark = 0
    body_parts = []
    for offset in range(7):
        d = week_start + timedelta(days=offset)
        found = _round_day_at(state, d)
        if not found:
            continue
        rdata, day = found
        period_days.append(d)
        rows = rdata.get(str(day))
        items = []
        if isinstance(rows, list):
            for item in rows:
                if not isinstance(item, dict):
                    continue
                content = one_line(item.get("content", ""))
                remark = one_line(item.get("remark", ""))
                if content or remark:
                    items.append((content, remark))
        reflection = get_reflection(rdata, day)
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
        "source: 14天反思",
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
    state = read_state()
    if not any(_round_day_at(state, target + timedelta(days=i)) for i in range(7)):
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
    """把某天的反思整理成日记里的一段 Markdown；没内容返回 None（含历史轮次）。"""
    found = _round_day_at(state, d)
    if not found:
        return None
    rdata, day = found
    rows = rdata.get(str(day))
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
    reflection = get_reflection(rdata, day)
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
    state = read_state()
    if not isinstance(state, dict):
        return True
    synced = read_json(DIARY_SYNC, {})
    if not isinstance(synced, dict):
        synced = {}
    ok_all = True
    for d in _round_dates(state, today):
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


def _safe_sync_job(name, fn, *args):
    """一个同步子任务失败不能拖垮其他任务；记录原因后继续。"""
    try:
        return bool(fn(*args))
    except DataLoadError as e:
        log(f"sync {name} skipped: data {e.code}")
        return False
    except Exception as e:
        log(f"sync {name} failed: {type(e).__name__}: {e}")
        return False


def sync_loop():
    time.sleep(2)
    while True:
        ok = True
        try:
            now = datetime.now()
            daily_ok = _safe_sync_job("daily", fetch_daily, now.date().isoformat())
            if get_role() == "tablet":
                # 平板只读、以手机为准：日记/周复盘/周备份只由手机执行
                ok = daily_ok
            else:
                gen_ok = _safe_sync_job("weekly_gen", lambda t: (generate_weekly_if_due(t), True)[1], now)
                weekly_ok = _safe_sync_job("weekly_send", send_pending_weekly)
                diary_ok = _safe_sync_job("diaries", sync_dailies, now)
                backup_ok = _safe_sync_job("backup", backup_weekly_if_due, now)
                ok = gen_ok and weekly_ok and diary_ok and backup_ok and daily_ok
        except Exception as e:
            log(f"sync loop failed: {type(e).__name__}: {e}")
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

    def _send_json(self, code, obj):
        self._send(code, json.dumps(obj, ensure_ascii=False).encode("utf-8"),
                   "application/json; charset=utf-8")

    def _send_data_error(self, e):
        self._send_json(500, {"ok": False, "error": e.code,
                              "message": data_error_message(e.code)})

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
            try:
                state = read_state()
            except DataLoadError as e:
                self._send_data_error(e)
                return
            rnd = active_round(state)
            hist = state.get("_history") if isinstance(state, dict) else None
            meta = {
                "title": TITLE,
                "start_date": rnd["start"].isoformat(),
                "days": rnd["days"],
                "round": rnd["no"],
                "role": get_role(),
                "history_count": len(hist) if isinstance(hist, list) else 0,
                "has_history": isinstance(hist, list) and len(hist) > 0,
            }
            self._send(200, json.dumps(meta, ensure_ascii=False).encode("utf-8"),
                       "application/json; charset=utf-8")
        elif self.path.startswith("/api/data"):
            try:
                read_state()
                body = DATA.read_bytes()
            except FileNotFoundError:
                body = b"{}"
            except DataLoadError as e:
                self._send_data_error(e)
                return
            except OSError as e:
                self._send_data_error(DataLoadError("data_unreadable", str(e)))
                return
            self._send(200, body, "application/json; charset=utf-8")
        else:
            self._send(404, b"not found", "text/plain; charset=utf-8")

    def do_POST(self):
        if self.path not in ("/api/data", "/api/round/next"):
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
        if n < 0 or n > MAX_BODY:
            self._send(413 if n > MAX_BODY else 400, b'{"error":"bad length"}', "application/json; charset=utf-8")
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
        if self.path == "/api/round/next":
            client_round = obj.get("_round")
            with _write_lock:
                try:
                    prev = read_state()
                except DataLoadError as e:
                    self._send_data_error(e)
                    return
                if _round_mismatch(prev, client_round):
                    self._send_json(409, {"error": "round_changed", "message": "轮次已变更，请刷新页面"})
                    return
                out = _next_round_state(prev, datetime.now().date(),
                                        datetime.now().isoformat(timespec="seconds"))
                try:
                    write_state(out, backup=True)
                except DataLoadError as e:
                    self._send_json(413, {"ok": False, "error": e.code,
                                          "message": "数据过大，未能开始下一轮"})
                    return
                except OSError:
                    self._send_json(500, {"ok": False})
                    return
            body = json.dumps({"ok": True, "state": out}, ensure_ascii=False).encode("utf-8")
            self._send(200, body, "application/json; charset=utf-8")
        else:
            client_round = obj.get("_round")
            with _write_lock:
                try:
                    prev = read_state()
                except DataLoadError as e:
                    self._send_data_error(e)
                    return
                if _round_mismatch(prev, client_round):
                    self._send_json(409, {"error": "round_changed", "message": "轮次已变更，请刷新页面"})
                    return
                # 轮次元数据由服务端维护，普通保存不能覆盖或清掉
                prev_meta = prev if isinstance(prev, dict) else {}
                for k in ("_round", "_history"):
                    obj.pop(k, None)
                    if k in prev_meta:
                        obj[k] = prev_meta[k]
                try:
                    raw2 = encode_state(obj)
                except DataLoadError as e:
                    self._send_json(413, {"ok": False, "error": e.code,
                                          "message": "数据过大，未能保存"})
                    return
                try:
                    tmp = DATA.with_suffix(".json.tmp")
                    tmp.write_bytes(raw2)
                    os.replace(tmp, DATA)
                except OSError:
                    self._send_json(500, {"ok": False})
                    return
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
    if get_role() == "phone":
        try:
            ensure_round_initialized()
        except Exception as e:
            log(f"round init failed: {e}")
    threading.Thread(target=scheduler_loop, daemon=True).start()
    threading.Thread(target=sync_loop, daemon=True).start()
    threading.Thread(target=phone_sync_loop, daemon=True).start()
    with Server((HOST, PORT), Handler) as httpd:
        httpd.serve_forever()
