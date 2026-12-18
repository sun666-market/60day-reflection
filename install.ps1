# 60 天反思 电脑端安装脚本（Windows）
# 用法：右键 PowerShell 或终端运行
#   powershell -ExecutionPolicy Bypass -File install.ps1
# 可带参数：-PythonExe "python" -Vault "C:/Users/你/Documents/Obsidian Vault" -DailyFile "..." -Workbook "..."
param(
    [string]$PythonExe = "",
    [string]$Vault = "",
    [string]$DailyFile = "",
    [string]$Workbook = "",
    [string]$BackupsDir = ""
)
$ErrorActionPreference = 'Stop'
$Root = $PSScriptRoot
$cfgPath = Join-Path $Root 'config.ini'
$example = Join-Path $Root 'config.example.ini'

function Set-IniValue([string]$path, [string]$section, [string]$key, [string]$value) {
    if (-not (Test-Path $path)) { throw "找不到配置文件：$path" }
    $lines = @(Get-Content -Path $path -Encoding UTF8)
    $secRe = '^\s*\[([^\]]+)\]\s*$'
    $keyRe = '^\s*' + [regex]::Escape($key) + '\s*='
    $cur = $null; $secStart = -1; $secEnd = -1; $keyIdx = -1
    for ($i = 0; $i -lt $lines.Count; $i++) {
        if ($lines[$i] -match $secRe) {
            if ($cur -eq $section -and $secEnd -lt 0) { $secEnd = $i }
            $cur = $Matches[1].Trim()
            if ($cur -eq $section -and $secStart -lt 0) { $secStart = $i }
            continue
        }
        if ($cur -eq $section -and $keyIdx -lt 0 -and $lines[$i] -match $keyRe) { $keyIdx = $i }
    }
    $list = New-Object 'System.Collections.Generic.List[string]'
    foreach ($l in $lines) { [void]$list.Add([string]$l) }
    if ($secStart -lt 0) {
        [void]$list.Add("[$section]")
        [void]$list.Add("$key = $value")
    } elseif ($keyIdx -ge 0) {
        $list[$keyIdx] = "$key = $value"
    } else {
        $pos = if ($secEnd -ge 0) { $secEnd } else { $list.Count }
        $list.Insert($pos, "$key = $value")
    }
    $enc = New-Object System.Text.UTF8Encoding($false)
    [System.IO.File]::WriteAllLines($path, $list.ToArray(), $enc)
}

function Get-IniValue([string]$path, [string]$section, [string]$key) {
    if (-not (Test-Path $path)) { return '' }
    $cur = $null
    foreach ($line in (Get-Content -Path $path -Encoding UTF8)) {
        if ($line -match '^\s*\[([^\]]+)\]\s*$') { $cur = $Matches[1].Trim(); continue }
        if ($cur -eq $section -and $line -match ('^\s*' + [regex]::Escape($key) + '\s*=\s*(.*?)\s*$')) {
            return $Matches[1].Trim()
        }
    }
    return ''
}

function Test-RealPython([string]$exe) {
    try {
        & $exe --version *> $null
        return ($LASTEXITCODE -eq 0)
    } catch { return $false }
}

if (-not (Test-Path $cfgPath)) {
    Copy-Item $example $cfgPath
    Write-Host "已生成 config.ini（来自模板）"
}

$existingPy = Get-IniValue $cfgPath 'pc' 'python_exe'
if ($PythonExe) {
    if (-not (Test-RealPython $PythonExe)) {
        Write-Host "指定的 -PythonExe 无法运行：$PythonExe"
        exit 1
    }
} elseif (-not $existingPy -or $existingPy -eq 'python' -or $existingPy -eq 'python.exe') {
    $py = Get-Command python -ErrorAction SilentlyContinue
    if ($py -and (Test-RealPython $py.Source)) {
        $PythonExe = $py.Source -replace '\\', '/'
    } else {
        Write-Host "未找到可用的 python，请先安装 Python 3.10+，或带 -PythonExe 参数指定路径。"
        exit 1
    }
}

Set-IniValue $cfgPath 'pc' 'root' ($Root -replace '\\', '/')
if ($PythonExe) { Set-IniValue $cfgPath 'pc' 'python_exe' $PythonExe }
if ($Vault) {
    Set-IniValue $cfgPath 'pc' 'obsidian_vault' ($Vault -replace '\\', '/')
    if (-not $DailyFile) { $DailyFile = (Join-Path $Vault '每日主线.md') }
}
if ($DailyFile) { Set-IniValue $cfgPath 'pc' 'daily_file' ($DailyFile -replace '\\', '/') }
if ($Workbook) { Set-IniValue $cfgPath 'pc' 'workbook_path' ($Workbook -replace '\\', '/') }
if ($BackupsDir) { Set-IniValue $cfgPath 'pc' 'backups_dir' ($BackupsDir -replace '\\', '/') }

$title = Get-IniValue $cfgPath 'general' 'title'
if (-not $title) { $title = '60 天反思' }
$reflect = Get-IniValue $cfgPath 'reminders' 'reflect'
if (-not $reflect) { $reflect = '22:20' }

$taskName = '60day-reflection-Reminder'
$ps1 = Join-Path $Root 'pc\remind.ps1'
$action = New-ScheduledTaskAction -Execute 'powershell.exe' -Argument ('-NoProfile -WindowStyle Hidden -ExecutionPolicy Bypass -File "' + $ps1 + '"')
$trigger = New-ScheduledTaskTrigger -Daily -At $reflect
$settings = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -StartWhenAvailable -WakeToRun
try {
    Register-ScheduledTask -TaskName $taskName -Action $action -Trigger $trigger -Settings $settings -Description "$title 每日提醒" -Force | Out-Null
    Write-Host "已注册计划任务：$taskName（每天 $reflect）"
} catch {
    Write-Host "计划任务注册失败（可尝试用管理员 PowerShell 重跑）：$($_.Exception.Message)"
}

Write-Host ""
Write-Host "电脑端安装完成。请检查 config.ini 里 [pc] 的路径是否填对。"
Write-Host "下一步：配置手机/平板免密 SSH 到本机，详见 docs/SETUP-SSH.md。"
Write-Host "在手机/平板上把 config.ini 的 [ssh] hosts 改成你 ~/.ssh/config 里的主机别名。"
