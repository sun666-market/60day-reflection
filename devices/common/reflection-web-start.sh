#!/data/data/com.termux/files/usr/bin/bash
# 启动 14 天反思 本地网页服务（端口从 config.ini 读取，默认 127.0.0.1:8765）
export HOME="${HOME:-/data/data/com.termux/files/home}"
export PREFIX="${PREFIX:-/data/data/com.termux/files/usr}"
export PATH="$PREFIX/bin:$HOME/bin:$PATH"
INSTALL_DIR="${REFLECTION_DIR:-$(cat "$HOME/.reflection-dir" 2>/dev/null || echo "$HOME/60day-reflection")}"
termux-wake-lock >/dev/null 2>&1
cd "$INSTALL_DIR" || exit 1
PORT="$(python3 "$INSTALL_DIR/lib/config.py" get server port 8765 2>/dev/null)"
[ -z "$PORT" ] && PORT=8765
server_pids() { ps -ef 2>/dev/null | awk '/[p]ython3 server\.py/{print $2}'; }
http_ok() {
  python3 - "$PORT" <<'PY'
import sys, urllib.request
try:
    with urllib.request.urlopen(f"http://127.0.0.1:{sys.argv[1]}/", timeout=3) as r:
        sys.exit(0 if r.status == 200 else 1)
except Exception:
    sys.exit(1)
PY
}
# 已有服务且 HTTP 正常：只修正 pid 文件后退出
for pid in $(server_pids); do
  if http_ok; then
    echo "$pid" > "$HOME/.reflection-web.pid"
    exit 0
  fi
done
# 卡死或重复的旧进程先清掉，再重新启动
for pid in $(server_pids); do kill "$pid" 2>/dev/null; done
sleep 1
for pid in $(server_pids); do kill -9 "$pid" 2>/dev/null; done
setsid nohup python3 server.py >> "$HOME/reflection-web.log" 2>&1 < /dev/null &
sleep 1
NEWPID=$(server_pids | tail -1)
[ -n "$NEWPID" ] && echo "$NEWPID" > "$HOME/.reflection-web.pid"
