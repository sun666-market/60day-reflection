# 手机/平板免密 SSH 到电脑

手机和平板通过 SSH 调电脑上的脚本（同步日记、周复盘、备份、拉取每日主线）。目标：在 Termux 里执行 `ssh pc-lan echo ok` 不用输密码。

## 一、电脑开启 OpenSSH 服务（管理员 PowerShell）

```powershell
Add-WindowsCapability -Online -Name OpenSSH.Server~~~~0.0.1.0
Start-Service sshd
Set-Service -Name sshd -StartupType Automatic
New-NetFirewallRule -Name sshd -DisplayName 'OpenSSH Server (sshd)' -Enabled True -Direction Inbound -Protocol TCP -Action Allow -LocalPort 22
```

查看电脑局域网 IP：`ipconfig`（找 WLAN 的 IPv4 地址，四段数字，填到下面配置里）。

## 二、手机/平板生成密钥

在 Termux 里：

```bash
pkg install -y openssh
mkdir -p ~/.ssh && chmod 700 ~/.ssh
ssh-keygen -t ed25519 -N "" -f ~/.ssh/id_ed25519
cat ~/.ssh/id_ed25519.pub
```

把输出的一整行（`ssh-ed25519 AAAA...`）复制下来。

## 三、把公钥放到电脑

Windows 账号属于管理员组时，sshd 要求公钥放在：

```
C:\ProgramData\ssh\administrators_authorized_keys
```

（普通账号放 `C:\Users\你的用户名\.ssh\authorized_keys`。）用管理员 PowerShell 追加公钥并修权限：

```powershell
$pub = 'ssh-ed25519 AAAA...这里换成你的公钥...'
Add-Content -Path 'C:\ProgramData\ssh\administrators_authorized_keys' -Value $pub -Encoding ascii
icacls 'C:\ProgramData\ssh\administrators_authorized_keys' /inheritance:r /grant '*S-1-5-32-544:F' /grant '*S-1-5-18:F'
Restart-Service sshd
```

## 四、手机/平板写 SSH 配置

`nano ~/.ssh/config`，填入（主机别名要跟仓库 `config.ini` 的 `[ssh] hosts` 一致）：

```
Host pc-lan
    HostName 电脑的局域网IP
    User 你的Windows用户名
    Port 22
    IdentityFile ~/.ssh/id_ed25519

Host pc-ts
    HostName 127.0.0.1
    User 你的Windows用户名
    Port 2222
    IdentityFile ~/.ssh/id_ed25519
```

- `pc-lan` 是局域网主路，把 IP 换成电脑实际地址；电脑 DHCP 换了 IP 要回来改这里。
- `pc-ts` 是备路（例如 Tailscale 转发到本机 2222 端口）；没有备路可以删掉，并把 `config.ini` 的 `hosts` 改成只写 `pc-lan`。
- 手机和电脑必须在同一个局域网（或 Tailscale 已连通）。
- Windows 上 sshd 的默认 shell 建议保持 `cmd.exe`（仓库默认命令按 cmd 写法）；如果改成 PowerShell，远程引号命令需要自行加 `&` 调用符。

## 五、测试

```bash
chmod 600 ~/.ssh/config ~/.ssh/id_ed25519
ssh pc-lan echo ok
ssh -o BatchMode=yes pc-lan echo ok
```

第一次 `ssh pc-lan` 会问是否信任电脑指纹，输入 `yes` 回车；之后 `BatchMode=yes` 不用输密码并返回 `ok` 即成功。也可以直接 `ssh -o StrictHostKeyChecking=accept-new -o BatchMode=yes pc-lan echo ok` 自动接受首次指纹。若失败：

1. 电脑 `Get-Service sshd` 是否 Running；
2. 手机 `nc -vz 电脑IP 22` 端口是否通（Windows 防火墙）；
3. 看电脑 `C:\ProgramData\ssh\logs\sshd.log` 里的报错（常见是公钥文件权限不对或放错位置）。
