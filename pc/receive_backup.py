#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""接收手机/平板发来的每周 14 天反思数据备份，写入电脑 backups/data-YYYY-MM-DD.json。
用法：python receive_backup.py --date YYYY-MM-DD [--dest 目录]
从 stdin 读 UTF-8 JSON；成功输出 {"ok": true, "path": "..."}。"""
import argparse
import json
import os
import pathlib
import re
import sys

DATE_RE = re.compile(r"^\d{4}-\d{2}-\d{2}$")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--date", required=True)
    ap.add_argument("--dest", default=None)
    args = ap.parse_args()
    if not DATE_RE.match(args.date):
        print(json.dumps({"ok": False, "error": "bad date"}))
        return 1
    raw = sys.stdin.buffer.read(2_000_001)
    if len(raw) > 2_000_000:
        print(json.dumps({"ok": False, "error": "too large"}))
        return 1
    try:
        obj = json.loads(raw.decode("utf-8"))
    except Exception:
        print(json.dumps({"ok": False, "error": "bad json"}))
        return 1
    if not isinstance(obj, dict):
        print(json.dumps({"ok": False, "error": "need json object"}))
        return 1
    if args.dest:
        dest = pathlib.Path(args.dest)
    else:
        sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent.parent / "lib"))
        import config as cfgmod  # noqa: E402
        cfg = cfgmod.load()
        default_dir = str(pathlib.Path(__file__).resolve().parent.parent / "backups")
        dest = pathlib.Path(cfgmod.get(cfg, "pc", "backups_dir", default_dir))
    dest.mkdir(parents=True, exist_ok=True)
    path = dest / f"data-{args.date}.json"
    tmp = path.with_suffix(".json.tmp")
    tmp.write_bytes(raw)
    os.replace(tmp, path)
    print(json.dumps({"ok": True, "path": str(path)}))
    return 0


if __name__ == "__main__":
    sys.exit(main())
