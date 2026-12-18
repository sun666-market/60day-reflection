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
title = 60 天反思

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
    srv = start_server(phone_tmp, cfg, port)
    try:
        code, body = http(f"http://127.0.0.1:{port}/api/role")
        assert code == 200 and json.loads(body)["role"] == "phone", body
        code, body = http(f"http://127.0.0.1:{port}/api/meta")
        meta = json.loads(body)
        assert meta["title"] == "60 天反思" and meta["start_date"] == "2026-12-18" and meta["days"] == 60, meta
        payload = json.dumps({"1": [{"content": "14:00 测试任务", "remark": ""}]}).encode()
        code, body = http(f"http://127.0.0.1:{port}/api/data", payload)
        assert code == 200, (code, body)
        code, body = http(f"http://127.0.0.1:{port}/api/data")
        assert json.loads(body)["1"][0]["content"] == "14:00 测试任务"
        # 非法 JSON / 非对象返回 400
        code, _ = http(f"http://127.0.0.1:{port}/api/data", b"not-json")
        assert code == 400, code
        code, _ = http(f"http://127.0.0.1:{port}/api/data", b"[]")
        assert code == 400, code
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
        assert json.loads(body)["role"] == "tablet"
        code, body = http(f"http://127.0.0.1:{port2}/api/data", b'{"1":[]}')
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


def main():
    with tempfile.TemporaryDirectory(prefix="60day-test-") as td:
        tmp = pathlib.Path(td)
        test_api(tmp)
        test_scripts(tmp)
    print("全部冒烟测试通过")


if __name__ == "__main__":
    main()
