# 该干正事了 · 14 天反思

一句话：给注意力装个刹车片——把每天要做的事写下来，到点提醒你；想摸鱼时，手机先替你把门。

手机/平板本地运行的复盘网页 + 到点提醒 + 娱乐应用拦截 + 同步 Obsidian 日记 / 周复盘 / 周备份。全部数据留在自己设备上，不联云。

> **独立 Android APK（推荐，无需 Termux/Shizuku）**：可直接到 [Releases](https://github.com/sun666-market/60day-reflection/releases/latest) 下载 `reflection60-v1.1.apk`（仓库内路径 `android/dist/reflection60-v1.1.apk`），包含内置「该干正事了」14 天反思网页（夜跑霓虹主题）+ 普通权限软拦截专注守护。安装、授权、构建与限制见 [android/README.md](android/README.md)。下面的 Termux 安装方式保留给旧的同步/电脑端方案。

## 功能

- **反思页面**：14 天一轮，每天一页；首次打开当天自动算第 1 天，按自然日推进。三列表格 +「每日反思」，自动保存；「启动计划」后当天计划锁定。
- **轮次与导出**：第 14 天页底部可「导出成文件」（Markdown / JSON），或点「如果你不愿意成为废物，就按下这个开始下一轮吧」开启新一轮；旧轮次保留在历史里，可查看和导出。
- **到点提醒**：表格里写 `14:00 写论文` 这类「时间 + 任务」会自动弹手机通知；电脑「每日主线.md」里带时间的任务也会同步提醒。
- **每日固定提醒**：早读、午睡、晚间收尾、手机充电、反思等时间可在配置里改。
- **娱乐应用拦截**：只有当天表里写了「休息」的时间段能开娱乐应用；任务时间和未安排时间禁用；浏览器和 QQ 不拦。
- **第二大脑同步**：每天把内容写进 Obsidian 日记；周日自动生成周复盘；每周自动备份，并在周日多次提醒保存。
- **手机 → 平板只读同步**：以手机为准，平板自动拉取手机数据，平板上不能改。

## 目录

```
config.example.ini    配置模板（复制为 config.ini 后填自己的值；config.ini 不入库）
install.ps1           电脑端安装脚本
install.sh            手机/平板 Termux 安装脚本
scan_secrets.py       提交前个人信息扫描
android/              独立 Android APK 工程（WebView 反思页 + 软拦截守护，见 android/README.md）
devices/common/       手机和平板共用程序（server.py、index.html、拦截脚本、启动脚本）
devices/phone/        手机额外脚本（focus-reminders.sh）
pc/                   电脑端脚本（同步中转、每日主线导出、日记/周复盘/备份接收、桌面提醒）
lib/config.py         各脚本统一的配置读取模块
lib/plan_parse.py     时间解析与规则行过滤（服务端与每日主线导出共用）
docs/                 配置说明、SSH 配置、脱敏检查清单
examples/             虚构示例数据
```

## 快速开始

按「电脑 → 手机 → 平板」顺序安装。

### 1. 电脑（Windows）

```powershell
# 把仓库克隆或复制到电脑，进入仓库目录后运行：
powershell -ExecutionPolicy Bypass -File install.ps1 `
  -PythonExe "python" `
  -Vault "C:/Users/你的用户名/Documents/Obsidian Vault" `
  -DailyFile "C:/Users/你的用户名/Documents/Obsidian Vault/每日主线.md"
```

脚本会生成 `config.ini`、填好电脑路径并注册每天 22:20 的提醒计划任务（时间可在配置里改）。

可选：生成桌面表格 `python pc/generate_workbook.py`（需要 `pip install openpyxl`）。

### 2. 手机（荣耀等安卓 Termux）

在手机 Termux 里：

```bash
pkg install -y git python
git clone <本仓库地址> ~/60day-reflection-src
cd ~/60day-reflection-src && bash install.sh --role phone
nano ~/60day-reflection/config.ini    # 填 [pc] 路径和 [ssh] 主机别名
```

### 3. 平板（小米等安卓 Termux）

与手机相同，只把 `--role` 换成 `tablet`，并且在 `config.ini` 里 `role = tablet`（脚本已自动写入）。

### 4. 配置免密 SSH（手机/平板 → 电脑）

见 [docs/SETUP-SSH.md](docs/SETUP-SSH.md)。配好后手机/平板才能把日记、周复盘、备份送到电脑，并拉取每日主线。

## 配置

所有可改项见 [docs/CONFIG.md](docs/CONFIG.md)。电脑端配置在仓库根目录的 `config.ini`；手机/平板配置在安装目录（默认 `~/60day-reflection/config.ini`）。`config.ini` 不要提交到仓库。

## 隐私

- 个人数据不进仓库：`config.ini`、`data.json`、同步日志、备份、密钥都在 `.gitignore` 里；Obsidian 日记写到你的库目录，不在仓库内。
- 提交前运行 `python scan_secrets.py` 检查是否漏了个人信息；自定义敏感词可写到 `scan_words.txt`（不入库）。
- 详细清单见 [docs/SECURITY-CHECKLIST.md](docs/SECURITY-CHECKLIST.md)。

## 常见问题

- **页面打不开**：在 Termux 运行 `~/bin/start-daemons.sh`，再打开 `http://127.0.0.1:8765/`。
- **提醒/同步不动**：检查 Termux 是否被系统冻结（设置里给 Termux、Termux:API、Termux:Boot 手动管理 + 允许后台活动 + 电池无限制）。
- **拦截没生效**：Termux 运行 `~/bin/rish -c 'id'` 看是否返回 `uid=2000`；没有就执行 `adb tcpip 5555` 或启动 Shizuku。

## 许可

可自由下载用于个人学习/自用，禁止商业转售。
