#!/data/data/com.termux/files/usr/bin/sh
# Termux:Boot 开机钩子：等网络就绪后连本机 adb 并拉起全部后台服务
export HOME="${HOME:-/data/data/com.termux/files/home}"
export PREFIX="${PREFIX:-/data/data/com.termux/files/usr}"
export PATH="$PREFIX/bin:$HOME/bin:$PATH"
export TMPDIR="$PREFIX/tmp"
sleep 30
"$PREFIX/bin/adb" connect 127.0.0.1:5555 </dev/null >/dev/null 2>&1 || true
"$HOME/bin/start-daemons.sh"
