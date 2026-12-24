#!/data/data/com.termux/files/usr/bin/bash
# 14 天反思 Termux 安装脚本（手机或平板通用）
# 用法：
#   bash install.sh --role phone     # 手机（数据源头，可修改）
#   bash install.sh --role tablet    # 平板（只读，自动同步手机）
# 可选：--skip-pkg 跳过 pkg install；--install-dir <目录> 指定安装目录
set -u
export HOME="${HOME:-/data/data/com.termux/files/home}"
export PREFIX="${PREFIX:-/data/data/com.termux/files/usr}"
ROLE="phone"
SKIP_PKG=0
INSTALL_DIR="${REFLECTION_INSTALL_DIR:-$HOME/60day-reflection}"
SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
while [ $# -gt 0 ]; do
  case "$1" in
    --role)
      [ $# -ge 2 ] || { echo "--role 后面缺参数（phone 或 tablet）"; exit 2; }
      ROLE="$2"; shift 2 ;;
    --skip-pkg) SKIP_PKG=1; shift ;;
    --install-dir)
      [ $# -ge 2 ] || { echo "--install-dir 后面缺目录"; exit 2; }
      INSTALL_DIR="$2"; shift 2 ;;
    -h|--help) sed -n '2,7p' "$0"; exit 0 ;;
    *) echo "未知参数：$1"; exit 2 ;;
  esac
done
case "$ROLE" in phone|tablet) ;; *) echo "role 只能是 phone 或 tablet"; exit 2 ;; esac
export PATH="$PREFIX/bin:$HOME/bin:$PATH"
export DEBIAN_FRONTEND=noninteractive

if [ ! -f "$SCRIPT_DIR/devices/common/server.py" ]; then
  echo "请在仓库目录里运行本脚本（当前：$SCRIPT_DIR）"
  exit 1
fi

if [ "$SKIP_PKG" != "1" ]; then
  echo "== 安装依赖（python / curl / openssh / termux-api / android-tools / procps / util-linux）=="
  dpkg --force-confold --configure -a >/dev/null 2>&1 || true
  apt-get -y -o Dpkg::Options::="--force-confold" -f install >/dev/null 2>&1 || true
  pkg install -y python curl openssh termux-api android-tools procps util-linux || {
    echo "pkg install 失败，请检查网络后重试（或加 --skip-pkg 跳过）"
    exit 1
  }
fi

echo "== 拷贝程序到 $INSTALL_DIR =="
mkdir -p "$INSTALL_DIR/lib" "$HOME/bin" "$HOME/.termux/boot"
cp "$SCRIPT_DIR/devices/common/server.py" "$INSTALL_DIR/server.py"
cp "$SCRIPT_DIR/devices/common/index.html" "$INSTALL_DIR/index.html"
cp "$SCRIPT_DIR/devices/common/rest_windows.py" "$INSTALL_DIR/rest_windows.py"
cp "$SCRIPT_DIR/lib/config.py" "$INSTALL_DIR/lib/config.py"
cp "$SCRIPT_DIR/lib/plan_parse.py" "$INSTALL_DIR/lib/plan_parse.py"
cp "$SCRIPT_DIR/devices/common/block-distractions.sh" "$HOME/bin/block-distractions.sh"
cp "$SCRIPT_DIR/devices/common/reflection-web-start.sh" "$HOME/bin/reflection-web-start.sh"
cp "$SCRIPT_DIR/devices/common/start-daemons.sh" "$HOME/bin/start-daemons.sh"
cp "$SCRIPT_DIR/devices/common/rish" "$HOME/bin/rish"
cp "$SCRIPT_DIR/devices/common/boot-start.sh" "$HOME/.termux/boot/start-reflection.sh"
chmod 755 "$HOME/bin/block-distractions.sh" "$HOME/bin/reflection-web-start.sh" \
          "$HOME/bin/start-daemons.sh" "$HOME/bin/rish" "$HOME/.termux/boot/start-reflection.sh"
if [ "$ROLE" = "phone" ]; then
  cp "$SCRIPT_DIR/devices/phone/focus-reminders.sh" "$HOME/bin/focus-reminders.sh"
  chmod 755 "$HOME/bin/focus-reminders.sh"
else
  rm -f "$HOME/bin/focus-reminders.sh"
  if [ -f "$HOME/.focus-reminders.pid" ]; then
    kill "$(cat "$HOME/.focus-reminders.pid")" 2>/dev/null || true
    rm -f "$HOME/.focus-reminders.pid"
  fi
fi

# 记住安装目录，Termux:Boot 和后台脚本据此定位（自定义 --install-dir 也能用）
echo "$INSTALL_DIR" > "$HOME/.reflection-dir"

if [ ! -f "$INSTALL_DIR/config.ini" ]; then
  cp "$SCRIPT_DIR/config.example.ini" "$INSTALL_DIR/config.ini"
  echo "已生成 $INSTALL_DIR/config.ini（模板）"
fi
python3 "$INSTALL_DIR/lib/config.py" set server role "$ROLE" --path "$INSTALL_DIR/config.ini" >/dev/null
chmod 600 "$INSTALL_DIR/config.ini" 2>/dev/null || true

echo "== 重启旧服务（让新配置生效）=="
for pf in "$HOME/.reflection-web.pid" "$HOME/.block-distractions.pid" "$HOME/.focus-reminders.pid"; do
  if [ -f "$pf" ]; then
    kill "$(cat "$pf" 2>/dev/null)" 2>/dev/null || true
    rm -f "$pf"
  fi
done
sleep 1

echo "== 启动服务 =="
termux-wake-lock >/dev/null 2>&1 || true
"$HOME/bin/start-daemons.sh"

cat <<EOF

安装完成（角色：$ROLE）。还差最后几步：
1. 编辑配置（填电脑路径、SSH 主机别名、端口等）：
   nano $INSTALL_DIR/config.ini
   改完重启服务：
   kill \$(cat $HOME/.reflection-web.pid 2>/dev/null) 2>/dev/null; $HOME/bin/start-daemons.sh
2. 浏览器打开 http://127.0.0.1:8765/ 加到桌面。
3. 手机/平板后台权限：设置里把 Termux、Termux:API、Termux:Boot 设为「手动管理」并允许自启动/关联启动/后台活动，电池设为「无限制」；打开一次 Termux:Boot。
4. 想让拦截生效：在 Termux 里运行 pkg install android-tools，连电脑执行 adb tcpip 5555（或安装并启动 Shizuku，把原版 rish 放到 ~/rish.shizuku）。
5. 同步到电脑 Obsidian：见 docs/SETUP-SSH.md，配置免密 SSH 和 ~/.ssh/config 的 [ssh] hosts。
EOF
