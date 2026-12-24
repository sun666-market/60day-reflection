#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""本地冒烟测试：不连接手机/电脑 SSH，用临时目录验证配置、接口、解析与接收脚本。
运行：python tests/test_smoke.py
"""
import json
import os
import pathlib
import shutil
import socket
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request

ROOT = pathlib.Path(__file__).resolve().parent.parent


def free_port():
    s = socket.socket()
    s.bind(("127.0.0.1", 0))
    port = s.getsockname()[1]
    s.close()
    return port


def make_config(tmp, role, port, extra=""):
    text = f"""[general]
start_date = 2026-12-18
days = 60
title = 14 天反思

[server]
role = {role}
host = 127.0.0.1
port = {port}

[reminders]
save_times = 14:00,19:00,22:00
morning = 07:30
noon = 12:40
evening = 21:30
charge = 22:10
reflect = 22:20

[pc]
python_exe = python
root = {str(tmp).replace(chr(92), '/')}
obsidian_vault = {str(tmp / 'vault').replace(chr(92), '/')}
daily_file = {str(tmp / '每日主线.md').replace(chr(92), '/')}
workbook_path = {str(tmp / 'book.xlsx').replace(chr(92), '/')}
backups_dir = {str(tmp / 'pcbackups').replace(chr(92), '/')}

[ssh]
hosts = invalid-host-for-test
config = {str(tmp / 'ssh_config').replace(chr(92), '/')}
connect_timeout = 1

[blocker]
blocklist = com.example.app
{extra}
"""
    p = tmp / "config.ini"
    p.write_text(text, encoding="utf-8")
    return p


def setup_install(tmp, role, port, extra=""):
    shutil.copy(ROOT / "devices/common/server.py", tmp / "server.py")
    shutil.copy(ROOT / "devices/common/index.html", tmp / "index.html")
    shutil.copy(ROOT / "devices/common/rest_windows.py", tmp / "rest_windows.py")
    (tmp / "lib").mkdir(exist_ok=True)
    shutil.copy(ROOT / "lib/config.py", tmp / "lib/config.py")
    shutil.copy(ROOT / "lib/plan_parse.py", tmp / "lib/plan_parse.py")
    return make_config(tmp, role, port, extra)


def http(url, data=None):
    req = urllib.request.Request(url, data=data, headers={"Content-Type": "application/json"} if data is not None else {})
    try:
        with urllib.request.urlopen(req, timeout=3) as r:
            return r.status, r.read()
    except urllib.error.HTTPError as e:
        return e.code, e.read()


def start_server(tmp, cfg, port):
    env = dict(os.environ, REFLECTION_CONFIG=str(cfg), HOME=str(tmp))
    p = subprocess.Popen([sys.executable, str(tmp / "server.py")], cwd=str(tmp), env=env,
                         stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    for _ in range(50):
        try:
            code, _ = http(f"http://127.0.0.1:{port}/api/role")
            if code == 200:
                return p
        except Exception:
            time.sleep(0.1)
    out, err = p.communicate(timeout=2)
    raise RuntimeError(f"server 未启动：{out!r} {err!r}")


def test_api(tmp):
    # 手机角色
    phone_tmp = tmp / "phone"
    phone_tmp.mkdir()
    port = free_port()
    cfg = setup_install(phone_tmp, "phone", port)
    from datetime import date, timedelta
    today = date.today().isoformat()
    srv = start_server(phone_tmp, cfg, port)
    try:
        code, body = http(f"http://127.0.0.1:{port}/api/role")
        assert code == 200 and json.loads(body)["role"] == "phone", body
        code, body = http(f"http://127.0.0.1:{port}/api/meta")
        meta = json.loads(body)
        assert meta["title"] == "14 天反思" and meta["start_date"] == today and meta["days"] == 14, meta
        assert meta["round"] == 1 and meta["role"] == "phone", meta
        assert meta["history_count"] == 0 and meta["has_history"] is False, meta
        # 过期/伪造的 _round 保存必须被拒绝（409 round_changed），且不能改动服务端数据
        bad_payload = json.dumps({
            "1": [{"content": "14:00 测试任务", "remark": ""}],
            "_round": {"no": 99, "start": "2020-01-01", "days": 1},
            "_history": [{"no": 77}],
        }).encode()
        code, body = http(f"http://127.0.0.1:{port}/api/data", bad_payload)
        assert code == 409 and json.loads(body)["error"] == "round_changed", (code, body)
        # 缺少 _round 的保存同样拒绝，避免未加载/旧版页面整轮覆盖新数据
        code, body = http(f"http://127.0.0.1:{port}/api/data",
                          json.dumps({"1": [{"content": "无轮次", "remark": ""}]}).encode())
        assert code == 409 and json.loads(body)["error"] == "round_changed", (code, body)
        # 缺少 _round 或旧 _round 的开始下一轮请求拒绝
        code, body = http(f"http://127.0.0.1:{port}/api/round/next", b"{}")
        assert code == 409 and json.loads(body)["error"] == "round_changed", (code, body)
        code, body = http(f"http://127.0.0.1:{port}/api/data")
        assert "1" not in json.loads(body), body
        # _round 与当前轮一致时接受保存；客户端带来的 _history 仍必须被服务端忽略
        payload = json.dumps({
            "1": [{"content": "14:00 测试任务", "remark": ""}],
            "_round": {"no": 1, "start": today, "days": 14},
            "_history": [{"no": 77}],
        }).encode()
        code, body = http(f"http://127.0.0.1:{port}/api/data", payload)
        assert code == 200, (code, body)
        code, body = http(f"http://127.0.0.1:{port}/api/data")
        state = json.loads(body)
        assert state["1"][0]["content"] == "14:00 测试任务"
        assert state["_round"] == {"no": 1, "start": today, "days": 14}, state.get("_round")
        assert "_history" not in state, state.get("_history")
        # 非法 JSON / 非对象返回 400
        code, _ = http(f"http://127.0.0.1:{port}/api/data", b"not-json")
        assert code == 400, code
        code, _ = http(f"http://127.0.0.1:{port}/api/data", b"[]")
        assert code == 400, code
        # 填写反思/锁定后开始下一轮：当前轮归档、新一轮从今天算第 1 天
        r1 = {"no": 1, "start": today, "days": 14}
        payload2 = json.dumps({
            "1": [{"content": "14:00 测试任务", "remark": "做完"}],
            "_reflect": {"1": "第一轮反思"},
            "_locked": {"1": True},
            "_round": r1,
        }).encode()
        code, body = http(f"http://127.0.0.1:{port}/api/data", payload2)
        assert code == 200, (code, body)
        code, body = http(f"http://127.0.0.1:{port}/api/round/next",
                          json.dumps({"_round": r1}).encode())
        assert code == 200, (code, body)
        out = json.loads(body)
        assert out["ok"] is True, out
        ns = out["state"]
        assert ns["_round"] == {"no": 2, "start": today, "days": 14}, ns.get("_round")
        hist = ns.get("_history")
        assert isinstance(hist, list) and len(hist) == 1, hist
        h0 = hist[0]
        assert h0["no"] == 1 and h0["start"] == today and h0["days"] == 14, h0
        assert h0["end"] == (date.today() + timedelta(days=13)).isoformat(), h0
        assert h0["data"]["1"][0]["content"] == "14:00 测试任务" and h0["data"]["_reflect"]["1"] == "第一轮反思", h0
        assert h0["data"]["_locked"]["1"] is True and "_round" not in h0["data"], h0
        assert "1" not in ns and "_reflect" not in ns and "_locked" not in ns, ns
        # 普通保存不能清掉新一轮元数据或历史
        r2 = {"no": 2, "start": today, "days": 14}
        payload3 = json.dumps({"1": [{"content": "第二轮", "remark": ""}], "_round": r2}).encode()
        code, body = http(f"http://127.0.0.1:{port}/api/data", payload3)
        assert code == 200, (code, body)
        code, body = http(f"http://127.0.0.1:{port}/api/data")
        st3 = json.loads(body)
        assert st3["1"][0]["content"] == "第二轮", st3
        assert st3["_round"]["no"] == 2 and len(st3["_history"]) == 1, st3
        code, body = http(f"http://127.0.0.1:{port}/api/meta")
        meta2 = json.loads(body)
        assert meta2["round"] == 2 and meta2["history_count"] == 1 and meta2["has_history"] is True, meta2
        # 第 1 轮的旧页面再提交保存（带旧 _round）必须 409，不能覆盖第 2 轮
        stale = json.dumps({
            "1": [{"content": "旧页面覆盖", "remark": ""}],
            "_round": {"no": 1, "start": today, "days": 14},
        }).encode()
        code, body = http(f"http://127.0.0.1:{port}/api/data", stale)
        assert code == 409 and json.loads(body)["error"] == "round_changed", (code, body)
        code, body = http(f"http://127.0.0.1:{port}/api/data")
        st4 = json.loads(body)
        assert st4["1"][0]["content"] == "第二轮" and st4["_round"]["no"] == 2, st4
        # 旧页面的开始下一轮请求也必须 409，不能重复归档成第 3 轮
        code, body = http(f"http://127.0.0.1:{port}/api/round/next",
                          json.dumps({"_round": r1}).encode())
        assert code == 409 and json.loads(body)["error"] == "round_changed", (code, body)
        code, body = http(f"http://127.0.0.1:{port}/api/data")
        st5 = json.loads(body)
        assert st5["_round"]["no"] == 2 and len(st5["_history"]) == 1, st5
        assert (phone_tmp / "data.json.bak").exists(), "round transition should keep data.json.bak"
    finally:
        srv.terminate()
        try:
            srv.wait(timeout=3)
        except Exception:
            srv.kill()

    # 平板角色：只读
    tab_tmp = tmp / "tablet"
    tab_tmp.mkdir()
    port2 = free_port()
    cfg2 = setup_install(tab_tmp, "tablet", port2)
    (tab_tmp / "data.json").write_text('{"1":[{"content":"原始","remark":""}]}', encoding="utf-8")
    srv = start_server(tab_tmp, cfg2, port2)
    try:
        code, body = http(f"http://127.0.0.1:{port2}/api/role")
        assert json.loads(body)["role"] == "tablet", body
        code, body = http(f"http://127.0.0.1:{port2}/api/meta")
        meta_t = json.loads(body)
        assert meta_t["role"] == "tablet" and meta_t["title"] == "14 天反思", meta_t
        code, body = http(f"http://127.0.0.1:{port2}/api/data", b'{"1":[]}')
        assert code == 409 and json.loads(body)["error"] == "readonly", (code, body)
        code, body = http(f"http://127.0.0.1:{port2}/api/round/next", b"{}")
        assert code == 409 and json.loads(body)["error"] == "readonly", (code, body)
        code, body = http(f"http://127.0.0.1:{port2}/api/data")
        assert "原始" in body.decode("utf-8")
    finally:
        srv.terminate()
        try:
            srv.wait(timeout=3)
        except Exception:
            srv.kill()
    print("接口测试通过")


def test_legacy_migration(tmp):
    from datetime import date
    today = date.today().isoformat()
    leg_tmp = tmp / "legacy"
    leg_tmp.mkdir()
    port = free_port()
    cfg = setup_install(leg_tmp, "phone", port)
    old_state = {
        "1": [{"content": "14:00 旧版计划", "remark": "做完了"}],
        "_reflect": {"1": "旧版反思"},
        "_locked": {"1": True},
    }
    (leg_tmp / "data.json").write_text(json.dumps(old_state, ensure_ascii=False), encoding="utf-8")
    srv = start_server(leg_tmp, cfg, port)
    try:
        code, body = http(f"http://127.0.0.1:{port}/api/meta")
        meta = json.loads(body)
        assert meta["start_date"] == today and meta["days"] == 14 and meta["round"] == 2, meta
        assert meta["history_count"] == 1 and meta["has_history"] is True, meta
        code, body = http(f"http://127.0.0.1:{port}/api/data")
        state = json.loads(body)
        assert state["_round"] == {"no": 2, "start": today, "days": 14}, state.get("_round")
        hist = state["_history"]
        assert len(hist) == 1, hist
        h = hist[0]
        assert h["legacy"] is True and h["no"] == 1 and h["days"] == 60, h
        assert h["start"] == "2026-12-18" and h["end"] == "2027-02-15", h
        assert h["data"]["1"][0]["content"] == "14:00 旧版计划", h
        assert h["data"]["_reflect"]["1"] == "旧版反思" and h["data"]["_locked"]["1"] is True, h
        assert "1" not in state and "_reflect" not in state and "_locked" not in state, state
    finally:
        srv.terminate()
        try:
            srv.wait(timeout=3)
        except Exception:
            srv.kill()
    print("旧数据迁移测试通过")


def test_scripts(tmp):
    work = tmp / "scripts"
    work.mkdir()
    (work / "lib").mkdir()
    shutil.copy(ROOT / "lib/config.py", work / "lib/config.py")
    shutil.copy(ROOT / "lib/plan_parse.py", work / "lib/plan_parse.py")
    shutil.copy(ROOT / "devices/common/server.py", work / "server.py")
    (work / "pc").mkdir()
    shutil.copy(ROOT / "devices/common/rest_windows.py", work / "rest_windows.py")
    for name in ("export_daily_tasks.py", "receive_daily.py", "receive_weekly.py", "receive_backup.py",
                 "phone_sync.py", "generate_workbook.py"):
        shutil.copy(ROOT / "pc" / name, work / "pc" / name)

    port = free_port()
    cfg = make_config(work, "phone", port)
    env = dict(os.environ, REFLECTION_CONFIG=str(cfg), PYTHONIOENCODING="utf-8")
    daily_md = work / "每日主线.md"
    daily_md.write_text("""# 每日主线

## 今天（2026-12-18）
### 今日一件事
- 14:00-15:30 写课程作业
- 17:00-18:00 休息
- 21:30 前不打开短视频
- 今日一件事：13:00 行内今天任务

### 明日一件事
- 08:00 早读
- 明日一件事：08:15 英语听力
""", encoding="utf-8")

    r = subprocess.run([sys.executable, str(work / "pc/export_daily_tasks.py"), "--date", "2026-12-18"],
                       env=env, capture_output=True, text=True, encoding="utf-8")
    assert r.returncode == 0, r.stderr
    tasks = json.loads(r.stdout)["tasks"]
    assert [t["time"] for t in tasks] == ["13:00", "14:00", "17:00"], tasks
    assert tasks[1]["end"] == "15:30", tasks[1]
    r = subprocess.run([sys.executable, str(work / "pc/export_daily_tasks.py"), "--date", "2026-12-19"],
                       env=env, capture_output=True, text=True, encoding="utf-8")
    assert r.returncode == 0, r.stderr
    assert [t["time"] for t in json.loads(r.stdout)["tasks"]] == ["08:00", "08:15"], r.stdout
    r = subprocess.run([sys.executable, str(work / "pc/export_daily_tasks.py"), "--date", "2026-12-18",
                        "--file", str(work / "不存在.md")], env=env, capture_output=True, text=True, encoding="utf-8")
    assert r.returncode != 0 and not r.stdout.strip(), (r.returncode, r.stdout)

    (work / "data.json").write_text(json.dumps({
        "1": [
            {"content": "17:00-18:00 休息", "remark": ""},
            {"content": "21:30 前不打开短视频", "remark": ""},
        ],
        "_reflect": {"1": "反思测试"},
    }, ensure_ascii=False), encoding="utf-8")
    (work / "daily_tasks.json").write_text(json.dumps({
        "date": "2026-12-18",
        "tasks": [{"time": "12:00", "task": "午休", "end": "12:40"}],
    }, ensure_ascii=False), encoding="utf-8")
    r = subprocess.run([sys.executable, str(work / "rest_windows.py"), "--date", "2026-12-18"],
                       env=env, capture_output=True, text=True, encoding="utf-8")
    assert r.returncode == 0, r.stderr
    assert r.stdout.split() == ["1200-1240", "1700-1800"], repr(r.stdout)

    # rest_windows 按 data.json 的 _round 动态算第几天
    dyn_data = work / "dynamic_data.json"
    dyn_data.write_text(json.dumps({
        "_round": {"no": 3, "start": "2026-12-24", "days": 14},
        "1": [{"content": "14:00-15:00 休息", "remark": ""}],
        "14": [{"content": "20:00-21:00 休息", "remark": ""}],
    }, ensure_ascii=False), encoding="utf-8")
    dyn_daily = work / "dynamic_daily.json"
    dyn_daily.write_text('{"date":"1999-01-01","tasks":[]}', encoding="utf-8")
    for target, expected in (("2026-12-24", ["1400-1500"]), ("2027-01-06", ["2000-2100"]), ("2027-01-07", [])):
        r = subprocess.run([sys.executable, str(work / "rest_windows.py"), "--date", target,
                            "--data", str(dyn_data), "--daily", str(dyn_daily)],
                           env=env, capture_output=True, text=True, encoding="utf-8")
        assert r.returncode == 0, r.stderr
        assert r.stdout.split() == expected, (target, r.stdout)

    # 接收每日日记：替换标记内内容并保留手写部分
    vault = work / "vault"
    env2 = dict(env)
    r = subprocess.run([sys.executable, str(work / "pc/receive_daily.py"), "--date", "2026-12-18"],
                       input="- 计划：写作业\n", env=env2, capture_output=True, text=True, encoding="utf-8")
    assert r.returncode == 0 and json.loads(r.stdout)["ok"], r.stdout + r.stderr
    diary = vault / "日记" / "2026-12-18.md"
    text = diary.read_text(encoding="utf-8")
    assert "<!-- 60天反思:开始 -->" in text and "写作业" in text, text
    diary.write_text(text + "\n手写内容保留\n", encoding="utf-8")
    r = subprocess.run([sys.executable, str(work / "pc/receive_daily.py"), "--date", "2026-12-18"],
                       input="- 计划：改过的计划\n", env=env2, capture_output=True, text=True, encoding="utf-8")
    assert r.returncode == 0
    text2 = diary.read_text(encoding="utf-8")
    assert "改过的计划" in text2 and "写作业" not in text2 and "手写内容保留" in text2, text2

    r = subprocess.run([sys.executable, str(work / "pc/receive_weekly.py"), "--week", "2026-W51"],
                       input="# 周复盘 · 2026-W51\n\n内容\n", env=env2, capture_output=True, text=True, encoding="utf-8")
    assert r.returncode == 0 and json.loads(r.stdout)["ok"], r.stdout
    assert (vault / "日记" / "周复盘-2026-W51.md").exists()

    r = subprocess.run([sys.executable, str(work / "pc/receive_backup.py"), "--date", "2026-12-20"],
                       input='{"1":[]}', env=env2, capture_output=True, text=True, encoding="utf-8")
    assert r.returncode == 0 and json.loads(r.stdout)["ok"], r.stdout
    assert (work / "pcbackups" / "data-2026-12-20.json").exists()

    # phone_sync 往返
    snap = work / "snap.json"
    r = subprocess.run([sys.executable, str(work / "pc/phone_sync.py"), "--set", "--path", str(snap)],
                       input='{"1":[{"content":"同步"}]}', env=env2, capture_output=True, text=True, encoding="utf-8")
    assert r.returncode == 0 and json.loads(r.stdout)["ok"], r.stdout
    r = subprocess.run([sys.executable, str(work / "pc/phone_sync.py"), "--get", "--path", str(snap)],
                       env=env2, capture_output=True, text=True, encoding="utf-8")
    assert r.returncode == 0 and json.loads(r.stdout)["1"][0]["content"] == "同步", r.stdout
    r = subprocess.run([sys.executable, str(work / "pc/phone_sync.py"), "--get", "--path", str(work / "missing.json")],
                       env=env2, capture_output=True, text=True, encoding="utf-8")
    assert r.returncode == 2, r.returncode

    # 周复盘/日记渲染函数
    sys.path.insert(0, str(work))
    sys.path.insert(0, str(work / "lib"))
    os.environ["REFLECTION_CONFIG"] = str(cfg)
    import importlib
    srv = importlib.import_module("server")
    state = json.loads((work / "data.json").read_text(encoding="utf-8"))
    from datetime import date
    # Python 轮次逻辑与 Java RoundMeta 对齐
    fresh = srv._ensure_round_state({}, date(2026, 12, 24), "2026-12-24T00:00:00")
    assert fresh == {"_round": {"no": 1, "start": "2026-12-24", "days": 14}}, fresh
    legacy_in = {"1": [{"content": "旧计划", "remark": ""}], "_reflect": {"1": "旧反思"}}
    mig = srv._ensure_round_state(legacy_in, date(2026, 12, 24), "2026-12-24T00:00:00")
    assert mig["_round"] == {"no": 2, "start": "2026-12-24", "days": 14}, mig["_round"]
    assert mig["_history"][0]["legacy"] is True and mig["_history"][0]["days"] == 60, mig["_history"]
    assert mig["_history"][0]["data"]["_reflect"]["1"] == "旧反思", mig["_history"]
    nxt = srv._next_round_state(mig, date(2026, 12, 25), "2026-12-25T00:00:00")
    assert nxt["_round"] == {"no": 3, "start": "2026-12-25", "days": 14}, nxt["_round"]
    assert len(nxt["_history"]) == 2 and nxt["_history"][1]["no"] == 2, nxt["_history"]
    # 未初始化状态开始下一轮不产生空的幽灵归档
    assert srv._next_round_state({}, date(2026, 12, 24), "t") == {
        "_round": {"no": 1, "start": "2026-12-24", "days": 14}}, "phantom archive"
    # 历史轮次上限 100（丢弃最旧的）
    big = {"_round": {"no": 106, "start": "2026-12-24", "days": 14},
           "_history": [{"no": i, "start": "2026-01-01", "days": 14, "data": {}}
                        for i in range(1, 106)]}
    capped = srv._next_round_state(big, date(2026, 12, 25), "t")
    assert len(capped["_history"]) == srv.MAX_HISTORY, len(capped["_history"])
    assert capped["_history"][0]["no"] == 7 and capped["_history"][-1]["no"] == 106, capped["_history"]
    # 严格读取：损坏/超限抛 DataLoadError，不静默当作空数据
    sp = work / "strict_test.json"
    sp.write_text("{bad", encoding="utf-8")
    try:
        srv.read_state(sp)
        raise AssertionError("corrupt data must raise")
    except srv.DataLoadError as e:
        assert e.code == "data_corrupt", e.code
    old_limit = srv.MAX_DATA_FILE
    try:
        srv.MAX_DATA_FILE = 50
        sp.write_text(json.dumps({"a": "x" * 100}), encoding="utf-8")
        try:
            srv.read_state(sp)
            raise AssertionError("oversized data must raise")
        except srv.DataLoadError as e:
            assert e.code == "data_too_large", e.code
    finally:
        srv.MAX_DATA_FILE = old_limit
    # 周复盘/日记同步覆盖历史归档轮次
    arch_state = {
        "_round": {"no": 2, "start": "2026-12-24", "days": 14},
        "1": [{"content": "当前轮计划", "remark": ""}], "_reflect": {"1": "当前轮反思"},
        "_history": [{
            "no": 1, "start": "2026-12-10", "end": "2026-12-23", "days": 14,
            "archivedAt": "2026-12-24T00:00:00",
            "data": {"5": [{"content": "14:00 归档计划", "remark": "归档实际"}],
                     "_reflect": {"5": "归档反思"}},
        }],
    }
    old_data, old_wdir, old_wdone = srv.DATA, srv.WEEKLY_DIR, srv.WEEKLY_DONE
    try:
        srv.DATA = work / "arch_state.json"
        srv.DATA.write_text(json.dumps(arch_state, ensure_ascii=False), encoding="utf-8")
        srv.WEEKLY_DIR = work / "test_weekly"
        srv.WEEKLY_DONE = work / "test_weekly_done.json"
        arch_block = srv.build_daily_block(date(2026, 12, 14), arch_state)
        assert arch_block and "归档反思" in arch_block and "归档计划" in arch_block, arch_block
        assert date(2026, 12, 10) in srv._round_dates(arch_state, date(2026, 12, 31))
        assert srv.build_weekly_md(date(2026, 12, 14)).count("归档反思") == 1
        wid = srv.generate_weekly_if_due(srv.datetime(2026, 12, 20, 23, 40))
        assert wid == "2026-W51" and (srv.WEEKLY_DIR / "2026-W51.md").exists(), wid
    finally:
        srv.DATA, srv.WEEKLY_DIR, srv.WEEKLY_DONE = old_data, old_wdir, old_wdone
    dyn_state = {"_round": {"no": 1, "start": "2026-12-24", "days": 14},
                 "1": [{"content": "14:00 计划", "remark": ""}], "_reflect": {"1": "动态反思"}}
    dyn_block = srv.build_daily_block(date(2026, 12, 24), dyn_state)
    assert dyn_block and "动态反思" in dyn_block, dyn_block
    assert srv.build_daily_block(date(2027, 1, 7), dyn_state) is None
    block = srv.build_daily_block(date(2026, 12, 18), state)
    assert "17:00-18:00 休息" in block and "**今日反思**" in block and "反思测试" in block, block
    md = srv.build_weekly_md(date(2026, 12, 14))
    assert "周复盘 · 2026-W51" in md and "反思：反思测试" in md, md

    # 到点提醒与去重（不调用真实 termux-notification）
    fired_calls = []
    srv.fire_raw = lambda *a, **k: fired_calls.append(a)
    srv.DATA = work / "data.json"
    srv.FIRED = work / "fired.json"
    srv.DAILY = work / "daily_tasks.json"
    from datetime import datetime
    srv.check_due(datetime(2026, 12, 18, 12, 0))
    assert len(fired_calls) == 1 and fired_calls[0][0] == 20000, fired_calls
    srv.check_due(datetime(2026, 12, 18, 12, 0))
    assert len(fired_calls) == 1, fired_calls
    srv.check_due(datetime(2026, 12, 18, 17, 0))
    assert len(fired_calls) == 2 and fired_calls[1][0] == 10000, fired_calls
    srv.check_due(datetime(2026, 12, 18, 21, 30))
    assert len(fired_calls) == 2, fired_calls

    # 反思数据损坏时，电脑主线提醒仍要触发，不能被坏数据拖垮
    srv.DATA = work / "broken_data.json"
    srv.DATA.write_text("{half", encoding="utf-8")
    srv.DAILY.write_text(json.dumps({
        "date": "2026-12-18",
        "tasks": [{"time": "12:00", "task": "损坏数据下主线提醒"}],
    }, ensure_ascii=False), encoding="utf-8")
    before = len(fired_calls)
    srv.check_due(datetime(2026, 12, 18, 12, 0))
    assert len(fired_calls) == before + 1 and fired_calls[-1][0] == 20000, fired_calls
    assert srv.DATA.read_text(encoding="utf-8") == "{half"
    assert srv._safe_sync_job("good", lambda: True) is True
    assert srv._safe_sync_job("boom", lambda: (_ for _ in ()).throw(ValueError("boom"))) is False
    assert srv._safe_sync_job("dataload", lambda: (_ for _ in ()).throw(srv.DataLoadError("data_corrupt"))) is False

    # 配置命令行：默认按 REFLECTION_CONFIG 修改，保留注释；读取带 BOM 的文件
    cli_cfg = work / "cli.ini"
    cli_cfg.write_text("# 注释保留\n[server]\nrole = phone\n[general]\ntitle = 测试\n", encoding="utf-8")
    env_cli = dict(env, REFLECTION_CONFIG=str(cli_cfg))
    r = subprocess.run([sys.executable, str(work / "lib/config.py"), "set", "server", "role", "tablet"],
                       env=env_cli, capture_output=True, text=True, encoding="utf-8")
    assert r.returncode == 0 and "# 注释保留" in cli_cfg.read_text(encoding="utf-8"), r.stdout + r.stderr
    r = subprocess.run([sys.executable, str(work / "lib/config.py"), "get", "server", "role"],
                       env=env_cli, capture_output=True, text=True, encoding="utf-8")
    assert r.stdout.strip() == "tablet", r.stdout
    bom_cfg = work / "bom.ini"
    bom_cfg.write_text("﻿[general]\ntitle = BOM测试\n", encoding="utf-8")
    r = subprocess.run([sys.executable, str(work / "lib/config.py"), "get", "general", "title"],
                       env=dict(env, REFLECTION_CONFIG=str(bom_cfg)), capture_output=True, text=True, encoding="utf-8")
    assert r.returncode == 0 and r.stdout.strip() == "BOM测试", r.stdout + r.stderr

    # 时间解析（含上下午）与规则行
    sys.path.insert(0, str(work / "lib"))
    import plan_parse
    assert plan_parse.parse_time("下午3:30 开会") == ("15:30", "开会")
    assert plan_parse.parse_time("晚上 8点 学习") == ("20:00", "学习")
    assert plan_parse.parse_time("晚上12:30 睡觉") == ("00:30", "睡觉")
    assert plan_parse.parse_time("晚上0:30 睡觉") == ("00:30", "睡觉")
    assert plan_parse.parse_time("晚上1:00 睡觉") == ("01:00", "睡觉")
    assert plan_parse.parse_time("中午1:00 午饭") == ("13:00", "午饭")
    assert plan_parse.parse_time("14:00 写作业") == ("14:00", "写作业")
    assert plan_parse.parse_range_end("下午2:00-3:00 写作业") == "15:00"
    assert plan_parse.parse_range_end("22:00-24:00 休息") == "00:00"
    assert plan_parse.parse_range_end("晚上11:00-1:00 休息") == "01:00"
    assert plan_parse.parse_range_end("晚上12:00-12:30 睡觉") == "00:30"
    assert plan_parse.parse_range_end("上午9:00-5:00 休息") == "17:00"
    assert plan_parse.parse_range_end("9:00-5:00 休息") == "17:00"
    assert plan_parse.parse_range_end("12:00-1:00 午睡") == "13:00"
    assert plan_parse.parse_range_end("12:00-2:00 午睡") == "14:00"
    assert plan_parse.parse_range_end("12:30-1:30 午睡") == "13:30"
    assert not plan_parse.is_rule_line("前往图书馆")
    assert plan_parse.is_rule_line("前不打开短视频")

    # 休息时间段
    import rest_windows
    assert rest_windows.rest_ranges("14:00 写论文 22:00 休息") == [(1320, 1350)]
    assert rest_windows.rest_ranges("14:00 休息 15:00 写作业") == [(840, 870)]
    assert rest_windows.rest_ranges("14:00 写作业 15:00 休息") == [(900, 930)]
    assert rest_windows.rest_ranges("12:40-13:10 午睡") == [(760, 790)]
    assert rest_windows.rest_ranges("22:00-24:00 休息") == [(1320, 1440)]
    assert rest_windows.rest_ranges("晚上11:00-1:00 休息") == [(1380, 1500)]
    assert rest_windows.rest_ranges("晚上12:00-1:00 休息") == [(0, 60)]
    assert rest_windows.rest_ranges("晚上12:00-12:30 休息") == [(0, 30)]
    assert rest_windows.rest_ranges("晚上0:00-1:00 休息") == [(0, 60)]
    assert rest_windows.rest_ranges("上午9:00-5:00 休息") == [(540, 1020)]
    assert rest_windows.rest_ranges("9:00-5:00 休息") == [(540, 1020)]
    assert rest_windows.rest_ranges("晚上9:00-5:00 休息") == [(1260, 1740)]
    assert rest_windows.rest_ranges("12:00-1:00 午睡") == [(720, 780)]
    assert rest_windows.rest_ranges("12:00-2:00 午睡") == [(720, 840)]
    assert rest_windows.rest_ranges("12:30-1:30 午睡") == [(750, 810)]

    # 三级无日期子标题继承二级标题日期；独立「明日一件事：」段标记
    sub_md = work / "sub.md"
    sub_md.write_text("# 每日主线\n\n## 今天（2026-12-18）\n### 上午\n- 09:00 背单词\n\n"
                      "明日一件事：\n- 09:30 明天背单词\n\n**明日一件事：**\n- 09:40 加粗标记任务\n"
                      "- 今日一件事：14:50 行内今日\n\n## 其他\n- 10:00 不该出现\n",
                      encoding="utf-8")
    r = subprocess.run([sys.executable, str(work / "pc/export_daily_tasks.py"), "--date", "2026-12-18",
                        "--file", str(sub_md)], env=env, capture_output=True, text=True, encoding="utf-8")
    assert r.returncode == 0, r.stderr
    sub_tasks = json.loads(r.stdout)["tasks"]
    assert [t["time"] for t in sub_tasks] == ["09:00", "14:50"], sub_tasks
    r = subprocess.run([sys.executable, str(work / "pc/export_daily_tasks.py"), "--date", "2026-12-19",
                        "--file", str(sub_md)], env=env, capture_output=True, text=True, encoding="utf-8")
    assert r.returncode == 0, r.stderr
    assert [t["time"] for t in json.loads(r.stdout)["tasks"]] == ["09:30", "09:40"], r.stdout

    # 脱敏扫描自检：有敏感内容返回 1，干净目录返回 0
    scan_dir = tmp / "scan_test"
    scan_dir.mkdir()
    (scan_dir / "a.txt").write_text("ip: " + "192." + "168.1.5\n", encoding="utf-8")
    r = subprocess.run([sys.executable, str(ROOT / "scan_secrets.py"), str(scan_dir)],
                       capture_output=True, text=True, encoding="utf-8")
    assert r.returncode == 1, r.stdout
    (scan_dir / "a.txt").write_text("clean\n", encoding="utf-8")
    (scan_dir / "config.py").write_text("ip = '" + "192." + "168.1.5'\n", encoding="utf-8")
    r = subprocess.run([sys.executable, str(ROOT / "scan_secrets.py"), str(scan_dir)],
                       capture_output=True, text=True, encoding="utf-8")
    assert r.returncode == 1, r.stdout + r.stderr
    (scan_dir / "config.py").unlink()
    r = subprocess.run([sys.executable, str(ROOT / "scan_secrets.py"), str(scan_dir)],
                       capture_output=True, text=True, encoding="utf-8")
    assert r.returncode == 0, r.stdout + r.stderr
    print("脚本与渲染测试通过")


def test_data_safety(tmp):
    # 损坏的 data.json：启动不覆盖，接口返回 500 data_corrupt，原文件字节不变
    corrupt_tmp = tmp / "corrupt"
    corrupt_tmp.mkdir()
    port = free_port()
    cfg = setup_install(corrupt_tmp, "phone", port)
    raw = b'{"1":[{"content":"x"'
    (corrupt_tmp / "data.json").write_bytes(raw)
    srv = start_server(corrupt_tmp, cfg, port)
    try:
        code, body = http(f"http://127.0.0.1:{port}/api/data")
        assert code == 500 and json.loads(body)["error"] == "data_corrupt", (code, body)
        code, body = http(f"http://127.0.0.1:{port}/api/meta")
        assert code == 500 and json.loads(body)["error"] == "data_corrupt", (code, body)
        code, body = http(f"http://127.0.0.1:{port}/api/data", b'{"1":[]}')
        assert code == 500 and json.loads(body)["error"] == "data_corrupt", (code, body)
        code, body = http(f"http://127.0.0.1:{port}/api/round/next", b"{}")
        assert code == 500 and json.loads(body)["error"] == "data_corrupt", (code, body)
        assert (corrupt_tmp / "data.json").read_bytes() == raw, "corrupt data must not be overwritten"
    finally:
        srv.terminate()
        try:
            srv.wait(timeout=3)
        except Exception:
            srv.kill()
    print("数据保护测试通过")


def main():
    with tempfile.TemporaryDirectory(prefix="60day-test-") as td:
        tmp = pathlib.Path(td)
        test_api(tmp)
        test_legacy_migration(tmp)
        test_data_safety(tmp)
        test_scripts(tmp)
    print("全部冒烟测试通过")


if __name__ == "__main__":
    main()
