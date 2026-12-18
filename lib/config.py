#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""统一配置读取：环境变量 REFLECTION_CONFIG > 安装目录/仓库的 config.ini > config.local.ini。
命令行：
  python config.py get SECTION KEY [默认值]
  python config.py set SECTION KEY VALUE [--path 配置文件]
  python config.py path
"""
import configparser
import os
import pathlib
import re
import sys

ENV_KEY = "REFLECTION_CONFIG"
_cache = None
_cache_path = None


def find_config():
    env = os.environ.get(ENV_KEY)
    if env:
        return pathlib.Path(env).expanduser()
    here = pathlib.Path(__file__).resolve()
    candidates = [
        here.parent.parent / "config.ini",   # 安装目录/lib/config.py -> 安装目录/config.ini
        here.parent / "config.ini",
        pathlib.Path.cwd() / "config.ini",
        pathlib.Path.cwd() / "config.local.ini",
    ]
    for p in candidates:
        if p.exists():
            return p
    return candidates[0]


def load(path=None, use_cache=True):
    global _cache, _cache_path
    p = pathlib.Path(path).expanduser() if path else find_config()
    key = str(p.resolve()) if p.exists() else None
    if use_cache and _cache is not None and _cache_path == key:
        return _cache
    cp = configparser.ConfigParser(inline_comment_prefixes=(";", "#"), interpolation=None)
    if p.exists():
        cp.read(str(p), encoding="utf-8-sig")
    if use_cache:
        _cache, _cache_path = cp, key
    return cp


def get(cp, section, key, fallback=""):
    try:
        val = cp.get(section, key)
    except Exception:
        return fallback
    val = val.strip()
    return val if val != "" else fallback


def get_int(cp, section, key, fallback):
    try:
        return int(get(cp, section, key, str(fallback)))
    except Exception:
        return fallback


def get_list(cp, section, key, fallback=""):
    raw = get(cp, section, key, fallback)
    return [x.strip() for x in raw.split(",") if x.strip()]


def expand(path):
    return pathlib.Path(os.path.expanduser(str(path))).resolve()


def _set_value(path, section, key, value):
    """逐行修改 ini，保留注释和其他配置；文件编码统一为无 BOM UTF-8。"""
    global _cache
    p = pathlib.Path(path).expanduser()
    p.parent.mkdir(parents=True, exist_ok=True)
    lines = p.read_text(encoding="utf-8-sig").splitlines() if p.exists() else []
    sec_re = re.compile(r"^\s*\[([^\]]+)\]\s*$")
    key_re = re.compile(r"^\s*" + re.escape(key) + r"\s*=")
    cur = None
    sec_start = sec_end = None
    key_idx = None
    for i, line in enumerate(lines):
        m = sec_re.match(line)
        if m:
            if cur == section and sec_end is None:
                sec_end = i
            cur = m.group(1).strip()
            if cur == section and sec_start is None:
                sec_start = i
            continue
        if cur == section and key_idx is None and key_re.match(line):
            key_idx = i
    if sec_start is None:
        lines.extend([f"[{section}]", f"{key} = {value}"])
    elif key_idx is not None:
        lines[key_idx] = f"{key} = {value}"
    else:
        pos = sec_end if sec_end is not None else len(lines)
        lines.insert(pos, f"{key} = {value}")
    p.write_text("\n".join(lines) + "\n", encoding="utf-8", newline="\n")
    _cache = None
    _cache_path = None


def main():
    args = sys.argv[1:]
    if not args:
        sys.stdout.write("用法：config.py get SECTION KEY [默认值] | set SECTION KEY VALUE [--path 文件] | path\n")
        return 2
    cmd = args[0]
    if cmd == "path":
        sys.stdout.write(str(find_config()) + "\n")
        return 0
    if cmd == "get" and len(args) >= 3:
        cp = load()
        fallback = args[3] if len(args) > 3 else ""
        sys.stdout.write(get(cp, args[1], args[2], fallback) + "\n")
        return 0
    if cmd == "set" and len(args) >= 4:
        path = None
        if "--path" in args:
            i = args.index("--path")
            if i + 1 >= len(args):
                sys.stdout.write("--path 缺少文件路径\n")
                return 2
            path = args[i + 1]
            del args[i:i + 2]
        if len(args) != 4:
            sys.stdout.write("用法：config.py set SECTION KEY VALUE [--path 文件]\n")
            return 2
        target = pathlib.Path(path).expanduser() if path else find_config()
        _set_value(target, args[1], args[2], args[3])
        sys.stdout.write("ok\n")
        return 0
    sys.stdout.write("参数不正确\n")
    return 2


if __name__ == "__main__":
    sys.exit(main())
