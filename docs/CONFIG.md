# 配置说明（config.ini）

先把 `config.example.ini` 复制为 `config.ini`（安装脚本会自动复制），再按下面说明修改。`config.ini` 已在 `.gitignore` 中，不要提交。

## [general]

| 键 | 说明 | 示例 |
|---|---|---|
| start_date | 旧版数据兼容用的起始日期（新版以 `data.json` 的 `_round.start` 为准，首次打开当天自动为第 1 天） | 2026-12-18 |
| days | 每轮天数；新版固定按 14 天一轮，此项仅作旧数据回退 | 14 |
| title | 页面和提醒里显示的名字 | 该干正事了 |

## [server]

| 键 | 说明 | 示例 |
|---|---|---|
| role | phone＝手机（数据源头，可修改）；tablet＝平板（只读，自动同步手机） | phone |
| host | 监听地址，只能填本机地址（127.0.0.1 / localhost / ::1） | 127.0.0.1 |
| port | 网页端口，手机和平板可以不同 | 8765 |

## [reminders]

| 键 | 说明 | 示例 |
|---|---|---|
| save_times | 周日多次「同步第二大脑」提醒，逗号分隔 | 14:00,19:00,22:00 |
| morning / noon / evening / charge / reflect | 每日固定提醒时间（早读/午睡/晚间收尾/手机充电/反思） | 07:30 / 12:40 / 21:30 / 22:10 / 22:20 |

电脑提醒的计划任务时间由 `install.ps1` 按 `reflect` 注册；改了 `reflect` 后重新运行 `install.ps1` 或手动改计划任务。

## [pc]

| 键 | 说明 | 示例 |
|---|---|---|
| python_exe | 电脑上 Python 命令或完整路径 | python（或 C:/Python312/python.exe） |
| root | 本仓库在电脑上的根目录 | C:/Users/YOUR_USER/60day-reflection |
| obsidian_vault | Obsidian 库目录 | C:/Users/YOUR_USER/Documents/Obsidian Vault |
| daily_file | 每日主线笔记路径 | C:/Users/YOUR_USER/Documents/Obsidian Vault/每日主线.md |
| workbook_path | 电脑桌面版表格（可选） | C:/Users/YOUR_USER/Desktop/14天反思.xlsx |
| backups_dir | 手机备份在电脑上的保存目录 | C:/Users/YOUR_USER/60day-reflection/backups |

## [ssh]

| 键 | 说明 | 示例 |
|---|---|---|
| hosts | 手机/平板 `~/.ssh/config` 里的主机别名，按顺序尝试（主路,备路） | pc-lan,pc-ts |
| config | 手机/平板上的 ssh 配置文件 | ~/.ssh/config |
| connect_timeout | 与 hosts 一一对应的超时秒数 | 6,4 |

## [blocker]

| 键 | 说明 |
|---|---|
| blocklist | 任务时间禁用的应用包名，空格分隔；模板里是常见应用示例，请按需删改；浏览器和 QQ 不要放进来 |

查看某个应用的包名：打开应用后，在电脑执行 `adb shell dumpsys window | findstr mCurrentFocus`。
