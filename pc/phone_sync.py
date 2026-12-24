#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""手机→平板 反思表同步中转（以手机为准）。
用法：
  python phone_sync.py --set    # 从 stdin 读手机 data.json，原子写入 sync/phone-data.json
  python phone_sync.py --get    # 把 sync/phone-data.json 原样写到 stdout（不存在时返回码 2）
可加 --path 指定中转文件（测试用）。"""
import argparse
import hashlib
import json
import os
import pathlib
import sys

BASE = pathlib.Path(__file__).resolve().parent
DEFAULT_PATH = BASE.parent / "sync" / "phone-data.json"
MAX_BYTES = 24_000_000


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--set", action="store_true")
    ap.add_argument("--get", action="store_true")
    ap.add_argument("--path", default=str(DEFAULT_PATH))
    args = ap.parse_args()
    path = pathlib.Path(args.path)
    if args.set == args.get:
        sys.stderr.write("need exactly one of --set / --get\n")
        return 2
    if args.set:
        raw = sys.stdin.buffer.read(MAX_BYTES + 1)
        if len(raw) > MAX_BYTES:
            print(json.dumps({"ok": False, "error": "too large"}))
            return 1
        try:
            obj = json.loads(raw.decode("utf-8"))
        except Exception:
            print(json.dumps({"ok": False, "error": "bad json"}))
            return 1
        if not isinstance(obj, dict):
            print(json.dumps({"ok": False, "error": "not object"}))
            return 1
        path.parent.mkdir(parents=True, exist_ok=True)
        tmp = path.with_suffix(path.suffix + ".tmp")
        tmp.write_bytes(raw)
        os.replace(tmp, path)
        digest = hashlib.sha1(raw).hexdigest()
        print(json.dumps({"ok": True, "sha1": digest, "bytes": len(raw)}))
        return 0
    try:
        raw = path.read_bytes()
        json.loads(raw.decode("utf-8"))
    except Exception:
        return 2
    sys.stdout.buffer.write(raw)
    sys.stdout.buffer.flush()
    return 0


if __name__ == "__main__":
    sys.exit(main())
