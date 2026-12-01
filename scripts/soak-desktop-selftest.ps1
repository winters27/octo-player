# The soak harness's own checks, run by soak-desktop.ps1 -SelfTest after its
# reading checks (it defines Check, Test-Group and every function used here).
# Every display call goes to fakes and every file to a temp folder, so the
# checks never touch the screens. -Only <group> runs one group.

# Minute samples of three 40-minute runs of the still full player
# (minute,GPU committed MB,private MB,outside the JVM MB): a run whose trims
# give two 64 MB blocks back every 5 minutes, the same run with the trims
# off, and the trims-off run measured again with the lyrics' native memory
# traced.
$TrimmedRun = "0.1,227.9,585.2,225.7;1,228,858.6,532.6;2,228,866.3,555.1;3,228,949.6,636.7;4,356,1148.5,832.9;5,356,1162.4,849.8;6,228,996.3,683.1;7,356,1134.8,816.9;8,228,1034.1,719.4;9,356,1176.5,861.6;10,356,1191.1,875.6;11,228,1058.9,741.9;12,356,1185.1,869.4;13,356,1200.3,882.6;14,356,1198.1,881.8;15,356,1194.4,877.2;16,228,1077.3,758.9;17,228,1073.9,755.8;18,228,1074.7,756;19,356,1235.9,915.2;20,356,1215.9,896.7;21,228,1093.3,774;22,228,1093,773;23,228,1104.3,784.2;24,228,1087.6,767.4;25,356,1231.9,911.4;26,228,1107.5,769.7;27,356,1247.9,926;28,356,1261.8,940.4;29,356,1237.8,916.4;30,356,1229,907.4;31,228,1109.5,786.5;32,228,1105.9,782.5;33,228,1101,776.9;34,356,1237.6,913.1;35,356,1263.6,939;36,228,1067.8,743.9;37,228,1126.3,801.2;38,228,1126.3,801.1;39,228,1124.5,798.4"
$HeldRun = "0,228.1,581,213.1;1,228.2,813.1,486.1;2,228.2,855.7,509.2;3,228.2,917.6,607.3;4,356.2,1115.2,803.9;5,356.2,1125.7,815.7;6,356.2,1125.2,815.8;7,356.2,1119.6,805.7;8,356.2,1154.7,842.6;9,357.2,1168,855.8;10,357.2,1187.1,876.5;11,357.2,1179.6,867.8;12,357.2,1178.5,863.6;13,357.2,1193.5,879.8;14,357.2,1185.2,871;15,357.2,1184.3,869.4;16,357.6,1195.9,880;17,357.6,1189,873.3;18,357.6,1195.6,879.4;19,357.6,1224.8,907.3;20,357.6,1214.8,897.4;21,357.6,1214.8,897.3;22,357.6,1218,898.9;23,357.6,1217,899.7;24,357.6,1207.4,890.2;25,357.6,1229.8,911.3;26,357.6,1227.7,908;27,357.6,1258.8,938;28,357.6,1268.3,950;29,357.6,1222.4,903;30,357.6,1223.4,903.9;31,357.6,1253.1,929.7;32,357.6,1240.7,917;33,357.6,1246,922.4;34,357.6,1249,925.3;35,357.6,1267,943.1;36,357.6,1263.4,939.8;37,357.6,1264.4,939.6;38,357.6,1267.5,942.3;39,357.6,1270.9,945.3"
$TracedRun = "0.1,228.1,575.3,200.9;1,228.2,837.6,512;2,228.2,891.1,544.3;3,356.2,1055.5,749.7;4,356.2,1093.7,783.8;5,356.2,1093.8,782.8;6,356.2,1114.2,804.4;7,356.2,1142.9,830.3;8,356.2,1142.5,829.5;9,357.2,1163.9,850.4;10,357.2,1177.2,867.6;11,357.2,1168,857;12,357.2,1167.7,857.7;13,357.2,1179.1,868.5;14,357.2,1175.6,864.8;15,357.2,1178.6,866.9;16,357.6,1154,841.1;17,357.6,1182.5,857.9;18,357.6,1178.6,862.3;19,357.6,1213.6,897.6;20,357.6,1204.5,890.8;21,357.6,1197.2,882.1;22,357.6,1198.4,884.1;23,357.6,1204.5,890.2;24,357.6,1193.8,877.2;25,357.6,1218,901.1;26,357.6,1212.6,895.2;27,357.6,1246,928.7;28,357.6,1254.7,934.4;29,357.6,1235.4,915.5;30,357.6,1222.3,901.1;31,357.6,1225.5,905.9;32,357.6,1221.6,903.8;33,357.6,1222.4,904.2;34,357.6,1230.6,912.1;35,357.6,1219.4,900.6;36,357.6,1223,903.8;37,357.6,1239.3,916.6;38,357.6,1248.5,925.6;39,357.6,1245.7,922.9"
# The first two runs' GPU dedicated MB every 5 s as level x samples, up to the
# app's closing.
$TrimmedLevels = "162x37,290x23,98x1,162x21,290x11,162x3,290x24,162x15,290x46,162x35,290x26,162x45,290x16,162x10,290x50,162x42,290x19,162x70"
$HeldLevels = "162x37,290x455"

function ConvertFrom-MinuteRows([string]$Text) {
    @($Text -split ';' | ForEach-Object {
        $v = $_ -split ','
        [pscustomobject]@{ Minute = [double]$v[0]; Note = ""; GpuCommittedMB = [double]$v[1]; PrivateMB = [double]$v[2]; OutsideJvmMB = [double]$v[3] }
    })
}

# Rows as the private floor reads them, from minute samples; each minute
# sample becomes $Per rows a hundredth of a minute apart, so a level the
# graphics card holds for a minute holds for 5 rows in a row, as 5 s samples do.
function ConvertTo-FloorRows($Samples, [int]$Per = 1) {
    @($Samples | ForEach-Object { $s = $_; 0..($Per - 1) | ForEach-Object { [pscustomobject]@{ Minute = $s.Minute + $_ * 0.01; CommittedMB = $s.GpuCommittedMB; PrivateMB = $s.PrivateMB } } })
}

function ConvertFrom-Levels([string]$Text) {
    $rows = @()
    $i = 0
    foreach ($part in $Text -split ',') {
        $level, $count = $part -split 'x'
        for ($n = 0; $n -lt [int]$count; $n++) { $rows += [pscustomobject]@{ Minute = $i * 5 / 60; DedicatedMB = [double]$level }; $i++ }
    }
    $rows
}

$scratch = Join-Path ([IO.Path]::GetTempPath()) "octo-soak-selftest-$PID"
if (Test-Path $scratch) { Remove-Item -Recurse -Force $scratch }
New-Item -ItemType Directory -Force $scratch | Out-Null
try {

if (Test-Group "cycles") {
    $state = New-CycleState @{ tray = 60; resize = 40 } 120
    $steps = @()
    for ($t = 120; $t -le 300; $t++) { foreach ($s in @(Step-Cycles $state $t)) { $steps += [pscustomobject]@{ At = $t; Name = $s.Name; Away = $s.Away } } }
    $tray = @($steps | Where-Object { $_.Name -eq "tray" })
    $resize = @($steps | Where-Object { $_.Name -eq "resize" })
    Check "the tray cycle steps every half period on its own beside resize" ((($tray | ForEach-Object { $_.At }) -join ',') -eq '120,150,180,210,240,270,300')
    Check "the resize cycle steps every period on its own beside tray" ((($resize | ForEach-Object { $_.At }) -join ',') -eq '120,160,200,240,280')
    Check "each cycle is away every other step, from shown" ((($tray | ForEach-Object { $_.Away }) -join ',') -eq 'False,True,False,True,False,True,False' -and (($resize | ForEach-Object { $_.Away }) -join ',') -eq 'False,True,False,True,False')
    $state = New-CycleState @{ sleep = 300; reset = 300 } 120
    $steps = @()
    for ($t = 120; $t -le 720; $t++) { foreach ($s in @(Step-Cycles $state $t)) { $steps += "$t $($s.Name)" } }
    Check "a display sleep steps every half period, a driver restart every period" (($steps -join ',') -eq '120 sleep,120 reset,270 sleep,420 sleep,420 reset,570 sleep,720 sleep,720 reset')
}

if (Test-Group "modes") {
    $mode = { param($w, $h, $b, $hz) [pscustomobject]@{ Width = $w; Height = $h; Bits = $b; Hz = $hz } }
    $now = & $mode 2560 1440 32 144
    $list = @((& $mode 2560 1440 32 144), (& $mode 2560 1440 32 120), (& $mode 2560 1440 32 60), (& $mode 2560 1440 32 60), (& $mode 1920 1080 32 144), (& $mode 1280 720 32 60))
    Check "the other mode is the same size at the next lower rate" ((Format-Mode (Select-OtherMode $now $list)) -eq "2560x1440x32@120")
    $list = @((& $mode 2560 1440 32 144), (& $mode 1920 1080 32 60), (& $mode 1920 1080 32 144), (& $mode 1600 900 32 60), (& $mode 1920 1080 16 144))
    Check "with one rate at its size, the other mode is the largest smaller size at its highest rate" ((Format-Mode (Select-OtherMode $now $list)) -eq "1920x1080x32@144")
    $low = & $mode 2560 1440 32 60
    $list = @((& $mode 2560 1440 32 60), (& $mode 2560 1440 32 165), (& $mode 2560 1440 32 144))
    Check "at the lowest rate, the other mode is the next rate up" ((Format-Mode (Select-OtherMode $low $list)) -eq "2560x1440x32@144")
    Check "a screen with one mode has no other" ($null -eq (Select-OtherMode $now @((& $mode 2560 1440 32 144))))
    Check "the mode cycle runs with the window on the primary screen" ($null -eq (Test-ModeScreen "\\.\DISPLAY1" "\\.\DISPLAY1"))
    Check "the mode cycle refuses with the window off the primary screen" ("$(Test-ModeScreen '\\.\DISPLAY2' '\\.\DISPLAY1')" -match "primary screen's mode \(\\\\\.\\DISPLAY1\).*window is on \\\\\.\\DISPLAY2")
}

if (Test-Group "options") {
    $none = @{ DisplaySleepEvery = 0; DisplayModeEvery = 0; ScreenHopEvery = 0; DriverResetEvery = 0 }
    foreach ($name in "DisplaySleepEvery", "DisplayModeEvery", "ScreenHopEvery", "DriverResetEvery") {
        $periods = $none.Clone(); $periods[$name] = 300
        Check "-$name without -DisplayOk refuses" ("$(Test-DisplayOptions $periods $false 2)" -match 'add -DisplayOk')
        Check "-$name with -DisplayOk runs" ($null -eq (Test-DisplayOptions $periods $true 2))
    }
    $periods = $none.Clone(); $periods.DisplaySleepEvery = 300; $periods.DriverResetEvery = 300
    Check "two display options in one run refuse" ("$(Test-DisplayOptions $periods $true 2)" -match '^one display option per run')
    $periods = $none.Clone(); $periods.DisplaySleepEvery = 119
    Check "a display sleep under 120 s refuses" ("$(Test-DisplayOptions $periods $true 2)" -match 'at least 120 seconds')
    $periods.DisplaySleepEvery = 120
    Check "a display sleep of 120 s runs" ($null -eq (Test-DisplayOptions $periods $true 2))
    $periods = $none.Clone(); $periods.DisplayModeEvery = 60
    Check "a mode cycle under 120 s refuses" ("$(Test-DisplayOptions $periods $true 2)" -match 'at least 120 seconds')
    $periods = $none.Clone(); $periods.ScreenHopEvery = 300
    Check "a screen hop with one screen refuses" ("$(Test-DisplayOptions $periods $true 1)" -match 'two screens')
    $periods = $none.Clone(); $periods.DriverResetEvery = 30
    Check "a driver restart has no shortest period" ($null -eq (Test-DisplayOptions $periods $true 1))
    Check "no display option is no display run" ($null -eq (Test-DisplayOptions $none $false 1))
}

if (Test-Group "lock") {
    $folder = Join-Path $scratch "lock"
    New-Item -ItemType Directory -Force $folder | Out-Null
    $write = { param($label, $id, $start, $display) [IO.File]::WriteAllText((Join-Path $folder "octo-soak-$label.running"), (([pscustomobject]@{ label = $label; pid = $id; start = $start; display = $display }) | ConvertTo-Json)) }
    $lookup = { param([int]$Id) switch ($Id) { 222 { "600" } 333 { "700" } 444 { "800" } default { $null } } }
    & $write "gone" 111 "100" $false
    & $write "reused" 222 "500" $false
    & $write "other" 333 "700" $false
    & $write "own" $PID "1" $false
    $refused = Test-RunLock $folder "mine" $true $lookup
    Check "a display run refuses beside a running soak" ("$refused" -match 'a display soak runs alone, and soak other is running')
    Check "a running file whose process is gone is removed" (-not (Test-Path (Join-Path $folder "octo-soak-gone.running")))
    Check "a running file whose id now names a process started at another time is removed" (-not (Test-Path (Join-Path $folder "octo-soak-reused.running")))
    Check "this PowerShell's own leftover running file is removed" (-not (Test-Path (Join-Path $folder "octo-soak-own.running")))
    Check "a running soak's file stays" (Test-Path (Join-Path $folder "octo-soak-other.running"))
    Check "a soak runs beside another soak" ($null -eq (Test-RunLock $folder "mine" $false $lookup))
    Check "a soak with the same label as a running one refuses" ("$(Test-RunLock $folder 'other' $false $lookup)" -match 'already running')
    & $write "screens" 444 "800" $true
    Check "a soak refuses beside a display run" ("$(Test-RunLock $folder 'mine' $false $lookup)" -match 'display soak screens is running')
    Remove-Item -Force (Join-Path $folder "octo-soak-*.running")
    & $write "elevated" 555 "900" $true
    $unreadable = { param([int]$Id) if ($Id -eq 555) { "unreadable" } else { $null } }
    Check "a running soak whose start time cannot be read still counts as running" ("$(Test-RunLock $folder 'mine' $false $unreadable)" -match 'display soak elevated is running' -and (Test-Path (Join-Path $folder "octo-soak-elevated.running")))
    Remove-Item -Force (Join-Path $folder "octo-soak-*.running")
    Check "a display run starts when nothing else runs" ($null -eq (Test-RunLock $folder "mine" $true $lookup))
    $file = Enter-RunLock $folder "mine" $true
    $saved = Get-Content -Raw $file | ConvertFrom-Json
    Check "the running file holds this PowerShell's id and start time" ([int]$saved.pid -eq $PID -and "$($saved.start)" -eq (Get-RunStartText $PID) -and $saved.display -eq $true)
}

if (Test-Group "marker") {
    # A shell inside a packaged app writes %LOCALAPPDATA% into the package's
    # own copy, which the guard (started outside it) cannot see.
    Check "the default marker is in the user's folder, not under %LOCALAPPDATA%" ($Marker -eq (Join-Path $env:USERPROFILE ".octo-soak\display-changed.json") -and -not $Marker.StartsWith($env:LOCALAPPDATA, [StringComparison]::OrdinalIgnoreCase))
    $calls = New-Object System.Collections.ArrayList
    $fakes = @{
        MonitorPower = { param([bool]$On) [void]$calls.Add("power $On"); $true }
        SetMode = { param([string]$Device, $Mode) [void]$calls.Add("mode $Device $(Format-Mode $Mode)"); 0 }
        MoveWindow = { param([IntPtr]$Handle, $Rect) [void]$calls.Add("move $Handle $($Rect.Left),$($Rect.Top),$($Rect.Right),$($Rect.Bottom)"); $true }
    }
    $path = Join-Path $scratch "marker\display-changed.json"
    Save-DisplayMarker $path @{ kind = "mode"; device = "\\.\DISPLAY1"; mode = [pscustomobject]@{ Width = 2560; Height = 1440; Bits = 32; Hz = 144 } }
    $kind = Restore-FromMarker $path $fakes
    Check "a mode marker puts back the exact starting mode" ($kind -eq "mode" -and ($calls -join '|') -eq "mode \\.\DISPLAY1 2560x1440x32@144")
    Check "the marker is removed once put back" (-not (Test-Path $path))
    $calls.Clear()
    Save-DisplayMarker $path @{ kind = "sleep" }
    Check "a sleep marker wakes the monitors" ((Restore-FromMarker $path $fakes) -eq "sleep" -and ($calls -join '|') -eq "power True")
    $calls.Clear()
    Save-DisplayMarker $path @{ kind = "hop"; handle = [long]4242; rect = [pscustomobject]@{ Left = 40; Top = 40; Right = 1480; Bottom = 940 } }
    Check "a hop marker moves the window back to its starting rectangle" ((Restore-FromMarker $path $fakes) -eq "hop" -and ($calls -join '|') -eq "move 4242 40,40,1480,940")
    $calls.Clear()
    Check "no marker puts back nothing" ($null -eq (Restore-FromMarker $path $fakes) -and $calls.Count -eq 0)
}

if (Test-Group "guard") {
    $guard = Join-Path $PSScriptRoot "soak-display-guard.ps1"
    $markerFile = Join-Path $scratch "guard\display-changed.json"
    $done = Join-Path $scratch "guard\restored.txt"
    $fake = Join-Path $scratch "guard\fake-soak.ps1"
    New-Item -ItemType Directory -Force (Split-Path -Parent $markerFile) | Out-Null
    [IO.File]::WriteAllText($fake, "param([switch]`$RestoreDisplays, [string]`$Marker)`r`nif (`$RestoreDisplays) { 'restored' | Set-Content -Path '$done'; Remove-Item -Force `$Marker }`r`n")
    Save-DisplayMarker $markerFile @{ kind = "sleep" }
    $child = Start-Process -FilePath "powershell.exe" -ArgumentList "-NoProfile", "-Command", "Start-Sleep -Seconds 2" -WindowStyle Hidden -PassThru
    $childStart = "$($child.StartTime.ToUniversalTime().Ticks)"
    $timer = [Diagnostics.Stopwatch]::StartNew()
    & powershell.exe -NoProfile -ExecutionPolicy Bypass -File $guard -WatchPid $child.Id -WatchStart $childStart -Marker $markerFile -Soak $fake -PollMs 100
    $waited = $timer.Elapsed.TotalSeconds
    Check "the guard waits for the soak to end ($([math]::Round($waited, 1)) s)" ($waited -ge 1)
    Check "the guard puts back what the ended soak left changed" ((Test-Path $done) -and -not (Test-Path $markerFile))
    Remove-Item -Force $done -ErrorAction SilentlyContinue
    $child = Start-Process -FilePath "powershell.exe" -ArgumentList "-NoProfile", "-Command", "exit 0" -WindowStyle Hidden -PassThru
    $child.WaitForExit()
    & powershell.exe -NoProfile -ExecutionPolicy Bypass -File $guard -WatchPid $child.Id -Marker $markerFile -Soak $fake -PollMs 100
    Check "with no marker left the guard puts back nothing" (-not (Test-Path $done))
}

if (Test-Group "seen") {
    $t0 = [datetime]::ParseExact("2026-11-27T12:00:00", "yyyy-MM-dd'T'HH:mm:ss", [Globalization.CultureInfo]::InvariantCulture)
    $at = { param([double]$s) $t0.AddSeconds($s).ToString("yyyy-MM-dd'T'HH:mm:ss", [Globalization.CultureInfo]::InvariantCulture) }
    $display = @(); $memory = @()
    for ($n = 0; $n -lt 8; $n++) {
        $what = if ($n % 2) { "on" } else { "off" }
        $display += "$(& $at ($n * 150)) sleep $what sent=True"
        if ($n -lt 7) { $memory += "$(& $at ($n * 150 + 3)) event display $what" }
    }
    $memory += "$(& $at (7 * 150 + 11)) event display on"
    $seen = Measure-DisplaySeen $display $memory $false
    Check "8 sleep steps with 7 lines in time read steps=8 seen=7" ($seen.Text -eq "DISPLAY steps=8 seen=7")
    $gateLine = Get-GateVerdict "full" ([pscustomobject]@{ Ok = $true; Text = "private grew 1 MB/h" }) $true $seen $false $null
    Check "an unseen display step fails the gate" (-not $gateLine.Ok -and $gateLine.Text -match '^GATE FAILED full .*7 of 8 display steps seen')
    $withWakes = @()
    foreach ($line in $display) { if ($line -match ' sleep off ') { $withWakes += ($line -replace ' sleep off .*', ' wake sent=True') }; $withWakes += $line }
    Check "wake lines are not steps and change nothing in the count" ((Measure-DisplaySeen $withWakes $memory $false).Text -eq "DISPLAY steps=8 seen=7")
    # Every sleep off is preceded by a wake, so the system reports it even
    # after the display idled off between two steps.
    $order = New-Object System.Collections.ArrayList
    $fakeSeams = @{
        MonitorPower = { param([bool]$On) [void]$order.Add("power $On"); $true }
        SettleDisplay = { [void]$order.Add("settle") }
    }
    $sleepLog = Join-Path $scratch "sleep-step.log"
    Invoke-SleepStep $false $fakeSeams $sleepLog
    Check "a sleep off wakes the display and lets it settle first" (($order -join '|') -eq "power True|settle|power False")
    $logged = @(Get-Content $sleepLog)
    Check "the display log has the wake, then the sleep off" ($logged.Count -eq 2 -and $logged[0] -match '^\S+ wake sent=True$' -and $logged[1] -match '^\S+ sleep off sent=True$')
    # The run wakes the monitors once before the app starts and never asks
    # them to stay on: its order is checked with fakes, and the harness's own
    # source (the Display type, the run's start and every other line) is
    # checked for the call that would hold a display request.
    $order.Clear()
    $starting = @{
        MonitorPower = $fakeSeams.MonitorPower
        SettleDisplay = $fakeSeams.SettleDisplay
        WatchInput = { param([bool]$On) }
    }
    Start-DisplaySleepRun $starting
    Check "a display sleep run wakes the monitors and then settles" (($order -join '|') -eq "power True|settle")
    $harness = Get-Content -Raw (Join-Path $PSScriptRoot "soak-desktop.ps1")
    $runStart = (Get-Command Start-DisplaySleepRun).ScriptBlock.ToString()
    Check "the harness holds no display request: no SetThreadExecutionState in its source or the run's start" ($harness -notmatch 'SetThreadExecutionState|ES_DISPLAY_REQUIRED' -and $runStart -notmatch 'KeepAwake|ExecutionState')
    # Outside input: a sleep on the app saw before its step is seen, and
    # counted early, only when input the harness did not send stands just
    # before it.
    $offOn = { param($onAt, $stepAt, $inputAt)
        $lines = @("$(& $at 0) sleep off sent=True")
        if ($null -ne $inputAt) { $lines += "$(& $at $inputAt) input outside at=02:48:55 cursor=281,149" }
        $lines += "$(& $at $stepAt) sleep on sent=True"
        $mem = @("$(& $at 0) event display off", "$(& $at $onAt) event display on")
        Measure-DisplaySeen $lines $mem $false
    }
    Check "an early on with outside input 1 s before it is seen and counted early" ((& $offOn 137 145 136).Text -eq "DISPLAY steps=2 seen=2 early=1")
    Check "an early on with no outside input is not seen" ((& $offOn 137 145 $null).Text -eq "DISPLAY steps=2 seen=1")
    Check "an early on with outside input 10 s before it is not seen" ((& $offOn 137 145 127).Text -eq "DISPLAY steps=2 seen=1")
    Check "an on in time is seen and not early" ((& $offOn 145 145 $null).Text -eq "DISPLAY steps=2 seen=2")
    Check "an outside input line is not a step" ((& $offOn 145 145 100).Steps -eq 2)
    $sends = @($t0.AddSeconds(100))
    $last = $null
    $ticks = { param([double]$s) "$($t0.AddSeconds($s).Ticks)|10,20" }
    $kept = @(Select-OutsideInput @((& $ticks 99.2), (& $ticks 101.4), (& $ticks 103), (& $ticks 103.6), (& $ticks 110)) $sends ([ref]$last))
    Check "input near the harness's own sends is not outside input, and a burst counts once a second" ($kept.Count -eq 2 -and $kept[0].At -eq $t0.AddSeconds(103) -and $kept[1].At -eq $t0.AddSeconds(110))
    # The reset keys are input the harness sends: the input they make is not outside input.
    $script:OwnSends.Clear()
    $resetSeams = @{ SendResetKeys = { 8 } }
    $resetSent = Send-ResetKeys $resetSeams
    $resetInput = "$((Get-Date).Ticks)|10,20"
    $lastReset = $null
    $seenOutside = @(Select-OutsideInput @($resetInput) $script:OwnSends ([ref]$lastReset))
    Check "the reset keys are sent through the seam and noted as the harness's own ($resetSent sent)" ($resetSent -eq 8 -and $script:OwnSends.Count -eq 1)
    Check "input the reset keys make does not log as outside input" ($seenOutside.Count -eq 0)
    $script:OwnSends.Clear()
    $order.Clear()
    Invoke-SleepStep $true $fakeSeams $sleepLog
    Check "a sleep on only wakes the display" (($order -join '|') -eq "power True" -and @(Get-Content $sleepLog)[2] -match '^\S+ sleep on sent=True$')
    $display = @("$(& $at 0) mode set 2560x1440x32@59 rc=0", "$(& $at 150) mode back 2560x1440x32@144 rc=0")
    $memory = @("$(& $at 1) event display mode 2560x1440x32@59", "$(& $at 151) event display mode 2560x1440x32@144")
    Check "mode steps are seen by their own rate's lines" ((Measure-DisplaySeen $display $memory $false).Text -eq "DISPLAY steps=2 seen=2")
    $memory = @("$(& $at 1) event display mode 2560x1440x32@144", "$(& $at 151) event display mode 2560x1440x32@144")
    Check "a mode line with another rate does not see a step" ((Measure-DisplaySeen $display $memory $false).Text -eq "DISPLAY steps=2 seen=1")
    $display = @("$(& $at 0) hop to 1 ok=True", "$(& $at 150) hop back ok=True")
    $memory = @("$(& $at 2) event screen main 1080x1920 scale=1.0", "$(& $at 152) event screen main 2560x1440 scale=1.5")
    Check "screen hops are seen by the app's screen lines" ((Measure-DisplaySeen $display $memory $false).Text -eq "DISPLAY steps=2 seen=2")
    $reset = { param($alive, $answered, $sent = 8) @("$(& $at 0) reset keys sent=$sent", "$(& $at 5) reset seen alive=$alive answered=$answered") }
    Check "a driver restart whose keys did not all go in is not seen" ((Measure-DisplaySeen (& $reset 1 1 0) @() $false).Text -eq "DISPLAY steps=1 seen=0")
    Check "a driver restart is seen when the app lives and answers and left no crash file" ((Measure-DisplaySeen (& $reset 1 1) @() $false).Text -eq "DISPLAY steps=1 seen=1")
    Check "a driver restart with a crash file is not seen" ((Measure-DisplaySeen (& $reset 1 1) @() $true).Text -eq "DISPLAY steps=1 seen=0")
    Check "a driver restart whose window did not answer is not seen" ((Measure-DisplaySeen (& $reset 1 0) @() $false).Text -eq "DISPLAY steps=1 seen=0")
    Check "a driver restart the app did not live through is not seen" ((Measure-DisplaySeen (& $reset 0 0) @() $false).Text -eq "DISPLAY steps=1 seen=0")
}

if (Test-Group "gates") {
    $trimmed = ConvertFrom-MinuteRows $TrimmedRun
    $held = ConvertFrom-MinuteRows $HeldRun
    Check "a run that takes its blocks at minute 3 and holds them passes the GPU floor" ((Test-StillGpuGate $held).Ok)
    Check "a run whose trims make a square wave passes the GPU floor" ((Test-StillGpuGate $trimmed).Ok)
    $climb = @(0..39 | ForEach-Object { [pscustomobject]@{ Minute = [double]$_; Note = ""; GpuCommittedMB = $(if ($_ -lt 20) { 228 } else { 292 }) } })
    Check "a GPU committed floor that climbs 64 MB after minute 15 fails" (-not (Test-StillGpuGate $climb).Ok)
    $a = Test-PrivateFloor (ConvertTo-FloorRows $trimmed 5) 10
    $b = Test-PrivateFloor (ConvertTo-FloorRows $held 5) 10
    Check "the trimmed run's private floor keeps its low samples ($($a.Kept) at floor $($a.Floor), $($a.Slope) MB/h)" ($a.Ok -and $a.Kept -eq 75 -and $a.Floor -eq 228 -and $a.Slope -eq 97.2)
    Check "the held run's private floor keeps all samples ($($b.Kept) at floor $($b.Floor), $($b.Slope) MB/h)" ($b.Ok -and $b.Kept -eq 125 -and $b.Floor -eq 357.2 -and $b.Slope -eq 197.9)
    $native = [pscustomobject]@{ Ok = $true; Rise = 10; Text = "" }
    $run = { param($private) [pscustomobject]@{ Steps = $null; Private = $private; Native = $native } }
    $line = { param($verdict) @($verdict.Lines | Where-Object { $_ -like "PRIVATE *" })[0] }
    Check "held before, trimmed after: PRIVATE passes" ((& $line (Get-CompareVerdict (& $run $b) (& $run $a))) -eq "PRIVATE before=197.9 after=97.2 MB/h (GPU committed floors 357.2 and 228 MB) PASS")
    Check "trimmed before, held after: PRIVATE fails" ((& $line (Get-CompareVerdict (& $run $a) (& $run $b))) -eq "PRIVATE before=97.2 after=197.9 MB/h (GPU committed floors 228 and 357.2 MB) FAIL")
    $fast = { param([double]$perHour, [int]$count = 300) @(0..($count - 1) | ForEach-Object { $m = 15 + $_ * 5 / 60; [pscustomobject]@{ Minute = $m; CommittedMB = 228; PrivateMB = 1000 + $m * $perHour / 60 } }) }
    $base = Test-PrivateFloor (& $fast 100)
    Check "an after-run 40 MB/h over its before fails" (-not (Get-CompareVerdict (& $run $base) (& $run (Test-PrivateFloor (& $fast 140)))).Ok)
    Check "an after-run 20 MB/h over its before passes" ((& $line (Get-CompareVerdict (& $run $base) (& $run (Test-PrivateFloor (& $fast 120))))) -match 'PASS$')
    $few = Test-PrivateFloor (& $fast 100 50)
    Check "fewer than 60 kept 5 s samples is too few and fails" (-not $few.Ok -and $few.Text -match '^too few' -and (& $line (Get-CompareVerdict (& $run $base) (& $run $few))) -match '^PRIVATE FAIL')
    # The final image's shape: the graphics card held 272 MB, with 3 samples at 208 in the middle of a trim, then 400.
    $dip = @(0..399 | ForEach-Object { $m = 15 + $_ * 5 / 60; $c = if ($_ -ge 300) { 400 } elseif ($_ -ge 200 -and $_ -le 202) { 208 } else { 272 }; [pscustomobject]@{ Minute = $m; CommittedMB = $c; PrivateMB = 1000 + $m * 2 } })
    $held5 = Test-PrivateFloor $dip
    Check "a 3-sample dip in GPU committed does not set the PRIVATE floor (floor $($held5.Floor), $($held5.Kept) kept)" ($held5.Ok -and $held5.Floor -eq 272 -and $held5.Kept -eq 300)
    Check "the compare prints the floor it used" ((& $line (Get-CompareVerdict (& $run $held5) (& $run $held5))) -eq "PRIVATE before=$($held5.Slope) after=$($held5.Slope) MB/h (GPU committed floors 272 and 272 MB) PASS")
    $flooredByDip = ($dip | Where-Object { $_.CommittedMB -le 208 + 32 }).Count
    Check "the single-lowest sample would have left $flooredByDip samples, under the 60 needed" ($flooredByDip -eq 3)
}

if (Test-Group "steps") {
    $trimmed = Test-StepCount (ConvertFrom-Levels $TrimmedLevels)
    $held = Test-StepCount (ConvertFrom-Levels $HeldLevels)
    Check "the trimmed run steps 9 up and 8 down" ($trimmed.Up -eq 9 -and $trimmed.Down -eq 8)
    Check "the held run steps once" ($held.Up -eq 1 -and $held.Down -eq 0)
    Check "rises under 64 MB are not steps" ((Test-StepCount (ConvertFrom-Levels "162x10,222x10,280x10")).Up -eq 0)
    $folder = Join-Path $scratch "steps"
    New-Item -ItemType Directory -Force $folder | Out-Null
    $rows = @(ConvertFrom-Levels "$TrimmedLevels,0x2")
    $start = 1795811222551
    $closing = $start + ($rows.Count - 2) * 5000 - 1000
    "pid 1", "clock $start", "closing $closing" | Set-Content -Path (Join-Path $folder "pid.txt")
    @("EpochMs,DedicatedMB,CommittedMB,PrivateMB") + @(for ($i = 0; $i -lt $rows.Count; $i++) { "$($start + $i * 5000),$($rows[$i].DedicatedMB),228,1000" }) | Set-Content -Path (Join-Path $folder "gpu5s.csv")
    $read = Test-StepCount (Get-FastRows $folder)
    Check "the app's closing samples are not counted" ($read.Up -eq 9 -and $read.Down -eq 8)
    $nativeBefore = [pscustomobject]@{ Ok = $true; Rise = 100; Text = "" }
    $nativeAfter = [pscustomobject]@{ Ok = $true; Rise = 10; Text = "" }
    $private = [pscustomobject]@{ Ok = $true; Slope = 50; Text = "" }
    $committed = [pscustomobject]@{ Ok = $true; Rise = 0; Free = 90; Text = "" }
    $one = Get-CompareVerdict ([pscustomobject]@{ Steps = $trimmed; Private = $private; Native = $nativeBefore; Committed = $committed }) ([pscustomobject]@{ Steps = $held; Private = $private; Native = $nativeAfter; Committed = $committed })
    $two = Get-CompareVerdict ([pscustomobject]@{ Steps = $held; Private = $private; Native = $nativeBefore; Committed = $committed }) ([pscustomobject]@{ Steps = $trimmed; Private = $private; Native = $nativeAfter; Committed = $committed })
    Check "STEPS before=9 after=1 is printed" ($one.Lines[0] -like "STEPS before=9 after=1 *")
    Check "the step counts never change the verdict" ($one.Ok -eq $two.Ok -and $one.Ok)
}

if (Test-Group "native") {
    # The memory lines' cheap= field, as the app writes it.
    $text = Get-CheapRows @(
        "2026-11-30T10:01:00 min=1 private=800 window=shown playing=yes wash=0/0/0 eventsDropped=0 cheap=78.1/193.4",
        "2026-11-30T10:02:00 min=2 private=800 window=shown playing=yes wash=0/0/0 eventsDropped=0 cheap=?",
        "2026-11-30T10:03:00 min=3 private=800 window=shown playing=yes wash=0/0/0 eventsDropped=0 cheap=79.0/195.2",
        "2026-11-30T10:03:00 event display off",
        "2026-11-30T10:04:00 min=4 private=800 window=shown playing=yes"
    )
    Check "only lines with a cheap= value make rows, minute and both values read" (@($text).Count -eq 2 -and $text[1].Minute -eq 3 -and $text[1].Allocated -eq 79.0 -and $text[1].Committed -eq 195.2)
    $rows = { param($allocated, $committed, [int]$count = 40) @(0..($count - 1) | ForEach-Object { [pscustomobject]@{ Minute = [double]$_; Allocated = [double](& $allocated $_); Committed = [double](& $committed $_) } }) }
    $run = { param($nativeRise, $committedRise) [pscustomobject]@{ Steps = $null; Private = [pscustomobject]@{ Ok = $true; Slope = 10; Text = "" }; Native = $nativeRise; Committed = $committedRise } }
    $line = { param($verdict, $name) @($verdict.Lines | Where-Object { $_ -like "$name *" })[0] }
    $flatCommitted = Test-CommittedRise (& $rows { param($m) 80 } { param($m) 172 })
    # Allocated flat (it dips and spikes between collections) while committed climbs 35 MB: the NT heap's creep.
    $creepRows = & $rows { param($m) if ($m % 7 -eq 0) { 140 } else { 80 + ($m % 3) } } { param($m) 190 + [math]::Min(35, [math]::Max(0, $m - 15) * 2) }
    $creepNative = Test-NativeRise $creepRows
    $creepCommitted = Test-CommittedRise $creepRows
    Check "allocated flat under spikes reads about 0 ($($creepNative.Rise))" ($creepNative.Ok -and [math]::Abs($creepNative.Rise) -le 2)
    Check "committed climbing 35 MB reads +35 ($($creepCommitted.Rise))" ($creepCommitted.Ok -and $creepCommitted.Rise -eq 35)
    $before = Test-NativeRise (& $rows { param($m) 80 + [math]::Max(0, $m - 15) * 2 } { param($m) 200 })
    $verdict = Get-CompareVerdict (& $run $before $flatCommitted) (& $run $creepNative $flatCommitted)
    Check "a flat allocated run with committed climbing passes NATIVE" ((& $line $verdict "NATIVE") -match 'PASS$')
    Check "committed climbing 35 MB fails COMMITTED and the compare" ((& $line (Get-CompareVerdict (& $run $before $flatCommitted) (& $run $creepNative $creepCommitted)) "COMMITTED") -match 'FAIL$' -and -not (Get-CompareVerdict (& $run $before $flatCommitted) (& $run $creepNative $creepCommitted)).Ok)
    Check "flat committed passes COMMITTED, with the free bytes at the end" ((& $line $verdict "COMMITTED") -eq "COMMITTED after=+0 MB (free at end 92 MB; before=+0 MB, for information) PASS")
    Check "the whole compare passes when all three pass" ($verdict.Ok)
    Check "an allocated rise of +20 fails against a before with values" ((& $line (Get-CompareVerdict (& $run (Test-NativeRise (& $rows { param($m) 80 + [math]::Max(0, $m - 15) * 4 } { param($m) 172 })) $flatCommitted) (& $run (Test-NativeRise (& $rows { param($m) 80 + [math]::Min(20, [math]::Max(0, $m - 15)) } { param($m) 172 })) $flatCommitted)) "NATIVE") -match '^NATIVE before=\+\d+ after=\+20 MB FAIL$')
    $noValues = Test-NativeRise @()
    Check "a before with no values is not ok and counts none" (-not $noValues.Ok -and $noValues.Count -eq 0)
    $passing = Get-CompareVerdict (& $run $noValues $flatCommitted) (& $run (Test-NativeRise (& $rows { param($m) 80 + [math]::Min(12, [math]::Max(0, $m - 15)) } { param($m) 172 })) $flatCommitted)
    Check "a before with no values prints before=? and passes on after <= 16 alone, saying so" ((& $line $passing "NATIVE") -match '^NATIVE before=\? after=\+12 MB PASS .*after <= 16 alone' -and $passing.Ok)
    $failing = Get-CompareVerdict (& $run $noValues $flatCommitted) (& $run (Test-NativeRise (& $rows { param($m) 80 + [math]::Min(20, [math]::Max(0, $m - 15)) } { param($m) 172 })) $flatCommitted)
    Check "a before with no values and an after rise of +20 fails" ((& $line $failing "NATIVE") -match 'before=\? after=\+20 MB FAIL' -and -not $failing.Ok)
    $half = Get-CompareVerdict (& $run (Test-NativeRise (& $rows { param($m) 80 + [math]::Min(20, [math]::Max(0, $m - 15)) } { param($m) 172 })) $flatCommitted) (& $run (Test-NativeRise (& $rows { param($m) 80 + [math]::Min(12, [math]::Max(0, $m - 15)) } { param($m) 172 })) $flatCommitted)
    Check "an after rise of +12 against a before of +20 fails, over half" ((& $line $half "NATIVE") -match 'FAIL$')
    # Half of before applies only when before is itself over 16: two flat runs pass.
    $flatPair = { param($beforeRise, $afterRise)
        $rise = { param($by) Test-NativeRise (& $rows { param($m) if ($m -lt 25) { 80 } else { 80 + $by } }.GetNewClosure() { param($m) 172 }) }
        & $line (Get-CompareVerdict (& $run (& $rise $beforeRise) $flatCommitted) (& $run (& $rise $afterRise) $flatCommitted)) "NATIVE"
    }
    $pair85 = & $flatPair 5 8
    Check "an after rise of +8 against a before of +5 passes ($pair85)" ($pair85 -match '^NATIVE before=\+5 after=\+8 MB PASS$')
    $pairNeg = & $flatPair -2 3
    Check "an after rise of +3 against a before of -2 passes ($pairNeg)" ($pairNeg -match '^NATIVE before=-2 after=\+3 MB PASS$')
    $pairOver = & $flatPair 5 20
    Check "an after rise of +20 against a before of +5 still fails, over 16" ($pairOver -match 'FAIL$')
    $short = Test-NativeRise (& $rows { param($m) 80 } { param($m) 172 } 11)
    Check "fewer than 10 values from minute 15 is too few and fails NATIVE" (-not $short.Ok -and $short.Text -match '^too few' -and (& $line (Get-CompareVerdict (& $run $before $flatCommitted) (& $run $short $flatCommitted)) "NATIVE") -match '^NATIVE FAIL')
    $shortCommitted = Test-CommittedRise (& $rows { param($m) 80 } { param($m) 172 } 24)
    Check "fewer than 10 values from minute 15 is too few and fails COMMITTED" (-not $shortCommitted.Ok -and $shortCommitted.Text -match '^too few' -and (& $line (Get-CompareVerdict (& $run $before $flatCommitted) (& $run $before $shortCommitted)) "COMMITTED") -match '^COMMITTED FAIL')
    $both = Get-CompareVerdict (& $run $before (Test-CommittedRise (& $rows { param($m) 80 } { param($m) 172 + [math]::Max(0, $m - 15) * 3 }))) (& $run $before $flatCommitted)
    Check "a before's committed rise is printed for information and never fails" ((& $line $both "COMMITTED") -match 'before=\+\d+ MB, for information\) PASS$')
    $floor = Test-NativeRise (& $rows { param($m) if ($m -eq 20) { 300 } else { 80 } } { param($m) 172 })
    Check "one spike line leaves the allocated rise unchanged (floors are the lowest of 5)" ($floor.Rise -eq 0)
    # The warm-up (the covers' cache and the lyrics' copies filling) is not judged: both rules start at minute 15.
    $warm = & $rows { param($m) 80 + [math]::Min(60, $m * 8) } { param($m) 172 + [math]::Min(80, $m * 10) }
    Check "a warm-up rise before minute 15 is ignored by NATIVE (rise $((Test-NativeRise $warm).Rise))" ((Test-NativeRise $warm).Ok -and (Test-NativeRise $warm).Rise -eq 0)
    Check "a warm-up rise before minute 15 is ignored by COMMITTED (rise $((Test-CommittedRise $warm).Rise))" ((Test-CommittedRise $warm).Ok -and (Test-CommittedRise $warm).Rise -eq 0)
    $climb = { param($by) Test-CommittedRise (& $rows { param($m) 80 } { param($m) 172 + [math]::Min($by, [math]::Max(0, $m - 15) * 1.5) }.GetNewClosure()) }
    $c30 = & $climb 30
    $c9 = & $climb 9
    $c24 = & $climb 24
    $c25 = & $climb 25
    Check "a committed climb of +30 from minute 15 fails COMMITTED (rise $($c30.Rise))" ($c30.Rise -eq 30 -and (& $line (Get-CompareVerdict (& $run $before $flatCommitted) (& $run $before $c30)) "COMMITTED") -match 'FAIL$')
    Check "a committed climb of +9 passes COMMITTED (rise $($c9.Rise))" ($c9.Rise -eq 9 -and (& $line (Get-CompareVerdict (& $run $before $flatCommitted) (& $run $before $c9)) "COMMITTED") -match 'PASS$')
    Check "the COMMITTED limit is 24: +24 passes and +25 fails" ($c24.Rise -eq 24 -and $c25.Rise -eq 25 -and (& $line (Get-CompareVerdict (& $run $before $flatCommitted) (& $run $before $c24)) "COMMITTED") -match 'PASS$' -and (& $line (Get-CompareVerdict (& $run $before $flatCommitted) (& $run $before $c25)) "COMMITTED") -match 'FAIL$')
}

if (Test-Group "log") {
    Check "the app's log folder is the profile's logs folder" ((Get-AppLogFolder "C:\soak\profile") -eq "C:\soak\profile\logs")
    $profileFolder = Join-Path $scratch "profile"
    $out = Join-Path $scratch "out"
    New-Item -ItemType Directory -Force (Join-Path $profileFolder "logs"), $out | Out-Null
    Check "a profile with no memory.log is log missing" (-not (Copy-AppLog $profileFolder $out))
    $gateLine = Get-GateVerdict "stillgpu" ([pscustomobject]@{ Ok = $true; Text = "GPU committed floor 228 MB" }) $false $null $false $null
    Check "log missing fails the gate" (-not $gateLine.Ok -and $gateLine.Text -match 'log missing\)$')
    "2026-11-27T12:00:00 min=1 private=800 window=shown playing=yes" | Set-Content -Path (Join-Path $profileFolder "logs\memory.log.1")
    "2026-11-27T12:10:00 min=11 private=900 window=shown playing=yes" | Set-Content -Path (Join-Path $profileFolder "logs\memory.log")
    Check "the app's log and the one before it are copied" ((Copy-AppLog $profileFolder $out) -and (Test-Path (Join-Path $out "memory.log.1")))
    Check "the copied lines read oldest first" ((@(Read-AppLogLines $out) | ForEach-Object { ($_ -split ' ')[1] }) -join ',' -eq 'min=1,min=11')
}

if (Test-Group "wash") {
    $lines = @(
        "2026-11-27T12:01:00 min=1 private=800 trims=0 window=shown playing=yes wash=0/0/0",
        "2026-11-27T12:21:00 min=21 private=900 trims=4 window=shown playing=yes wash=1/180/1",
        "2026-11-27T12:31:00 min=31 private=910 trims=6 window=shown playing=yes wash=3/190/1",
        "2026-11-27T12:31:00 event display off"
    )
    $fields = Get-MemoryLineFields $lines
    Check "the memory lines' minute, wash and trims are read" ($fields.Count -eq 3 -and $fields[1].Wash -eq "1/180/1" -and $fields[2].Trims -eq 6)
    Check "kept draws with live at most made + 2 from minute 15 is engaged" ((Test-WashEngaged $fields).Ok)
    $fields[2].Wash = "4/190/1"
    Check "live draws over made + 2 is not engaged" (-not (Test-WashEngaged $fields).Ok)
    $fields[2].Wash = "?"
    Check "an unread count on a line is not engaged" (-not (Test-WashEngaged $fields).Ok)
    Check "lines without the field say so" ((Test-WashEngaged (Get-MemoryLineFields @("2026-11-27T12:21:00 min=21 private=900 trims=4 window=shown playing=yes"))).Text -match 'no field')
    $gateLine = Get-GateVerdict "stillgpu" ([pscustomobject]@{ Ok = $true; Text = "floor" }) $true $null $true ([pscustomobject]@{ Ok = $false })
    Check "-ExpectWash fails the gate when the wash did not keep" (-not $gateLine.Ok)
}

if (Test-Group "gc") {
    $gcLines = @(
        "[2026-11-27T12:27:30.709-0800][32.467s] GC(49) Pause Full (System.gc())",
        "[2026-11-27T12:27:30.744-0800][32.501s] GC(49) Pause Full (System.gc()) 76M->60M(95M) 34.646ms",
        "[2026-11-27T12:28:00.744-0800][62.502s] GC(57) Pause Full (System.gc())",
        "[2026-11-27T12:28:00.774-0800][62.531s] GC(57) Pause Full (System.gc()) 79M->63M(95M) 29.013ms",
        "[2026-11-27T12:28:30.744-0800][92.502s] GC(60) Pause Young (Concurrent Start) (System.gc())",
        "[2026-11-27T12:28:30.750-0800][92.508s] GC(60) Pause Young (Concurrent Start) (System.gc()) 70M->60M(95M) 3.1ms",
        "[2026-11-27T12:28:31.000-0800][92.700s] GC(61) Pause Young (Normal) (G1 Evacuation Pause) 70M->60M(95M) 3.1ms"
    )
    Check "forced collections are counted once each, by kind" ((Measure-ForcedGcs $gcLines).Text -eq "forced GCs=3 full=2 concurrent=1")
}

} finally {
    Remove-Item -Recurse -Force $scratch -ErrorAction SilentlyContinue
}
