#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""提交前扫描个人信息：个人路径、内网 IP、邮箱、手机号、学号、私钥、token 等。
用法：python scan_secrets.py [仓库目录]
有命中返回码 1，无命中返回 0。
自定义敏感词可写到同目录的 scan_words.txt（每行一个词，已被 .gitignore 忽略）。
"""
import pathlib
import re
import subprocess
import sys

SKIP_DIRS = {".git", "__pycache__", ".venv", "node_modules", ".obsidian", ".ssh"}
SKIP_FILES = {"config.ini", "config.local.ini", "scan_words.txt"}
TEXT_EXT = {".py", ".sh", ".ps1", ".html", ".md", ".ini", ".txt", ".json", ".yml", ".yaml", ".toml", ".cfg", ".example"}
FORBIDDEN_TRACKED = re.compile(
    r"(^|/)(config\.ini|config\.local\.ini|data\.json|daily_tasks\.json|fired\.json|"
    r"diary_sync\.json|backup_done\.json|phone_sync\.json|weekly_done\.json|role\.txt|"
    r".*\.(log|pid|xlsx))$"
)
FORBIDDEN_DIRS = re.compile(r"(^|/)(sync|backups|weekly)/")

PATTERNS = [
    ("内网IP", re.compile(r"\b(?:10\.\d{1,3}|192\.168|172\.(?:1[6-9]|2\d|3[01]))\.\d{1,3}\.\d{1,3}\b")),
    ("Windows个人路径", re.compile(r"[A-Za-z]:[\\/]Users[\\/](?!YOUR_USER|<)[A-Za-z0-9_.-]+")),
    ("邮箱", re.compile(r"[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}")),
    ("手机号", re.compile(r"(?<!\d)1[3-9]\d{9}(?!\d)")),
    ("身份证号", re.compile(r"(?<!\d)\d{17}[\dXx](?!\d)")),
    ("学号/长数字", re.compile(r"(?<!\d)\d{10,12}(?!\d)")),
    ("私钥", re.compile(r"-----BEGIN [A-Z ]*PRIVATE KEY-----")),
    ("令牌", re.compile(r"\b(?:ghp_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,}|sk-[A-Za-z0-9]{20,})\b")),
]


def load_custom_words(root):
    p = root / "scan_words.txt"
    if not p.exists():
        return []
    words = []
    try:
        for line in p.read_text(encoding="utf-8-sig").splitlines():
            w = line.strip()
            if w:
                words.append(w)
    except Exception:
        pass
    return words


def tracked_problems(root):
    problems = []
    try:
        r = subprocess.run(["git", "-C", str(root), "ls-files"], capture_output=True, text=True, timeout=10)
        if r.returncode != 0:
            return problems
        for rel in r.stdout.splitlines():
            norm = rel.replace("\\", "/")
            if FORBIDDEN_TRACKED.search(norm) or FORBIDDEN_DIRS.search(norm):
                problems.append(f"{rel}: [已跟踪个人数据文件] 不应提交到 Git")
    except Exception:
        pass
    return problems


def main():
    root = pathlib.Path(sys.argv[1] if len(sys.argv) > 1 else pathlib.Path(__file__).resolve().parent).resolve()
    patterns = list(PATTERNS)
    custom = load_custom_words(root)
    if custom:
        patterns.append(("自定义敏感词", re.compile("|".join(re.escape(w) for w in custom), re.IGNORECASE)))
    hits = tracked_problems(root)
    for p in sorted(root.rglob("*")):
        if not p.is_file():
            continue
        rel = p.relative_to(root)
        if any(part in SKIP_DIRS for part in rel.parts):
            continue
        if p.name in SKIP_FILES:
            continue
        if p.suffix.lower() not in TEXT_EXT and p.name not in {"rish", "LICENSE", ".gitignore", ".gitattributes", "CHANGELOG"}:
            continue
        try:
            lines = p.read_text(encoding="utf-8-sig").splitlines()
        except Exception:
            continue
        for idx, line in enumerate(lines, 1):
            for name, rx in patterns:
                m = rx.search(line)
                if m:
                    hits.append(f"{rel}:{idx}: [{name}] {m.group(0)}")
    if hits:
        print("\n".join(hits))
        print(f"\n发现 {len(hits)} 处可疑内容，先脱敏再提交。")
        return 1
    print("扫描通过：未发现个人信息或密钥。")
    return 0


if __name__ == "__main__":
    sys.exit(main())
