#!/data/data/com.termux/files/usr/bin/bash
# 在 Termux 终端里手动拉起全部后台服务（拦截 + 反思网页 + 提醒）
export HOME="${HOME:-/data/data/com.termux/files/home}"
export PREFIX="${PREFIX:-/data/data/com.termux/files/usr}"
export PATH="$PREFIX/bin:$HOME/bin:$PATH"
export TMPDIR="$PREFIX/tmp"
mkdir -p "$TMPDIR" 2>/dev/null
setsid nohup "$HOME/bin/block-distractions.sh" >> "$HOME/block-distractions.log" 2>&1 < /dev/null &
"$HOME/bin/reflection-web-start.sh"
if [ -x "$HOME/bin/focus-reminders.sh" ]; then
  setsid nohup "$HOME/bin/focus-reminders.sh" >> "$HOME/focus-reminders.log" 2>&1 < /dev/null &
fi
