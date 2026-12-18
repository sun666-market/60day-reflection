# 脱敏检查清单（提交前逐条确认）

- [ ] 仓库是**私有**，没有公开。
- [ ] `config.ini` 没有加入版本控制（`git status` 看不到它，或显示在 `.gitignore` 里）。
- [ ] 没有提交 `data.json`、`daily_tasks.json`、`fired.json`、`weekly_done.json`、`diary_sync.json`、`backup_done.json`、`phone_sync.json`、`role.txt`。
- [ ] 没有提交 `sync/`、`backups/`、`weekly/`、`*.log`、`*.pid`。
- [ ] 没有提交任何日记、周复盘、备份文件、截图。
- [ ] 没有提交 `~/.ssh` 私钥、`known_hosts`、`*.key`、`*.pem`。
- [ ] 代码和文档里没有真实姓名、学号、手机号、邮箱、内网 IP、Windows 用户名、Obsidian 个人路径。
- [ ] 提交前运行扫描：

```bash
python scan_secrets.py
```

返回「扫描通过」才能提交；有命中就按提示改掉再扫。

- [ ] 用 `git log --stat` 检查提交历史里没有意外文件（一旦进过历史，删掉文件也还能被找回；泄露过密钥要立刻作废换新）。

> 注意：本文档自身的文字不会写入真实个人信息；`scan_secrets.py` 也会扫描自身和本文档，只跳过 `config.ini` 等本地配置。需要额外检查个人敏感词时，把词写进同目录 `scan_words.txt`（每行一个，已被 `.gitignore` 忽略）。
