<#
.SYNOPSIS
    Installs JARVIS as a normal Windows desktop app (no console window).

.DESCRIPTION
    Publishes the JARVIS desktop chat app to %LOCALAPPDATA%\Programs\JARVIS and
    creates Start Menu and Desktop shortcuts. After this, open JARVIS like any
    other app: from the Start Menu, the Desktop icon, or the system tray.

    Run it again after pulling new changes to update the installed app.
    Provider settings (JARVIS_AI_PROVIDER, OLLAMA_MODEL, API keys) are read from
    your Windows user environment variables, as saved by Setup-JarvisDesktop.ps1.

.EXAMPLE
    Set-ExecutionPolicy -Scope Process Bypass
    .\scripts\Install-JarvisApp.ps1

.EXAMPLE
    .\scripts\Install-JarvisApp.ps1 -StartWithWindows -NoDesktopShortcut
#>
[CmdletBinding()]
param(
    [string]$InstallDirectory = (Join-Path $env:LOCALAPPDATA "Programs\JARVIS"),
    [switch]$StartWithWindows,
    [switch]$NoDesktopShortcut,
    [switch]$NoLaunch
)

$ErrorActionPreference = "Stop"
$repoRoot = Split-Path -Parent $PSScriptRoot
$desktopProject = Join-Path $repoRoot "src\Council.Desktop\Council.Desktop.csproj"

if (-not (Get-Command dotnet -ErrorAction SilentlyContinue)) {
    throw ".NET 8 SDK was not found. Install the .NET 8 SDK, reopen PowerShell, and run this script again."
}
if (-not (Test-Path $desktopProject)) {
    throw "Desktop project not found: $desktopProject"
}

# Close a running copy so its files can be replaced.
$running = Get-Process -Name "Council.Desktop" -ErrorAction SilentlyContinue |
    Where-Object { $_.Path -and $_.Path.StartsWith($InstallDirectory, [StringComparison]::OrdinalIgnoreCase) }
if ($running) {
    Write-Host "Closing the running JARVIS app so it can be updated..." -ForegroundColor Yellow
    $running | ForEach-Object { $_.CloseMainWindow() | Out-Null }
    Start-Sleep -Seconds 2
    $running | Where-Object { -not $_.HasExited } | Stop-Process -Force
}

Write-Host "Publishing JARVIS to $InstallDirectory ..." -ForegroundColor Cyan
dotnet publish $desktopProject `
    --configuration Release `
    --runtime win-x64 `
    --self-contained false `
    --output $InstallDirectory
if ($LASTEXITCODE -ne 0) { throw "dotnet publish failed. See the errors above." }

$exe = Join-Path $InstallDirectory "Council.Desktop.exe"
if (-not (Test-Path $exe)) { throw "Published executable not found: $exe" }

# JARVIS uses the working directory as its default workspace unless JARVIS_WORKSPACE_ROOT is set.
$workingDirectory = if ([string]::IsNullOrWhiteSpace($env:JARVIS_WORKSPACE_ROOT)) { $repoRoot } else { $env:JARVIS_WORKSPACE_ROOT }

$shell = New-Object -ComObject WScript.Shell
function New-JarvisShortcut([string]$path, [string]$arguments = "") {
    $shortcut = $shell.CreateShortcut($path)
    $shortcut.TargetPath = $exe
    $shortcut.Arguments = $arguments
    $shortcut.WorkingDirectory = $workingDirectory
    $shortcut.IconLocation = "$exe,0"
    $shortcut.Description = "JARVIS personal AI assistant"
    $shortcut.Save()
    Write-Host "  Shortcut: $path" -ForegroundColor DarkGray
}

$startMenu = Join-Path ([Environment]::GetFolderPath("Programs")) "JARVIS.lnk"
New-JarvisShortcut $startMenu

if (-not $NoDesktopShortcut) {
    New-JarvisShortcut (Join-Path ([Environment]::GetFolderPath("Desktop")) "JARVIS.lnk")
}

$startupShortcut = Join-Path ([Environment]::GetFolderPath("Startup")) "JARVIS.lnk"
if ($StartWithWindows) {
    New-JarvisShortcut $startupShortcut
}
elseif (Test-Path $startupShortcut) {
    Remove-Item $startupShortcut
    Write-Host "  Removed start-with-Windows shortcut (run with -StartWithWindows to keep it)." -ForegroundColor DarkGray
}

Write-Host ""
Write-Host "JARVIS is installed. Open it from the Start Menu or the Desktop icon." -ForegroundColor Green
Write-Host "Closing the window keeps JARVIS in the system tray; right-click the tray icon and choose Exit JARVIS to quit." -ForegroundColor Green

if (-not $NoLaunch) {
    Start-Process -FilePath $exe -WorkingDirectory $workingDirectory
}
