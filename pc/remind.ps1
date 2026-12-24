# 14 天反思 电脑桌面提醒：每天定时弹右上角提醒窗 + 系统通知
# 配置从仓库根目录 config.ini 读取（[general] title、[pc] workbook_path、[reminders] reflect）
param([string]$ConfigPath = "")
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
if (-not $ConfigPath) { $ConfigPath = Join-Path $root 'config.ini' }
$cfg = @{}
$curSec = ''
if (Test-Path $ConfigPath) {
    Get-Content -Path $ConfigPath -Encoding UTF8 | ForEach-Object {
        if ($_ -match '^\s*\[([^\]]+)\]\s*$') { $curSec = $Matches[1].Trim(); return }
        if ($_ -match '^\s*([^#;\[][^=]*?)\s*=\s*(.*?)\s*$') {
            $k = $Matches[1].Trim()
            $v = [regex]::Replace($Matches[2].Trim(), '\s+[;#].*$', '').Trim()
            if ($curSec) { $cfg["$curSec.$k"] = $v } else { $cfg[$k] = $v }
        }
    }
}
$title = if ($cfg['general.title']) { $cfg['general.title'] } else { '14 天反思' }
$reflectTime = if ($cfg['reminders.reflect']) { $cfg['reminders.reflect'] } else { '22:20' }
$target = $cfg['pc.workbook_path']
if (-not $target) { $target = Join-Path ([Environment]::GetFolderPath('Desktop')) '14天反思.xlsx' }
$log = Join-Path $PSScriptRoot 'remind.log'

function Write-Log([string]$msg) {
    try { Add-Content -Path $log -Value "$(Get-Date -Format 'yyyy-MM-dd HH:mm:ss') $msg" } catch { }
}

# 1) 系统 toast（若系统没开通知/勿扰会不显示，所以另外还有下面的弹窗）
try {
    [Windows.UI.Notifications.ToastNotificationManager, Windows.UI.Notifications, ContentType = WindowsRuntime] > $null
    [Windows.Data.Xml.Dom.XmlDocument, Windows.Data.Xml.Dom.XmlDocument, ContentType = WindowsRuntime] > $null
    $appId = '{1AC14E77-02E7-4E5D-B744-2EB1AE5198B7}\WindowsPowerShell\v1.0\powershell.exe'
    $escTitle = [System.Security.SecurityElement]::Escape($title)
    $escReflect = [System.Security.SecurityElement]::Escape($reflectTime)
    $xml = @"
<toast>
  <visual>
    <binding template="ToastGeneric">
      <text>$escTitle</text>
      <text>$escReflect 了：打开「$escTitle」，填今天这一页</text>
    </binding>
  </visual>
  <audio silent="true"/>
</toast>
"@
    $doc = New-Object Windows.Data.Xml.Dom.XmlDocument
    $doc.LoadXml($xml)
    $toast = New-Object Windows.UI.Notifications.ToastNotification $doc
    [Windows.UI.Notifications.ToastNotificationManager]::CreateToastNotifier($appId).Show($toast)
    Write-Log 'toast ok'
} catch {
    Write-Log "toast error: $($_.Exception.Message)"
}

# 2) 右上角置顶提醒窗（点「打开」直接打开表格；5 分钟没管自动消失）
try {
    Add-Type -AssemblyName System.Windows.Forms
    Add-Type -AssemblyName System.Drawing

    $form = New-Object System.Windows.Forms.Form
    $form.Text = $title
    $form.FormBorderStyle = [System.Windows.Forms.FormBorderStyle]::None
    $form.ShowInTaskbar = $false
    $form.TopMost = $true
    $form.StartPosition = [System.Windows.Forms.FormStartPosition]::Manual
    $form.BackColor = [System.Drawing.Color]::FromArgb(31, 41, 55)
    $form.ForeColor = [System.Drawing.Color]::White
    $form.Font = New-Object System.Drawing.Font('Microsoft YaHei UI', 10.5)

    $w = 430
    $h = 190
    $form.Size = New-Object System.Drawing.Size($w, $h)
    $wa = [System.Windows.Forms.Screen]::PrimaryScreen.WorkingArea
    $form.Location = New-Object System.Drawing.Point(($wa.Right - $w - 24), ($wa.Top + 24))

    $titleLabel = New-Object System.Windows.Forms.Label
    $titleLabel.Text = "$title · 该填表了"
    $titleLabel.Font = New-Object System.Drawing.Font('Microsoft YaHei UI', 15, [System.Drawing.FontStyle]::Bold)
    $titleLabel.ForeColor = [System.Drawing.Color]::White
    $titleLabel.BackColor = [System.Drawing.Color]::Transparent
    $titleLabel.AutoSize = $false
    $titleLabel.SetBounds(24, 20, 382, 32)
    $form.Controls.Add($titleLabel)

    $body = New-Object System.Windows.Forms.Label
    $body.Text = "$reflectTime 了，打开「$title」填今天这一页。`n写完三行反思就收工。"
    $body.ForeColor = [System.Drawing.Color]::FromArgb(229, 231, 235)
    $body.BackColor = [System.Drawing.Color]::Transparent
    $body.AutoSize = $false
    $body.SetBounds(24, 60, 382, 48)
    $form.Controls.Add($body)

    $btnOpen = New-Object System.Windows.Forms.Button
    $btnOpen.Text = "打开表格"
    $btnOpen.FlatStyle = [System.Windows.Forms.FlatStyle]::Flat
    $btnOpen.FlatAppearance.BorderSize = 0
    $btnOpen.BackColor = [System.Drawing.Color]::FromArgb(59, 130, 246)
    $btnOpen.ForeColor = [System.Drawing.Color]::White
    $btnOpen.SetBounds(24, 122, 190, 38)
    $btnOpen.Add_Click({
        if (Test-Path $script:target) {
            try { Start-Process -FilePath $script:target } catch { }
        } else {
            [System.Windows.Forms.MessageBox]::Show("没找到表格：" + $script:target, $title) | Out-Null
        }
        $script:reminderForm.Close()
    })
    $form.Controls.Add($btnOpen)

    $btnOk = New-Object System.Windows.Forms.Button
    $btnOk.Text = '知道了'
    $btnOk.FlatStyle = [System.Windows.Forms.FlatStyle]::Flat
    $btnOk.FlatAppearance.BorderSize = 0
    $btnOk.BackColor = [System.Drawing.Color]::FromArgb(55, 65, 81)
    $btnOk.ForeColor = [System.Drawing.Color]::White
    $btnOk.SetBounds(228, 122, 110, 38)
    $btnOk.Add_Click({ $script:reminderForm.Close() })
    $form.Controls.Add($btnOk)

    $timer = New-Object System.Windows.Forms.Timer
    $timer.Interval = 300000
    $timer.Add_Tick({ $timer.Stop(); $script:reminderForm.Close() })

    $script:target = $target
    $script:reminderForm = $form
    $form.Add_Shown({
        $form.Activate()
        $timer.Start()
        try { [System.Media.SystemSounds]::Exclamation.Play() } catch { }
        Write-Log 'popup shown'
    })
    [void]$form.ShowDialog()
    Write-Log 'popup closed'
} catch {
    Write-Log "popup error: $($_.Exception.Message)"
}
exit 0
