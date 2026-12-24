#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""接收手机发来的每日反思 Markdown（走 stdin），合并进 Obsidian 的 日记/YYYY-MM-DD.md。
只替换 <!-- 60天反思:开始 --> 与 <!-- 60天反思:结束 --> 之间的内容，保留手写日记（标记文字保留旧名以兼容已有日记）。
用法：python receive_daily.py --date 2026-12-18 [--vault 路径]"""
import argparse
import json
import pathlib
import re
import sys
from datetime import datetime

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent.parent / "lib"))
import config as cfgmod  # noqa: E402

_CFG = cfgmod.load()
DEFAULT_VAULT = pathlib.Path(cfgmod.get(
    _CFG, "pc", "obsidian_vault",
    str(pathlib.Path.home() / "Documents" / "Obsidian Vault")))
DATE_RE = re.compile(r"^\d{4}-\d{2}-\d{2}$")
MAX_BYTES = 200_000
START_MARK = "<!-- 60天反思:开始 -->"
END_MARK = "<!-- 60天反思:结束 -->"


def fail(msg, code=2):
    sys.stdout.write(json.dumps({"ok": False, "error": msg}, ensure_ascii=True))
    sys.exit(code)


def merge_block(existing, inner, date_s):
    block = f"{START_MARK}\n{inner.rstrip()}\n{END_MARK}"
    if existing:
        i = existing.find(START_MARK)
        j = existing.find(END_MARK)
        if i != -1 and j != -1 and j > i:
            before = existing[:i]
            after = existing[j + len(END_MARK):]
            text = before + block + after
        else:
            text = existing.rstrip() + "\n\n" + block + "\n"
    else:
        text = f"# {date_s}\n\n{block}\n"
    if not text.endswith("\n"):
        text += "\n"
    return text


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--date", required=True, help="日期，如 2026-12-18")
    ap.add_argument("--vault", default=str(DEFAULT_VAULT))
    args = ap.parse_args()
    if not DATE_RE.match(args.date):
        fail("bad date")
    try:
        datetime.strptime(args.date, "%Y-%m-%d")
    except ValueError:
        fail("bad date")
    raw = sys.stdin.buffer.read(MAX_BYTES + 1)
    if len(raw) > MAX_BYTES:
        fail("too large")
    try:
        inner = raw.decode("utf-8-sig").strip()
    except UnicodeDecodeError:
        fail("bad utf8")
    if not inner:
        fail("empty")
    vault = pathlib.Path(args.vault).resolve()
    folder = (vault / "日记").resolve()
    try:
        folder.relative_to(vault)
    except ValueError:
        fail("bad vault")
    folder.mkdir(parents=True, exist_ok=True)
    dest = (folder / f"{args.date}.md").resolve()
    try:
        dest.relative_to(vault)
    except ValueError:
        fail("bad path")
    existing = ""
    if dest.exists():
        try:
            existing = dest.read_text(encoding="utf-8")
        except Exception:
            fail("read failed")
    text = merge_block(existing, inner, args.date)
    tmp = dest.with_suffix(".md.tmp")
    tmp.write_text(text, encoding="utf-8", newline="\n")
    tmp.replace(dest)
    sys.stdout.write(json.dumps({"ok": True, "path": str(dest)}, ensure_ascii=True))


if __name__ == "__main__":
    main()
