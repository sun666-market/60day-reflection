#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""接收手机发来的周复盘 Markdown（走 stdin），写进 Obsidian 库的 日记/ 目录。
用法：python receive_weekly.py --week 2026-W51 [--vault 路径]"""
import argparse
import json
import pathlib
import re
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent.parent / "lib"))
import config as cfgmod  # noqa: E402

_CFG = cfgmod.load()
DEFAULT_VAULT = pathlib.Path(cfgmod.get(
    _CFG, "pc", "obsidian_vault",
    str(pathlib.Path.home() / "Documents" / "Obsidian Vault")))
WEEK_RE = re.compile(r"^\d{4}-W\d{2}$")
MAX_BYTES = 500_000


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--week", required=True, help="ISO 周，如 2026-W51")
    ap.add_argument("--vault", default=str(DEFAULT_VAULT))
    args = ap.parse_args()
    if not WEEK_RE.match(args.week):
        sys.stdout.write(json.dumps({"ok": False, "error": "bad week"}))
        sys.exit(2)
    raw = sys.stdin.buffer.read(MAX_BYTES + 1)
    if len(raw) > MAX_BYTES:
        sys.stdout.write(json.dumps({"ok": False, "error": "too large"}))
        sys.exit(2)
    try:
        text = raw.decode("utf-8-sig")
    except UnicodeDecodeError:
        sys.stdout.write(json.dumps({"ok": False, "error": "bad utf8"}))
        sys.exit(2)
    if not text.strip():
        sys.stdout.write(json.dumps({"ok": False, "error": "empty"}))
        sys.exit(2)
    lines = text.splitlines()
    if not any(l.lstrip().startswith("# ") for l in lines[:10]):
        title = f"# \u5468\u590d\u76d8 \u00b7 {args.week}\n\n"
        text = title + text
    vault = pathlib.Path(args.vault).resolve()
    folder = (vault / "日记").resolve()
    try:
        folder.relative_to(vault)
    except ValueError:
        sys.stdout.write(json.dumps({"ok": False, "error": "bad vault"}))
        sys.exit(2)
    folder.mkdir(parents=True, exist_ok=True)
    dest = (folder / f"周复盘-{args.week}.md").resolve()
    try:
        dest.relative_to(vault)
    except ValueError:
        sys.stdout.write(json.dumps({"ok": False, "error": "bad path"}))
        sys.exit(2)
    tmp = dest.with_suffix(".md.tmp")
    if not text.endswith("\n"):
        text += "\n"
    tmp.write_text(text, encoding="utf-8", newline="\n")
    tmp.replace(dest)
    sys.stdout.write(json.dumps({"ok": True, "path": str(dest)}, ensure_ascii=True))


if __name__ == "__main__":
    main()
