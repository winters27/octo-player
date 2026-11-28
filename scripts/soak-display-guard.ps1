# Puts the screens back after a display soak (scripts/soak-desktop.ps1 with
# -DisplaySleepEvery, -DisplayModeEvery or -ScreenHopEvery) that ended
# without doing it itself, killed or stopped before its own finally ran. The
# soak starts it hidden: it waits for the soak's PowerShell to end, then, if
# the soak's display marker is still there, runs the soak script with
# -RestoreDisplays on it, which wakes the monitors, puts the screen's mode
# back or moves the window back, and removes the marker.
#
#   powershell -File scripts/soak-display-guard.ps1 -WatchPid <pid> -WatchStart <ticks> -Marker <file>
#
# Options:
#   -WatchPid <id>     the soak's PowerShell
#   -WatchStart <n>    that process's start time (UTC ticks), so a new
#                      process given the same id later is not waited on
#   -Marker <file>     the soak's display marker
#   -Soak <file>       the script to run with -RestoreDisplays (default
#                      soak-desktop.ps1 beside this one)
#   -PollMs <ms>       how often it looks whether the soak still runs
param(
    [Parameter(Mandatory = $true)][int]$WatchPid,
    [string]$WatchStart = "",
    [Parameter(Mandatory = $true)][string]$Marker,
    [string]$Soak = "",
    [int]$PollMs = 1000
)
$ErrorActionPreference = "Stop"
if (-not $Soak) { $Soak = Join-Path $PSScriptRoot "soak-desktop.ps1" }

# Whether the watched process still runs: the same id and, when given, the
# same start time (a start time that cannot be read counts as the same).
function Test-Watched {
    $p = Get-Process -Id $WatchPid -ErrorAction SilentlyContinue
    if (-not $p) { return $false }
    if (-not $WatchStart) { return $true }
    try { "$($p.StartTime.ToUniversalTime().Ticks)" -eq $WatchStart } catch { $true }
}

while (Test-Watched) { Start-Sleep -Milliseconds $PollMs }
if (Test-Path $Marker) {
    & powershell.exe -NoProfile -ExecutionPolicy Bypass -File $Soak -RestoreDisplays -Marker $Marker
}
