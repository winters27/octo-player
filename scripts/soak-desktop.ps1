# Plays the packaged desktop app by itself for a long while and watches its
# memory: the app runs from an app image with a test profile of its own (as
# measure-desktop.ps1 makes it, signed in to the server of the Octo in use),
# the soak plan of desktop/.../system/Soak.kt playing silently with the full
# player open, and every minute this samples the app process from outside:
# private bytes (Task Manager's Commit size), working set, threads, handles,
# the octo-video threads, the graphics card's memory for the process, the
# Java heap (jcmd GC.heap_info) and the JVM's own native memory (jcmd
# VM.native_memory summary, with Native Memory Tracking on). What the JVM
# does not track (private bytes less the JVM's committed total) is Skia, the
# Rust engine, Media Foundation and the graphics driver. At the end it runs
# a full collection (jcmd GC.run) twice and samples again, for how much of
# the growth was only waiting for a collection.
#
#   powershell -File scripts/soak-desktop.ps1 -Label baseline -Minutes 120
#   powershell -File scripts/soak-desktop.ps1 -Label art-off -Art off -Minutes 45
#   powershell -File scripts/soak-desktop.ps1 -Label radio -Source radio -Lyrics off
#   powershell -File scripts/soak-desktop.ps1 -SelfTest
#
# Options:
#   -App <folder>     the app image (default: the one :desktop:createDistributable made)
#   -Label <name>     names the run; results go to desktop\build\soak\<label>
#   -Minutes <n>      how long it plays (default 120)
#   -Art <key>        Animated art: full_screen (default), square or off
#   -Wash <on|off>    the pages' background: immersive (on) or the glow (off)
#   -WashMotion <on|off> the full player's wash moving (on) or held still
#   -Lyrics <on|off>  the lyrics beside the cover in the full player
#   -Full <on|off>    the full player open (on), or Home with the player bar
#   -Source <name>    library (default) or radio
#   -Minimized        minimizes the window once it is up
#   -MinimizeAfter <m> minimizes it that many minutes in
#   -TrayAfter <m>    closes the window to the tray that many minutes in
#   -CycleTray <s>    from minute 2, closes the window to the tray and brings
#                     it back (a second start) every that many seconds
#   -CycleMinimize <s> from minute 2, minimizes and restores it every that
#                     many seconds
#   -MiniPlayer       opens the mini player beside the window
#   -AmbientGlow <on|off> the song's colours behind the pages and the mini player
#   -Discord          leaves the Discord status on (it shows the soak's songs)
#   -PauseAfter <m>   pauses the music that many minutes in, for good
#   -CacheAfter <m:MB> sets the window's GPU cache limit that many minutes in
#   -Advance <s>      seconds per song (default 45; 0 lets each play out)
#   -Output <name>    plays to the first output whose name holds this
#   -MiniOnly         hands over to the mini player once playing (the window
#                     goes away, as the mini player button does)
#   -PurgeEvery <s>   empties every window's GPU cache every that many seconds
#                     (each renderer on its own thread, Direct3D under skiko's
#                     draw lock)
#   -ToggleMiniEvery <s> hands over to the mini player and back every that many
#                     seconds (0, never)
#   -SwitchOutputs <s> moves the music to the next output (Octo's own
#                     choice, not Windows') every that many seconds
#   -CycleResize <s>  from minute 2, switches the window between two sizes
#                     every that many seconds
#   -Every <s>        seconds between samples (default 60)
#   -Queue <file>     the songs every library run plays (default
#                     desktop\build\soak\queue.txt, written by the first run)
#   -Jvm <options>    more JVM options for this run (space between them;
#                     start the value with a space, ' -Xmx2g', or powershell
#                     -File reads a value starting with - as a parameter name)
#   -Jdk <folder>     a full JDK for jcmd (default JAVA_HOME)
#   -Shots <s,s,...>  saves the window as shot-<s>.png that many seconds
#                     after it shows (drawn by the window itself, so other
#                     windows over it do not matter), for comparing builds
#   -Keep             keeps the test profile afterwards
#   -Calibrate        pauses and checks the memory log's parts instead of
#                     playing on (calib lines in events.log; Soak.kt)
#   -Gate <mode>      judges the run against 1.10.0's own: full, still, tray,
#                     minimized or radio fail when private bytes grow more than
#                     the mode's baseline plus 60 MB/h from minute 26; mini
#                     fails when the graphics card memory or the median private
#                     bytes keep climbing after the first minutes; stillgpu
#                     fails when the graphics card's committed floor (the
#                     lowest of each 5 samples) grows more than 32 MB from
#                     minute 15. Every gate also fails when the app's memory
#                     log is missing or a display step went unseen. Needs
#                     -Minutes of at least 40; exits 3 on a failure.
#   -ExpectWash       with -Gate, also fails unless every memory line from
#                     minute 15 shows the still wash drawn from its kept frame
#   -GpuEvery <s>     samples the graphics card's memory and private bytes
#                     every that many seconds into gpu5s.csv (default 5 with
#                     -Gate stillgpu, else off)
#   -X, -Y <px>       where the window opens (default 60, 60), for two soaks
#                     side by side
#   -DisplaySleepEvery <s> from minute 2, sleeps the monitors for half of each
#                     cycle and wakes them for the other half (at least 120)
#   -DisplayModeEvery <s> from minute 2, gives the primary screen another
#                     mode for half of each cycle: the same size at another
#                     refresh rate, else the next smaller size (at least 120;
#                     the window must be on the primary screen, the one the
#                     app's mode lines describe)
#   -ScreenHopEvery <s> from minute 2, moves the window to the next screen for
#                     half of each cycle (at least 120, two screens)
#   -DriverResetEvery <s> from minute 2, restarts the graphics driver
#                     (Win+Ctrl+Shift+B) every that many seconds
#   -DisplayOk        needed with any of the four display options; one of
#                     them per run, and a display run runs alone
#   -RestoreDisplays  only puts back what a display run left changed, then
#                     exits
#   -Marker <file>    where a display run notes what it changed (default
#                     %USERPROFILE%\.octo-soak\display-changed.json)
#   -Compare <before>,<after> compares two finished runs (labels or folders):
#                     prints STEPS, PRIVATE, NATIVE and COMMITTED and exits 3
#                     unless all three of those pass. NATIVE and COMMITTED
#                     read the memory lines' cheap= field, the C heap's
#                     allocated and committed MB (the app writes a memory
#                     line a minute in a soak run): NATIVE is the allocated
#                     rise from minute 15 (after at most 16 MB and at most
#                     half of before; a before with no cheap= values prints
#                     before=? and is judged on 16 MB alone), COMMITTED the
#                     after run's committed rise from minute 15 (at most 24
#                     MB; the Windows app uses the Segment Heap, which holds
#                     committed flat). A floor is the lowest of 5 memory
#                     lines in a row; fewer than 10 values from minute 15 is
#                     too few and fails. PRIVATE's committed floor is the
#                     lowest level the graphics card's committed memory holds
#                     for 5 samples in a row (printed in its line)
#   -SelfTest         checks the script's reading of jcmd's answers and its gates
#   -Only <group>     with -SelfTest, runs only that group of the checks in
#                     soak-desktop-selftest.ps1
#
# Writes samples.csv (a row a sample), summary.txt (ending with a GATE line
# when -Gate is given), the soak plan's events, gc.log (the JVM's
# collections), pid.txt (the app's process and the run's clock), the app's
# memory.log, gpu5s.csv with -GpuEvery and display.log with a display option
# into the run's folder.
param(
    [string]$App = "",
    [string]$Label = "soak",
    [int]$Minutes = 120,
    [ValidateSet("full_screen", "square", "off")][string]$Art = "full_screen",
    [ValidateSet("on", "off")][string]$Wash = "on",
    [ValidateSet("on", "off")][string]$WashMotion = "on",
    [ValidateSet("on", "off")][string]$Lyrics = "on",
    [ValidateSet("on", "off")][string]$Full = "on",
    [ValidateSet("library", "radio", "live")][string]$Source = "library",
    [switch]$Minimized,
    [int]$MinimizeAfter = 0,
    [int]$TrayAfter = 0,
    [int]$CycleTray = 0,
    [int]$CycleMinimize = 0,
    [switch]$MiniPlayer,
    [ValidateSet("on", "off")][string]$AmbientGlow = "on",
    [switch]$Discord,
    [int]$PauseAfter = 0,
    [string]$CacheAfter = "",
    [int]$Advance = 45,
    [int]$SwitchOutputs = 0,
    [string]$Output = "",
    [switch]$MiniOnly,
    [int]$PurgeEvery = 0,
    [int]$ToggleMiniEvery = 0,
    [int]$CycleResize = 0,
    [int]$Every = 60,
    [string]$Queue = "",
    [string]$Jvm = "",
    [string]$Jdk = $env:JAVA_HOME,
    [int]$Width = 1440,
    [int]$Height = 900,
    [int]$X = 60,
    [int]$Y = 60,
    [string]$Shots = "",
    [switch]$Keep,
    [switch]$Calibrate,
    [ValidateSet("", "full", "still", "tray", "minimized", "radio", "mini", "stillgpu")][string]$Gate = "",
    [switch]$ExpectWash,
    [int]$GpuEvery = -1,
    [int]$DisplaySleepEvery = 0,
    [int]$DisplayModeEvery = 0,
    [int]$ScreenHopEvery = 0,
    [int]$DriverResetEvery = 0,
    [switch]$DisplayOk,
    [switch]$RestoreDisplays,
    [string]$Marker = "",
    [string[]]$Compare = @(),
    [switch]$SelfTest,
    [string]$Only = ""
)
$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
# Outside any build folder, so a clean or a sweep never deletes it, and
# outside %LOCALAPPDATA%, which a shell inside a packaged app sees as its own
# private copy, so the guard (started outside it) would never find it.
if (-not $Marker) { $Marker = Join-Path $env:USERPROFILE ".octo-soak\display-changed.json" }

# Private bytes growth in MB an hour from minute 26 (Get-Slope, regular
# samples) of 1.10.0's own runs, which a gated run may exceed by 60. The
# mini mode has no slope baseline: it is judged by Test-PlateauGate.
#   full      f2-c64 (1.10.0's cap, 45 min): desktop-memory worktree, desktop\build\soak\f2-c64
#   still     static-45
#   tray      tray-45
#   minimized min-45
#   radio     radio-still (ran 30 min, so its slope rests on minutes 26 to 29)
# The saved runs are in C:\Users\Brandon\.claude\plans\octo-player-issue-10-ram\evidence\soaks.
$GateBaselines = @{ full = 203.7; still = 81.5; tray = 130.8; minimized = 47.4; radio = 107.7 }
if ($Gate -and $Minutes -lt 40 -and -not $SelfTest) { throw "-Gate needs -Minutes of at least 40" }

if (-not ("OctoSoak.Win" -as [type])) {
    Add-Type -Namespace OctoSoak -Name Win -MemberDefinition @'
[DllImport("user32.dll")] public static extern bool ShowWindow(System.IntPtr hWnd, int nCmdShow);
[DllImport("user32.dll")] public static extern bool IsWindowVisible(System.IntPtr hWnd);
[DllImport("kernel32.dll", SetLastError = true)] public static extern System.IntPtr OpenThread(int access, bool inherit, int id);
[DllImport("kernel32.dll")] public static extern bool CloseHandle(System.IntPtr handle);
[DllImport("kernel32.dll")] public static extern int GetThreadDescription(System.IntPtr thread, out System.IntPtr description);
[DllImport("kernel32.dll")] public static extern System.IntPtr LocalFree(System.IntPtr memory);
[DllImport("user32.dll")] public static extern bool SetProcessDPIAware();
[DllImport("user32.dll")] public static extern bool PrintWindow(System.IntPtr hWnd, System.IntPtr hdc, uint flags);
[DllImport("user32.dll")] public static extern bool GetWindowRect(System.IntPtr hWnd, out Rect rect);
[DllImport("user32.dll")] public static extern bool SetWindowPos(System.IntPtr hWnd, System.IntPtr after, int x, int y, int cx, int cy, uint flags);
public struct Rect { public int Left, Top, Right, Bottom; }
public static string ThreadName(int id) {
    System.IntPtr thread = OpenThread(0x0800, false, id);
    if (thread == System.IntPtr.Zero) return null;
    try {
        System.IntPtr text;
        if (GetThreadDescription(thread, out text) < 0) return null;
        try { return System.Runtime.InteropServices.Marshal.PtrToStringUni(text); } finally { LocalFree(text); }
    } finally { CloseHandle(thread); }
}
'@
}

# The screens' modes, the monitors' power, the graphics driver restart key
# and whether a window answers, for the display options.
if (-not ("OctoSoak.Display" -as [type])) {
    Add-Type -TypeDefinition @'
using System;
using System.Collections.Generic;
using System.Runtime.InteropServices;
namespace OctoSoak {
public static class Display {
    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    public struct DEVMODE {
        [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 32)] public string dmDeviceName;
        public short dmSpecVersion; public short dmDriverVersion; public short dmSize; public short dmDriverExtra; public int dmFields;
        public int dmPositionX; public int dmPositionY; public int dmDisplayOrientation; public int dmDisplayFixedOutput;
        public short dmColor; public short dmDuplex; public short dmYResolution; public short dmTTOption; public short dmCollate;
        [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 32)] public string dmFormName;
        public short dmLogPixels; public int dmBitsPerPel; public int dmPelsWidth; public int dmPelsHeight;
        public int dmDisplayFlags; public int dmDisplayFrequency;
        public int dmICMMethod; public int dmICMIntent; public int dmMediaType; public int dmDitherType;
        public int dmReserved1; public int dmReserved2; public int dmPanningWidth; public int dmPanningHeight;
    }
    [StructLayout(LayoutKind.Sequential)] struct KEYBDINPUT { public ushort wVk; public ushort wScan; public uint dwFlags; public uint time; public IntPtr dwExtraInfo; }
    [StructLayout(LayoutKind.Sequential)] struct MOUSEINPUT { public int dx; public int dy; public uint mouseData; public uint dwFlags; public uint time; public IntPtr dwExtraInfo; }
    [StructLayout(LayoutKind.Explicit)] struct INPUT { [FieldOffset(0)] public uint type; [FieldOffset(8)] public KEYBDINPUT ki; [FieldOffset(8)] public MOUSEINPUT mi; }
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] static extern bool EnumDisplaySettingsW(string device, int mode, ref DEVMODE dm);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] static extern int ChangeDisplaySettingsExW(string device, ref DEVMODE dm, IntPtr hwnd, uint flags, IntPtr param);
    [DllImport("user32.dll")] static extern IntPtr SendMessageTimeoutW(IntPtr hwnd, uint msg, IntPtr w, IntPtr l, uint flags, uint timeout, out IntPtr result);
    [DllImport("user32.dll", SetLastError = true)] static extern uint SendInput(uint count, INPUT[] inputs, int size);
    [StructLayout(LayoutKind.Sequential)] struct LASTINPUTINFO { public uint cbSize; public uint dwTime; }
    [StructLayout(LayoutKind.Sequential)] struct POINT { public int X; public int Y; }
    [DllImport("user32.dll")] static extern bool GetLastInputInfo(ref LASTINPUTINFO info);
    [DllImport("user32.dll")] static extern bool GetCursorPos(out POINT point);

    // Watches for input of any kind (keys, mouse, touch, injected) twice a
    // second on its own thread: each time the last-input time moves, the
    // time (as ticks) and the cursor are queued for DrainInput.
    static System.Threading.Thread watcher;
    static volatile bool watching;
    static readonly Queue<string> seenInputs = new Queue<string>();

    static uint LastInput() {
        LASTINPUTINFO info = new LASTINPUTINFO();
        info.cbSize = (uint)Marshal.SizeOf(typeof(LASTINPUTINFO));
        GetLastInputInfo(ref info);
        return info.dwTime;
    }

    public static void WatchInput(bool on) {
        if (!on) { watching = false; return; }
        if (watching) return;
        watching = true;
        watcher = new System.Threading.Thread(() => {
            uint last = LastInput();
            while (watching) {
                System.Threading.Thread.Sleep(500);
                uint now = LastInput();
                if (now == last) continue;
                last = now;
                POINT point;
                GetCursorPos(out point);
                lock (seenInputs) { seenInputs.Enqueue(DateTime.Now.Ticks + "|" + point.X + "," + point.Y); }
            }
        });
        watcher.IsBackground = true;
        watcher.Start();
    }

    // The inputs seen since the last call, each as "ticks|x,y".
    public static string[] DrainInput() {
        lock (seenInputs) { string[] all = seenInputs.ToArray(); seenInputs.Clear(); return all; }
    }

    static DEVMODE Blank() {
        DEVMODE dm = new DEVMODE();
        dm.dmDeviceName = "";
        dm.dmFormName = "";
        dm.dmSize = (short)Marshal.SizeOf(typeof(DEVMODE));
        return dm;
    }

    // Width, height, bits per pixel and refresh rate of the current mode, or null.
    public static int[] Current(string device) {
        DEVMODE dm = Blank();
        if (!EnumDisplaySettingsW(device, -1, ref dm)) return null;
        return new int[] { dm.dmPelsWidth, dm.dmPelsHeight, dm.dmBitsPerPel, dm.dmDisplayFrequency };
    }

    // Every mode the screen offers, as Current gives them.
    public static List<int[]> Modes(string device) {
        List<int[]> modes = new List<int[]>();
        DEVMODE dm = Blank();
        for (int i = 0; EnumDisplaySettingsW(device, i, ref dm); i++) modes.Add(new int[] { dm.dmPelsWidth, dm.dmPelsHeight, dm.dmBitsPerPel, dm.dmDisplayFrequency });
        return modes;
    }

    // Changes the mode for this session only (no CDS_UPDATEREGISTRY); 0 when it took.
    public static int Set(string device, int width, int height, int bits, int hertz) {
        DEVMODE dm = Blank();
        if (!EnumDisplaySettingsW(device, -1, ref dm)) return -100;
        dm.dmPelsWidth = width;
        dm.dmPelsHeight = height;
        dm.dmBitsPerPel = bits;
        dm.dmDisplayFrequency = hertz;
        dm.dmFields = 0x40000 | 0x80000 | 0x100000 | 0x400000;
        return ChangeDisplaySettingsExW(device, ref dm, IntPtr.Zero, 0, IntPtr.Zero);
    }

    // Sleeps or wakes every monitor (SC_MONITORPOWER to every window); a
    // wake also moves the mouse a pixel and back, as a person would.
    public static bool MonitorPower(bool on) {
        IntPtr result;
        bool sent = SendMessageTimeoutW(new IntPtr(0xFFFF), 0x0112, new IntPtr(0xF170), new IntPtr(on ? -1 : 2), 0x0002, 2000, out result) != IntPtr.Zero;
        if (on) { Nudge(1); Nudge(-1); }
        return sent;
    }

    static void Nudge(int dx) {
        INPUT input = new INPUT();
        input.type = 0;
        input.mi.dx = dx;
        input.mi.dwFlags = 0x0001;
        SendInput(1, new INPUT[] { input }, Marshal.SizeOf(typeof(INPUT)));
    }

    // Win+Ctrl+Shift+B, which restarts the graphics driver; how many of its
    // eight key presses and releases went in.
    public static uint SendResetKeys() {
        ushort[] keys = { 0x5B, 0xA2, 0xA0, 0x42 };
        INPUT[] inputs = new INPUT[8];
        for (int i = 0; i < 4; i++) {
            inputs[i].type = 1;
            inputs[i].ki.wVk = keys[i];
            inputs[i].ki.dwFlags = keys[i] == 0x5B ? 1u : 0u;
            ushort up = keys[3 - i];
            inputs[4 + i].type = 1;
            inputs[4 + i].ki.wVk = up;
            inputs[4 + i].ki.dwFlags = (up == 0x5B ? 1u : 0u) | 2u;
        }
        return SendInput(8, inputs, Marshal.SizeOf(typeof(INPUT)));
    }

    // Whether the window answers a WM_NULL within the time, so is not hung.
    public static bool Answers(IntPtr hwnd, uint timeoutMs) {
        IntPtr result;
        return SendMessageTimeoutW(hwnd, 0, IntPtr.Zero, IntPtr.Zero, 0x0002, timeoutMs, out result) != IntPtr.Zero;
    }
}
}
'@
}

# A mode as Display gives it.
function ConvertTo-Mode([int[]]$Values) {
    if (-not $Values) { return $null }
    [pscustomobject]@{ Width = $Values[0]; Height = $Values[1]; Bits = $Values[2]; Hz = $Values[3] }
}

function Format-Mode($Mode) { if ($Mode) { "$($Mode.Width)x$($Mode.Height)x$($Mode.Bits)@$($Mode.Hz)" } else { "?" } }

# The screens, physical pixels: each one's device and work area.
function Get-Screens {
    [void][OctoSoak.Win]::SetProcessDPIAware()
    Add-Type -AssemblyName System.Windows.Forms
    @([System.Windows.Forms.Screen]::AllScreens | ForEach-Object { [pscustomobject]@{ Device = $_.DeviceName; Left = $_.WorkingArea.Left; Top = $_.WorkingArea.Top; Width = $_.WorkingArea.Width; Height = $_.WorkingArea.Height } })
}

# Every call the display options make on the machine, so the self-test can
# put fakes in their place.
$DisplaySeams = @{
    GetMode = { param([string]$Device) ConvertTo-Mode ([OctoSoak.Display]::Current($Device)) }
    GetModes = { param([string]$Device) @([OctoSoak.Display]::Modes($Device) | ForEach-Object { ConvertTo-Mode $_ }) }
    SetMode = { param([string]$Device, $Mode) [OctoSoak.Display]::Set($Device, [int]$Mode.Width, [int]$Mode.Height, [int]$Mode.Bits, [int]$Mode.Hz) }
    MonitorPower = { param([bool]$On) [OctoSoak.Display]::MonitorPower($On) }
    WatchInput = { param([bool]$On) [OctoSoak.Display]::WatchInput($On) }
    DrainInput = { @([OctoSoak.Display]::DrainInput()) }
    # Gives a woken display the time to come on, at most 5 s.
    SettleDisplay = { Start-Sleep -Seconds 3 }
    SendResetKeys = { [OctoSoak.Display]::SendResetKeys() }
    Answers = { param([IntPtr]$Handle) [OctoSoak.Display]::Answers($Handle, 5000) }
    Screens = { Get-Screens }
    PrimaryDevice = {
        [void][OctoSoak.Win]::SetProcessDPIAware()
        Add-Type -AssemblyName System.Windows.Forms
        [System.Windows.Forms.Screen]::PrimaryScreen.DeviceName
    }
    ScreenOf = {
        param([IntPtr]$Handle)
        [void][OctoSoak.Win]::SetProcessDPIAware()
        Add-Type -AssemblyName System.Windows.Forms
        [System.Windows.Forms.Screen]::FromHandle($Handle).DeviceName
    }
    GetWindowRect = {
        param([IntPtr]$Handle)
        [void][OctoSoak.Win]::SetProcessDPIAware()
        $rect = New-Object OctoSoak.Win+Rect
        [void][OctoSoak.Win]::GetWindowRect($Handle, [ref]$rect)
        [pscustomobject]@{ Left = $rect.Left; Top = $rect.Top; Right = $rect.Right; Bottom = $rect.Bottom }
    }
    MoveWindow = {
        param([IntPtr]$Handle, $Rect)
        [void][OctoSoak.Win]::SetProcessDPIAware()
        [OctoSoak.Win]::SetWindowPos($Handle, [IntPtr]::Zero, [int]$Rect.Left, [int]$Rect.Top, [int]$Rect.Right - [int]$Rect.Left, [int]$Rect.Bottom - [int]$Rect.Top, 0x0014)
    }
}

# The window as it draws itself, as a PNG (PW_RENDERFULLCONTENT, which
# takes a window drawn by the graphics card too).
function Save-WindowShot([IntPtr]$Handle, [string]$Path) {
    Add-Type -AssemblyName System.Drawing
    [void][OctoSoak.Win]::SetProcessDPIAware()
    $rect = New-Object OctoSoak.Win+Rect
    [void][OctoSoak.Win]::GetWindowRect($Handle, [ref]$rect)
    $bitmap = New-Object System.Drawing.Bitmap ($rect.Right - $rect.Left), ($rect.Bottom - $rect.Top)
    $graphics = [System.Drawing.Graphics]::FromImage($bitmap)
    try {
        $hdc = $graphics.GetHdc()
        try { [void][OctoSoak.Win]::PrintWindow($Handle, $hdc, 2) } finally { $graphics.ReleaseHdc($hdc) }
        $bitmap.Save($Path, [System.Drawing.Imaging.ImageFormat]::Png)
    } finally {
        $graphics.Dispose()
        $bitmap.Dispose()
    }
}

# ---- Reading jcmd's answers ----

# Kilobytes in "123456K" or "123456KB", as megabytes.
function ConvertFrom-Kb([string]$Text) { [math]::Round([double]($Text -replace '[^0-9]', '') / 1024, 1) }

# The Java heap's size and use from GC.heap_info.
function Read-HeapInfo([string]$Text) {
    # JDK 23 and later write "total reserved X, committed Y, used Z".
    if ($Text -match 'total (?:reserved \d+K, committed )?(\d+)K, used (\d+)K') { return [pscustomobject]@{ HeapMB = ConvertFrom-Kb $Matches[1]; HeapUsedMB = ConvertFrom-Kb $Matches[2] } }
    [pscustomobject]@{ HeapMB = $null; HeapUsedMB = $null }
}

# The JVM's committed total and its main parts from VM.native_memory summary.
function Read-NativeMemory([string]$Text) {
    $parts = [ordered]@{}
    if ($Text -match 'Total: reserved=(\d+)KB, committed=(\d+)KB') { $parts["NmtMB"] = ConvertFrom-Kb $Matches[2] }
    foreach ($match in [regex]::Matches($Text, '-\s+([A-Za-z ]+?) \(reserved=(\d+)KB, committed=(\d+)KB\)')) {
        $name = ($match.Groups[1].Value -replace ' ', '')
        $parts["Nmt$name"] = ConvertFrom-Kb $match.Groups[3].Value
    }
    $parts
}

function Invoke-Jcmd([int]$ProcessId, [string]$Command) {
    $saved = $env:JAVA_TOOL_OPTIONS
    try {
        # jcmd is a Java program too: the app's options are not its own.
        Remove-Item Env:JAVA_TOOL_OPTIONS -ErrorAction SilentlyContinue
        $out = & (Join-Path $Jdk "bin\jcmd.exe") $ProcessId $Command 2>&1 | Out-String
        return $out
    } finally { if ($saved) { $env:JAVA_TOOL_OPTIONS = $saved } }
}

# ---- Samples ----

function Get-GpuMB([int]$ProcessId) {
    try {
        $counters = Get-Counter -Counter "\GPU Process Memory(pid_$($ProcessId)_*)\Dedicated Usage", "\GPU Process Memory(pid_$($ProcessId)_*)\Shared Usage" -ErrorAction Stop
        $dedicated = ($counters.CounterSamples | Where-Object { $_.Path -like '*dedicated usage' } | Measure-Object CookedValue -Sum).Sum
        $shared = ($counters.CounterSamples | Where-Object { $_.Path -like '*shared usage' } | Measure-Object CookedValue -Sum).Sum
        return @([math]::Round($dedicated / 1MB, 1), [math]::Round($shared / 1MB, 1))
    } catch { return @($null, $null) }
}

# The graphics memory the driver committed for the process, resident or not.
function Get-GpuCommittedMB([int]$ProcessId) {
    try {
        $counters = Get-Counter -Counter "\GPU Process Memory(pid_$($ProcessId)_*)\Total Committed" -ErrorAction Stop
        return [math]::Round(($counters.CounterSamples | Measure-Object CookedValue -Sum).Sum / 1MB, 1)
    } catch { return $null }
}

# The NVIDIA overlay's processes beside the app: their private MB and handles
# together, and how many processes have NVIDIA's capture hook loaded.
function Get-NvidiaSample {
    $nv = @(Get-Process -ErrorAction SilentlyContinue | Where-Object { $_.ProcessName -match '^(NVIDIA Overlay|NVIDIA Share|NVIDIA app|nvcontainer|nvsphelper64)$' })
    [pscustomobject]@{
        NvidiaMB = [math]::Round(($nv | Measure-Object PrivateMemorySize64 -Sum).Sum / 1MB, 1)
        NvidiaHandles = ($nv | Measure-Object HandleCount -Sum).Sum
        HookedPids = Measure-HookedPids @(tasklist /m nvspcap64.dll /fo csv /nh 2>$null)
    }
}

# How many processes `tasklist /m <dll> /fo csv /nh` lists: one quoted CSV row
# each; "INFO: No tasks are running..." when there are none.
function Measure-HookedPids([string[]]$Lines) {
    @($Lines | Where-Object { $_ -match '^"[^"]+","\d+",' }).Count
}

function Get-Sample([int]$ProcessId, [double]$Minute, [string]$Note = "") {
    # The graphics card's committed memory is read before and after private
    # bytes, so a sample taken while it steps shows it.
    $committed = Get-GpuCommittedMB $ProcessId
    $p = Get-Process -Id $ProcessId -ErrorAction Stop
    $committedAfter = Get-GpuCommittedMB $ProcessId
    $video = 0
    foreach ($thread in $p.Threads) {
        $name = [OctoSoak.Win]::ThreadName($thread.Id)
        if ($name -and $name.StartsWith("octo-video")) { $video++ }
    }
    $gpu = Get-GpuMB $ProcessId
    $row = [ordered]@{
        Minute = [math]::Round($Minute, 1)
        Note = $Note
        PrivateMB = [math]::Round($p.PrivateMemorySize64 / 1MB, 1)
        WorkingSetMB = [math]::Round($p.WorkingSet64 / 1MB, 1)
        Threads = $p.Threads.Count
        VideoThreads = $video
        Handles = $p.HandleCount
        GpuDedicatedMB = $gpu[0]
        GpuSharedMB = $gpu[1]
        GpuCommittedMB = $committed
        CpuS = [math]::Round($p.TotalProcessorTime.TotalSeconds, 1)
        IoOtherMB = $(try { [math]::Round((Get-CimInstance Win32_Process -Filter "ProcessId=$ProcessId").OtherTransferCount / 1MB, 1) } catch { $null })
    }
    $heap = Read-HeapInfo (Invoke-Jcmd $ProcessId "GC.heap_info")
    $row["HeapMB"] = $heap.HeapMB
    $row["HeapUsedMB"] = $heap.HeapUsedMB
    $nmt = Read-NativeMemory (Invoke-Jcmd $ProcessId "VM.native_memory summary")
    foreach ($name in "NmtMB", "NmtJavaHeap", "NmtClass", "NmtThread", "NmtCode", "NmtGC", "NmtInternal", "NmtOther", "NmtSymbol", "NmtArenaChunk") { $row[$name] = $nmt[$name] }
    # What the JVM does not know of: Skia, the engine, the system's own.
    $row["OutsideJvmMB"] = if ($nmt["NmtMB"]) { [math]::Round($row.PrivateMB - $nmt["NmtMB"], 1) } else { $null }
    $nvidia = Get-NvidiaSample
    $row["NvidiaMB"] = $nvidia.NvidiaMB
    $row["NvidiaHandles"] = $nvidia.NvidiaHandles
    $row["HookedPids"] = $nvidia.HookedPids
    $row["GpuCommittedAfterMB"] = $committedAfter
    [pscustomobject]$row
}

# Growth in MB an hour over samples from minute $From on (least squares).
function Get-Slope($Samples, [string]$Field, [double]$From = 15) {
    $points = @($Samples | Where-Object { $_.Minute -ge $From -and $_.Note -eq "" -and $null -ne $_.$Field })
    if ($points.Count -lt 3) { return $null }
    $mx = ($points | Measure-Object Minute -Average).Average
    $my = ($points | Measure-Object $Field -Average).Average
    $num = 0.0; $den = 0.0
    foreach ($pt in $points) { $num += ($pt.Minute - $mx) * ($pt.$Field - $my); $den += ($pt.Minute - $mx) * ($pt.Minute - $mx) }
    if ($den -eq 0) { return $null }
    [math]::Round($num / $den * 60, 1)
}

# ---- Gates ----

function Get-Median($Values) {
    $sorted = @($Values | Sort-Object)
    if ($sorted.Count -eq 0) { return $null }
    $mid = [int][math]::Floor($sorted.Count / 2)
    if ($sorted.Count % 2) { $sorted[$mid] } else { ($sorted[$mid - 1] + $sorted[$mid]) / 2 }
}

# The regular samples of a field between two minutes.
function Get-Window($Samples, [string]$Field, [double]$From, [double]$To) {
    @($Samples | Where-Object { $_.Note -eq "" -and $_.Minute -ge $From -and $_.Minute -le $To -and $null -ne $_.$Field -and "$($_.$Field)" -ne "" } | ForEach-Object { [double]$_.$Field })
}

# A slope mode passes while private bytes grow no faster than the mode's
# baseline plus 60 MB/h, from minute 26 on.
function Test-SlopeGate([string]$Mode, $Samples) {
    $baseline = $GateBaselines[$Mode]
    $slope = Get-Slope $Samples "PrivateMB" 26
    if ($null -eq $slope) { return [pscustomobject]@{ Ok = $false; Text = "too few samples from minute 26" } }
    $limit = $baseline + 60
    [pscustomobject]@{ Ok = ($slope -le $limit); Text = "private grew $slope MB/h from minute 26, limit $limit (baseline $baseline + 60)" }
}

# The mini player mode passes when it levels off: the graphics card memory
# stays within 32 MB of its first minutes' most, and the median private bytes
# of the last minutes within 100 MB of the first minutes' median.
function Test-PlateauGate($Samples) {
    $gpuEarly = @(Get-Window $Samples "GpuDedicatedMB" 2 8)
    $gpuLate = @(Get-Window $Samples "GpuDedicatedMB" 30 45)
    $privEarly = @(Get-Window $Samples "PrivateMB" 2 8)
    $privLate = @(Get-Window $Samples "PrivateMB" 35 45)
    if ($gpuEarly.Count -eq 0 -or $gpuLate.Count -eq 0 -or $privEarly.Count -eq 0 -or $privLate.Count -eq 0) {
        return [pscustomobject]@{ Ok = $false; Text = "too few samples in minutes 2-8, 30-45 or 35-45" }
    }
    $gpuFrom = ($gpuEarly | Measure-Object -Maximum).Maximum
    $gpuTo = ($gpuLate | Measure-Object -Maximum).Maximum
    $privFrom = Get-Median $privEarly
    $privTo = Get-Median $privLate
    $ok = ($gpuTo -le $gpuFrom + 32) -and ($privTo -le $privFrom + 100)
    [pscustomobject]@{ Ok = $ok; Text = "GPU most $gpuFrom MB (minutes 2-8) to $gpuTo MB (30-45), limit +32; private median $privFrom to $privTo MB (minutes 2-8, 35-45), limit +100" }
}

function Test-Gate([string]$Mode, $Samples) {
    if ($Mode -eq "mini") { Test-PlateauGate $Samples } elseif ($Mode -eq "stillgpu") { Test-StillGpuGate $Samples } else { Test-SlopeGate $Mode $Samples }
}

# ---- Cycles ----

# The window's and the displays' cycles from minute 2 on, by name with each
# one's period in seconds (0 leaves it out). Each cycle keeps its own next
# time and away state. Resize and the driver restart step once a period;
# the others are away for half of it and back for the other half.
function New-CycleState([hashtable]$Periods, [double]$Start = 120) {
    $cycles = [ordered]@{}
    foreach ($name in "tray", "resize", "minimize", "sleep", "mode", "hop", "reset") {
        $period = [double]$Periods[$name]
        if ($period -gt 0) {
            $step = if ($name -eq "resize" -or $name -eq "reset") { $period } else { $period / 2 }
            $cycles[$name] = [pscustomobject]@{ Name = $name; Step = $step; Next = $Start; Away = $false }
        }
    }
    [pscustomobject]@{ Cycles = $cycles }
}

# The cycles due at second $Now, each with whether it was away before this
# step.
function Step-Cycles($State, [double]$Now) {
    $due = @()
    foreach ($cycle in $State.Cycles.Values) {
        if ($Now -ge $cycle.Next) {
            $due += [pscustomobject]@{ Name = $cycle.Name; Away = $cycle.Away }
            $cycle.Away = -not $cycle.Away
            $cycle.Next += $cycle.Step
        }
    }
    $due
}

# ---- Reading a run: the 5 s samples, the app's log, the collections ----

function ConvertTo-Number($Value) {
    if ($null -eq $Value -or "$Value" -eq "") { return $null }
    [double]$Value
}

# The run's marks in pid.txt: when its clock started and when the app began
# to close, as Unix milliseconds.
function Read-RunMarks([string]$Folder) {
    $marks = @{ Clock = $null; Closing = $null }
    $file = Join-Path $Folder "pid.txt"
    if (Test-Path $file) {
        foreach ($line in Get-Content $file) {
            if ($line -match '^clock (\d+)$') { $marks.Clock = [double]$Matches[1] }
            elseif ($line -match '^closing (\d+)$') { $marks.Closing = [double]$Matches[1] }
        }
    }
    $marks
}

# gpu5s.csv's rows from the run's start until the app began to close, each
# with its minute on the run's clock.
function Get-FastRows([string]$Folder) {
    $file = Join-Path $Folder "gpu5s.csv"
    $marks = Read-RunMarks $Folder
    if (-not (Test-Path $file) -or $null -eq $marks.Clock) { return @() }
    @(Import-Csv $file | Where-Object { $null -eq $marks.Closing -or [double]$_.EpochMs -lt $marks.Closing } | ForEach-Object {
        [pscustomobject]@{
            Minute = ([double]$_.EpochMs - $marks.Clock) / 60000
            DedicatedMB = ConvertTo-Number $_.DedicatedMB
            CommittedMB = ConvertTo-Number $_.CommittedMB
            PrivateMB = ConvertTo-Number $_.PrivateMB
        }
    })
}

# Where the app writes memory.log under OCTO_PROFILE_DIR on Windows: beside
# the profile's cache folder.
function Get-AppLogFolder([string]$ProfileDir) { Join-Path $ProfileDir "logs" }

# Copies the app's memory.log (and the one before it) into the run's folder;
# true when there was one.
function Copy-AppLog([string]$ProfileDir, [string]$Out) {
    $folder = Get-AppLogFolder $ProfileDir
    foreach ($name in "memory.log.1", "memory.log") {
        $file = Join-Path $folder $name
        if (Test-Path $file) { Copy-Item -Force $file (Join-Path $Out $name) }
    }
    Test-Path (Join-Path $Out "memory.log")
}

# The copied log's lines, oldest first.
function Read-AppLogLines([string]$Out) {
    @("memory.log.1", "memory.log" | ForEach-Object { Join-Path $Out $_ } | Where-Object { Test-Path $_ } | ForEach-Object { Get-Content $_ })
}

# The memory lines' minute, wash= and trims= fields.
function Get-MemoryLineFields($Lines) {
    @($Lines | Where-Object { $_ -match '^\S+ min=(\d+) ' } | ForEach-Object {
        $minute = [int]$Matches[1]
        $washText = if ($_ -match ' wash=(\S+)') { $Matches[1] } else { $null }
        $trims = if ($_ -match ' trims=(\d+)') { [int]$Matches[1] } else { $null }
        [pscustomobject]@{ Minute = $minute; Wash = $washText; Trims = $trims }
    })
}

# Whether every memory line from minute $From drew the still wash from its
# kept frame: some draws kept, and still draws drawn live at most the kept
# frames made plus 2.
function Test-WashEngaged($Fields, [double]$From = 15) {
    $late = @($Fields | Where-Object { $_.Minute -ge $From })
    $read = @($late | Where-Object { $_.Wash -match '^\d+/\d+/\d+$' })
    if ($read.Count -eq 0) { return [pscustomobject]@{ Ok = $false; Text = "WASH no field on the memory lines from minute $From" } }
    $engaged = @($read | Where-Object { $parts = $_.Wash -split '/'; [long]$parts[1] -gt 0 -and [long]$parts[0] -le [long]$parts[2] + 2 })
    [pscustomobject]@{ Ok = ($engaged.Count -eq $late.Count); Text = "WASH engaged on $($engaged.Count) of $($late.Count) memory lines from minute $From" }
}

# skiko's forced collections in gc.log, once each (the log writes a pause's
# start and its end), and how many were full or concurrent.
function Measure-ForcedGcs($Lines) {
    $kinds = @{}
    foreach ($line in @($Lines)) {
        if ($line -match 'GC\((\d+)\) Pause (.+?) \(System\.gc\(\)\)') { $kinds[$Matches[1]] = $Matches[2] }
    }
    $full = @($kinds.Values | Where-Object { $_ -eq "Full" }).Count
    $concurrent = @($kinds.Values | Where-Object { $_ -match 'Concurrent Start' }).Count
    [pscustomobject]@{ Count = $kinds.Count; Full = $full; Concurrent = $concurrent; Text = "forced GCs=$($kinds.Count) full=$full concurrent=$concurrent" }
}

# ---- Gates that judge floors ----

# Growth in MB an hour of $Field over $Rows (least squares on Minute).
function Get-RowSlope($Rows, [string]$Field) {
    $points = @($Rows)
    if ($points.Count -lt 2) { return $null }
    $mx = ($points | Measure-Object Minute -Average).Average
    $my = ($points | Measure-Object $Field -Average).Average
    $num = 0.0; $den = 0.0
    foreach ($pt in $points) { $num += ($pt.Minute - $mx) * ($pt.$Field - $my); $den += ($pt.Minute - $mx) * ($pt.Minute - $mx) }
    if ($den -eq 0) { return $null }
    [math]::Round($num / $den * 60, 1)
}

# The graphics card's committed floor (the lowest of each 5 samples in a
# row) stays within 32 MB of the first one from minute $From: a window that
# takes its blocks once and holds them passes, growth after it fails.
function Test-StillGpuGate($Samples, [double]$From = 15) {
    $points = @($Samples | Where-Object { "$($_.Note)" -eq "" -and "$($_.GpuCommittedMB)" -ne "" } | ForEach-Object { [pscustomobject]@{ Minute = [double]$_.Minute; Committed = [double]$_.GpuCommittedMB } })
    $floors = @()
    for ($k = 0; $k + 5 -le $points.Count; $k++) {
        if ($points[$k].Minute -lt $From) { continue }
        $floors += [pscustomobject]@{ Minute = $points[$k].Minute; Floor = (@($points[$k..($k + 4)] | ForEach-Object { $_.Committed }) | Measure-Object -Minimum).Minimum }
    }
    if ($floors.Count -lt 2) { return [pscustomobject]@{ Ok = $false; Text = "too few samples from minute $From" } }
    $first = $floors[0].Floor
    $most = ($floors | Measure-Object Floor -Maximum).Maximum
    [pscustomobject]@{ Ok = ($most -le $first + 32); Text = "GPU committed floor $first MB at minute $([math]::Round($floors[0].Minute, 1)), most $most, limit +32" }
}

# The private-bytes slope from minute $From on the 5 s samples taken while
# the graphics card's committed memory sat within 32 MB of its lowest, so a
# run whose trims give blocks back is judged on its low phase only.
function Test-PrivateFloor($Rows, [int]$MinKept = 60, [double]$From = 15) {
    $points = @($Rows | Where-Object { $_.Minute -ge $From -and $null -ne $_.CommittedMB -and $null -ne $_.PrivateMB })
    if ($points.Count -eq 0) { return [pscustomobject]@{ Ok = $false; Slope = $null; Kept = 0; Text = "too few (no samples from minute $From)" } }
    # The floor is the lowest level the committed memory holds for 5 samples
    # in a row: the lowest of each 5-sample window's highest value, so a dip
    # of a sample or two in the middle of a trim never sets it.
    $floor = ($points | Measure-Object CommittedMB -Minimum).Minimum
    if ($points.Count -ge 5) {
        $floor = $null
        for ($k = 0; $k + 5 -le $points.Count; $k++) {
            $top = (@($points[$k..($k + 4)] | ForEach-Object { $_.CommittedMB }) | Measure-Object -Maximum).Maximum
            if ($null -eq $floor -or $top -lt $floor) { $floor = $top }
        }
    }
    $kept = @($points | Where-Object { $_.CommittedMB -le $floor + 32 })
    if ($kept.Count -lt $MinKept) { return [pscustomobject]@{ Ok = $false; Slope = $null; Kept = $kept.Count; Floor = $floor; Text = "too few ($($kept.Count) samples within committed $floor + 32 MB from minute $From, need $MinKept)" } }
    $slope = Get-RowSlope $kept "PrivateMB"
    [pscustomobject]@{ Ok = $true; Slope = $slope; Kept = $kept.Count; Floor = $floor; Text = "private floor $slope MB/h from minute $From on $($kept.Count) samples within committed $floor + 32 MB" }
}

# The memory lines' cheap= field (the C heap's allocated and committed MB),
# one row for each line that has a value, oldest first.
function Get-CheapRows($Lines) {
    foreach ($line in @($Lines)) {
        if ($line -match '^\S+ min=(\d+) .* cheap=(\d+(?:\.\d+)?)/(\d+(?:\.\d+)?)(?:\s|$)') {
            [pscustomobject]@{ Minute = [double]$Matches[1]; Allocated = [double]$Matches[2]; Committed = [double]$Matches[3] }
        }
    }
}

# How much one cheap= value rose ($Field is Allocated or Committed): floors
# are the lowest of each 5 lines in a row that have a value, and the rise is
# the last floor less the first floor whose window starts at minute $From.
# Lowest, not median: between collections the allocated bytes include
# dropped Skia objects waiting for the cleaner. Fewer than 10 values from
# minute $From is too few. Free is the committed bytes the last line held
# without allocating them.
function Test-CheapRise($Rows, [string]$Field, [double]$From) {
    $late = @(@($Rows) | Where-Object { $_.Minute -ge $From })
    if ($late.Count -lt 10) {
        return [pscustomobject]@{ Ok = $false; Rise = $null; Free = $null; Count = $late.Count; Text = "too few ($($late.Count) memory lines with cheap= from minute $From, need 10)" }
    }
    $floors = @()
    for ($k = 0; $k + 5 -le $late.Count; $k++) { $floors += (@($late[$k..($k + 4)] | ForEach-Object { $_.$Field }) | Measure-Object -Minimum).Minimum }
    $rise = [math]::Round($floors[-1] - $floors[0], 1)
    $free = [math]::Round($late[-1].Committed - $late[-1].Allocated)
    [pscustomobject]@{ Ok = $true; Rise = $rise; Free = $free; Count = $late.Count; Text = "$($Field.ToLower()) rise $rise MB from minute $From ($($late.Count) memory lines, free at the end $free MB)" }
}

# The allocated rise (NATIVE) and the committed rise (COMMITTED), both from
# minute 15: by then the app's capped caches (the covers' 64 MB, the lyrics'
# blur copies) have filled, as the PRIVATE and GPU gates already assume, and
# what is left to rise is memory held or kept committed.
function Test-NativeRise($Rows) { Test-CheapRise $Rows "Allocated" 15 }

function Test-CommittedRise($Rows) { Test-CheapRise $Rows "Committed" 15 }

# Rises and falls of 64 MB or more in the graphics card's dedicated memory
# between one 5 s sample and the next, from minute $From.
function Test-StepCount($Rows, [double]$From = 2) {
    $points = @($Rows | Where-Object { $_.Minute -ge $From -and $null -ne $_.DedicatedMB })
    $up = 0; $down = 0
    for ($i = 1; $i -lt $points.Count; $i++) {
        $change = $points[$i].DedicatedMB - $points[$i - 1].DedicatedMB
        if ($change -ge 64) { $up++ } elseif ($change -le -64) { $down++ }
    }
    [pscustomobject]@{ Up = $up; Down = $down; Text = "GPU steps up=$up down=$down" }
}

# A gated run's GATE line: its mode's own test, failed as well by a missing
# app log, a display step the app did not see or, when asked for, a still
# wash not drawn from its kept frame.
function Get-GateVerdict([string]$Mode, $Verdict, [bool]$LogFound, $Seen, [bool]$ExpectWash, $Wash) {
    $reasons = @()
    if (-not $LogFound) { $reasons += "log missing" }
    if ($Seen -and $Seen.Seen -lt $Seen.Steps) { $reasons += "$($Seen.Seen) of $($Seen.Steps) display steps seen" }
    if ($ExpectWash -and -not ($Wash -and $Wash.Ok)) { $reasons += "the still wash was not drawn from its kept frame" }
    $ok = $Verdict.Ok -and $reasons.Count -eq 0
    $more = if ($reasons.Count) { "; " + ($reasons -join "; ") } else { "" }
    [pscustomobject]@{ Ok = $ok; Text = "GATE $(if ($ok) { 'OK' } else { 'FAILED' }) $Mode ($($Verdict.Text)$more)" }
}

# ---- Comparing two finished runs ----

function Read-RunResults([string]$Folder) {
    $fast = @(Get-FastRows $Folder)
    $cheap = @(Get-CheapRows (Read-AppLogLines $Folder))
    [pscustomobject]@{
        Steps = $(if ($fast.Count) { Test-StepCount $fast } else { $null })
        Private = Test-PrivateFloor $fast
        Native = Test-NativeRise $cheap
        Committed = Test-CommittedRise $cheap
    }
}

function Format-Signed([double]$Value) {
    $rounded = [math]::Round($Value)
    if ($rounded -ge 0) { "+$rounded" } else { "$rounded" }
}

# The before and after runs' lines: the step count for information, the
# private floor's slope (after at most before + 30 MB/h), the allocated rise
# of the C heap (NATIVE: after at most 16 MB and at most half of before; a
# before with no cheap= values, as the image before the field is, is judged
# on 16 MB alone and prints before=?) and the committed rise of the after
# run alone (COMMITTED: at most 24 MB from minute 15; the before's is printed
# for information). NATIVE reads from minute 15 too.
function Get-CompareVerdict($Before, $After) {
    $lines = @()
    $stepsBefore = if ($Before.Steps) { $Before.Steps.Up } else { "?" }
    $stepsAfter = if ($After.Steps) { $After.Steps.Up } else { "?" }
    $lines += "STEPS before=$stepsBefore after=$stepsAfter (rises of 64 MB or more in GPU dedicated, for information)"
    if ($Before.Private.Ok -and $After.Private.Ok) {
        $privateOk = $After.Private.Slope -le $Before.Private.Slope + 30
        $floors = if ($null -ne $Before.Private.Floor -and $null -ne $After.Private.Floor) { " (GPU committed floors $($Before.Private.Floor) and $($After.Private.Floor) MB)" } else { "" }
        $lines += "PRIVATE before=$($Before.Private.Slope) after=$($After.Private.Slope) MB/h$floors $(if ($privateOk) { 'PASS' } else { 'FAIL' })"
    } else {
        $privateOk = $false
        $lines += "PRIVATE FAIL (before: $($Before.Private.Text); after: $($After.Private.Text))"
    }
    if ($After.Native.Ok -and $Before.Native.Ok) {
        $rise = $After.Native.Rise
        # Half of before applies only when before is itself over the limit: a
        # flat pair (before +5, after +8) or a before at or under 0 is fine.
        $nativeOk = ($rise -le 16) -and (($Before.Native.Rise -le 16) -or ($rise -le $Before.Native.Rise / 2))
        $lines += "NATIVE before=$(Format-Signed $Before.Native.Rise) after=$(Format-Signed $rise) MB $(if ($nativeOk) { 'PASS' } else { 'FAIL' })"
    } elseif ($After.Native.Ok -and $Before.Native.Count -eq 0) {
        $rise = $After.Native.Rise
        $nativeOk = $rise -le 16
        $lines += "NATIVE before=? after=$(Format-Signed $rise) MB $(if ($nativeOk) { 'PASS' } else { 'FAIL' }) (the before run has no cheap= values, so judged on after <= 16 alone)"
    } else {
        $nativeOk = $false
        $lines += "NATIVE FAIL (before: $($Before.Native.Text); after: $($After.Native.Text))"
    }
    if ($After.Committed.Ok) {
        $committedRise = $After.Committed.Rise
        $committedOk = $committedRise -le 24
        $beforeText = if ($Before.Committed.Ok) { "; before=$(Format-Signed $Before.Committed.Rise) MB, for information" } else { "" }
        $lines += "COMMITTED after=$(Format-Signed $committedRise) MB (free at end $($After.Committed.Free) MB$beforeText) $(if ($committedOk) { 'PASS' } else { 'FAIL' })"
    } else {
        $committedOk = $false
        $lines += "COMMITTED FAIL (after: $($After.Committed.Text))"
    }
    [pscustomobject]@{ Ok = ($privateOk -and $nativeOk -and $committedOk); Lines = $lines }
}

# ---- Display options ----

# Why the display options cannot run as given, or null.
function Test-DisplayOptions([hashtable]$Every, [bool]$Allowed, [int]$ScreenCount) {
    $set = @($Every.Keys | Where-Object { $Every[$_] -gt 0 } | Sort-Object)
    if ($set.Count -eq 0) { return $null }
    if ($set.Count -gt 1) { return "one display option per run, not -$($set -join ' and -')" }
    $name = $set[0]
    if (-not $Allowed) { return "-$name changes the screens; add -DisplayOk" }
    # The app writes at most 10 lines of a kind in 10 minutes, so a shorter
    # cycle would leave steps unseen.
    if ($name -ne "DriverResetEvery" -and $Every[$name] -lt 120) { return "-$name needs at least 120 seconds" }
    if ($name -eq "ScreenHopEvery" -and $ScreenCount -lt 2) { return "-ScreenHopEvery needs two screens" }
    $null
}

# Why the mode cycle cannot run with the window on $WindowDevice, or null.
# The app's mode lines always describe the primary screen, whichever screen
# changed, so the cycle changes the primary screen's mode and the window
# must be on it.
function Test-ModeScreen([string]$WindowDevice, [string]$PrimaryDevice) {
    if ($WindowDevice -eq $PrimaryDevice) { return $null }
    "-DisplayModeEvery changes the primary screen's mode ($PrimaryDevice), which is the one the app logs, and the window is on $WindowDevice; open it on the primary screen with -X and -Y"
}

# Another mode for the screen: the same size and bits at the highest rate
# under today's (else the lowest over it), else the largest smaller size at
# its highest rate, else none.
function Select-OtherMode($Current, $Modes) {
    $seen = @{}
    $all = @($Modes | Where-Object { $_ } | Where-Object { $key = Format-Mode $_; if ($seen[$key]) { $false } else { $seen[$key] = $true; $true } })
    $same = @($all | Where-Object { $_.Width -eq $Current.Width -and $_.Height -eq $Current.Height -and $_.Bits -eq $Current.Bits -and $_.Hz -ne $Current.Hz })
    if ($same.Count) {
        $lower = @($same | Where-Object { $_.Hz -lt $Current.Hz } | Sort-Object Hz -Descending)
        if ($lower.Count) { return $lower[0] }
        return @($same | Sort-Object Hz)[0]
    }
    $area = $Current.Width * $Current.Height
    $smaller = @($all | Where-Object { $_.Bits -eq $Current.Bits -and $_.Width * $_.Height -lt $area } | Sort-Object @{ Expression = { $_.Width * $_.Height }; Descending = $true }, @{ Expression = { $_.Hz }; Descending = $true })
    if ($smaller.Count) { return $smaller[0] }
    $null
}

# The display marker: what a display run changed, written before each change
# and removed once it is put back, so a later run or the guard can put it
# back after a kill.
function Save-DisplayMarker([string]$Path, [hashtable]$Data) {
    New-Item -ItemType Directory -Force (Split-Path -Parent $Path) | Out-Null
    [IO.File]::WriteAllText($Path, (([pscustomobject]$Data) | ConvertTo-Json -Depth 5))
}

# Puts back what the marker names and removes it; the kind put back, or null
# when there was no marker.
function Restore-FromMarker([string]$Path, [hashtable]$Seams) {
    if (-not (Test-Path $Path)) { return $null }
    $saved = Get-Content -Raw $Path | ConvertFrom-Json
    switch ($saved.kind) {
        "sleep" { [void](& $Seams.MonitorPower $true) }
        "mode" { [void](& $Seams.SetMode $saved.device $saved.mode) }
        "hop" { [void](& $Seams.MoveWindow ([IntPtr][long]$saved.handle) $saved.rect) }
    }
    Remove-Item -Force $Path
    $saved.kind
}

function Get-StampText { (Get-Date).ToString("yyyy-MM-dd'T'HH:mm:ss", [Globalization.CultureInfo]::InvariantCulture) }

# The memory log's and display.log's times; the app writes whole seconds.
function ConvertFrom-StampText([string]$Text) {
    $at = [datetime]::MinValue
    $forms = [string[]]@("yyyy-MM-dd'T'HH:mm:ss", "yyyy-MM-dd'T'HH:mm", "yyyy-MM-dd'T'HH:mm:ss.FFFFFFF")
    if ([datetime]::TryParseExact($Text, $forms, [Globalization.CultureInfo]::InvariantCulture, [Globalization.DateTimeStyles]::None, [ref]$at)) { return $at }
    $null
}

# Wakes the monitors before a display sleep run starts the app, so the state
# it reads is on. The monitors are never asked to stay on afterwards (a
# display-required request while a step has them off can light them again
# before the next step); the nudge each wake makes keeps the idle timer far
# from its timeout.
function Start-DisplaySleepRun($Seams) {
    [void](& $Seams.MonitorPower $true)
    Add-OwnSend
    & $Seams.SettleDisplay
    & $Seams.WatchInput $true
}

# The times the harness itself sent input (a wake's nudge, a monitor power
# message), so the input it sees that is not near one of them is someone
# else's.
$script:OwnSends = New-Object System.Collections.ArrayList
function Add-OwnSend { [void]$script:OwnSends.Add((Get-Date)) }

# Sends the keys that restart the graphics driver and notes the send as the
# harness's own, so the input they make is never logged as outside input.
function Send-ResetKeys($Seams) {
    $sent = & $Seams.SendResetKeys
    Add-OwnSend
    $sent
}

# The inputs that are outside ones: not within `$Window` seconds of a send
# of the harness's own, and at most one in each second, since a person's
# burst of input is one wake. `$Inputs` are "ticks|x,y" as the watcher
# queues them, `$Last` holds the time of the last one let through.
function Select-OutsideInput($Inputs, $Sends, [ref]$Last, [double]$Window = 1.5) {
    foreach ($input in @($Inputs)) {
        $parts = "$input" -split '\|'
        $at = [datetime]::new([long]$parts[0])
        if (@($Sends | Where-Object { [math]::Abs(($_ - $at).TotalSeconds) -le $Window }).Count) { continue }
        if ($Last.Value -and ($at - $Last.Value).TotalSeconds -lt 1) { continue }
        $Last.Value = $at
        [pscustomobject]@{ At = $at; Cursor = $parts[1] }
    }
}

# Writes the outside inputs seen so far to the display log.
$script:LastOutside = $null
function Write-OutsideInput($Seams, [string]$Log) {
    $outside = @(Select-OutsideInput @(& $Seams.DrainInput) $script:OwnSends ([ref]$script:LastOutside))
    foreach ($input in $outside) {
        $stamp = $input.At.ToString("yyyy-MM-dd'T'HH:mm:ss", [Globalization.CultureInfo]::InvariantCulture)
        Add-Content -Path $Log -Value "$stamp input outside at=$($input.At.ToString('HH:mm:ss')) cursor=$($input.Cursor)"
    }
}

# One step of the display sleep cycle, written to the display log. Before
# each sleep the monitors are woken and given time to come on, so the sleep
# is always a change the system reports (a display that idled off between
# steps would report nothing); the wake has its own line, which is not a
# step. The sleep and wake lines are stamped just before their calls.
function Invoke-SleepStep([bool]$Away, $Seams, [string]$Log) {
    if (-not $Away) {
        $stamp = Get-StampText
        $woke = & $Seams.MonitorPower $true
        Add-OwnSend
        & $Seams.SettleDisplay
        Add-Content -Path $Log -Value "$stamp wake sent=$woke"
        $stamp = Get-StampText
        $rc = & $Seams.MonitorPower $false
        Add-OwnSend
        Add-Content -Path $Log -Value "$stamp sleep off sent=$rc"
    } else {
        $stamp = Get-StampText
        $rc = & $Seams.MonitorPower $true
        Add-OwnSend
        Add-Content -Path $Log -Value "$stamp sleep on sent=$rc"
    }
}

# How many display steps display.log holds and how many the app saw: within
# 10 s of a sleep step the app wrote its display off or on line, of a mode
# step its mode line with the mode read back after the step, of a hop its
# screen line; a driver restart leaves no line, so it counts as seen when the
# app was alive and its window answered within 10 s and no crash file is in
# the run folder (and all eight of its key events went in). A sleep on that
# the app saw before its step, with an outside input line in the display log
# just before it, is seen and counted as early (`early=` in the text).
function Measure-DisplaySeen($DisplayLines, $MemoryLines, [bool]$CrashFile) {
    $events = @($MemoryLines | Where-Object { $_ -match '^(\S+) event (.+)$' } | ForEach-Object {
        $at = ConvertFrom-StampText (($_ -split ' ', 2)[0])
        if ($at) { [pscustomobject]@{ At = $at; Text = ($_ -split ' ', 2)[1] } }
    })
    $entries = @($DisplayLines | Where-Object { $_ -match '^(\S+) (\w+) (\w+)(?: (.*))?$' } | ForEach-Object {
        $parts = $_ -split ' ', 4
        [pscustomobject]@{ At = ConvertFrom-StampText $parts[0]; Kind = $parts[1]; What = $parts[2]; Detail = $(if ($parts.Count -gt 3) { $parts[3] } else { "" }) }
    })
    $steps = 0; $seen = 0; $earlySteps = 0
    for ($i = 0; $i -lt $entries.Count; $i++) {
        $entry = $entries[$i]
        $pattern = $null
        switch ("$($entry.Kind) $($entry.What)") {
            "sleep off" { $pattern = '^event display off\b' }
            "sleep on" { $pattern = '^event display on\b' }
            "mode set" { $pattern = '^event display mode ' + [regex]::Escape(($entry.Detail -split ' ')[0]) + '\b' }
            "mode back" { $pattern = '^event display mode ' + [regex]::Escape(($entry.Detail -split ' ')[0]) + '\b' }
            "hop to" { $pattern = '^event screen main ' }
            "hop back" { $pattern = '^event screen main ' }
            "reset keys" { $pattern = "" }
            # A wake only readies a sleep step; it is not one.
            "wake sent" { $pattern = $null }
        }
        if ($null -eq $pattern) { continue }
        $steps++
        if ($pattern -eq "") {
            $probe = if ($i + 1 -lt $entries.Count -and $entries[$i + 1].Kind -eq "reset" -and $entries[$i + 1].What -eq "seen") { $entries[$i + 1].Detail } else { "" }
            if ($entry.Detail -match '^sent=8\b' -and $probe -match 'alive=1' -and $probe -match 'answered=1' -and -not $CrashFile) { $seen++ }
            continue
        }
        $match = @($events | Where-Object { $_.Text -match $pattern -and ($_.At - $entry.At).TotalSeconds -ge -1 -and ($_.At - $entry.At).TotalSeconds -le 10 })
        if ($match.Count) { $seen++; continue }
        # A sleep on that came before its step: input the harness did not
        # send lit the monitors, and the app saw it. It counts, as early,
        # only when the app's display on followed the sleep off before this
        # step and an outside input line stands within 3 s before it; an
        # early display on with no outside input stays unseen.
        if ("$($entry.Kind) $($entry.What)" -eq "sleep on") {
            $off = $null
            for ($j = $i - 1; $j -ge 0; $j--) { if ("$($entries[$j].Kind) $($entries[$j].What)" -eq "sleep off") { $off = $entries[$j]; break } }
            if ($off) {
                $early = @($events | Where-Object {
                    $on = $_
                    $on.Text -match '^event display on\b' -and $on.At -gt $off.At -and $on.At -lt $entry.At -and
                    @($entries | Where-Object { "$($_.Kind) $($_.What)" -eq "input outside" -and ($on.At - $_.At).TotalSeconds -ge -1 -and ($on.At - $_.At).TotalSeconds -le 3 }).Count
                })
                if ($early.Count) { $seen++; $earlySteps++ }
            }
        }
    }
    $text = "DISPLAY steps=$steps seen=$seen"
    if ($earlySteps) { $text += " early=$earlySteps" }
    [pscustomobject]@{ Steps = $steps; Seen = $seen; Early = $earlySteps; Text = $text }
}

# ---- Running alone ----

# A process's start time, as text: null when it is gone, "unreadable" when
# it runs but Windows will not say when it started (another user's or an
# elevated process).
function Get-RunStartText([int]$Id) {
    $p = Get-Process -Id $Id -ErrorAction SilentlyContinue
    if (-not $p) { return $null }
    try { "$($p.StartTime.ToUniversalTime().Ticks)" } catch { "unreadable" }
}
$RunLookup = { param([int]$Id) Get-RunStartText $Id }

# The soaks running now, from their files in $Folder. A file whose process
# is gone, or now belongs to a process that started at another time, or is
# this PowerShell's own leftover, is removed; one whose process runs with a
# start time that cannot be read counts as running.
function Get-LiveRuns([string]$Folder, $Lookup) {
    $live = @()
    foreach ($file in @(Get-ChildItem -Path $Folder -Filter "octo-soak-*.running" -ErrorAction SilentlyContinue)) {
        $run = $null
        try { $run = Get-Content -Raw $file.FullName | ConvertFrom-Json } catch {}
        $start = if ($run -and [int]$run.pid -ne $PID) { & $Lookup ([int]$run.pid) } else { $null }
        if ("$start" -ne "unreadable" -and ($null -eq $start -or "$start" -ne "$($run.start)")) {
            Remove-Item -Force $file.FullName -ErrorAction SilentlyContinue
            continue
        }
        $live += [pscustomobject]@{ Label = $run.label; Display = [bool]$run.display }
    }
    $live
}

# Why this run cannot start beside the ones running, or null.
function Test-RunLock([string]$Folder, [string]$Label, [bool]$Display, $Lookup) {
    foreach ($run in @(Get-LiveRuns $Folder $Lookup)) {
        if ($run.Label -eq $Label) { return "soak $Label is already running" }
        if ($Display) { return "a display soak runs alone, and soak $($run.Label) is running" }
        if ($run.Display) { return "display soak $($run.Label) is running, and it runs alone" }
    }
    $null
}

function Enter-RunLock([string]$Folder, [string]$Label, [bool]$Display) {
    $file = Join-Path $Folder "octo-soak-$Label.running"
    $data = [pscustomobject]@{ label = $Label; pid = $PID; start = (Get-RunStartText $PID); display = $Display }
    [IO.File]::WriteAllText($file, ($data | ConvertTo-Json))
    $file
}

# Starts the guard that puts the screens back if this PowerShell ends
# without doing it. It is started through WMI, so it is not this process's
# child and outlives a kill of this process and of its job.
function Start-DisplayGuard([string]$MarkerFile) {
    $guard = Join-Path $PSScriptRoot "soak-display-guard.ps1"
    $line = "powershell.exe -NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File `"$guard`" -WatchPid $PID -WatchStart $(Get-RunStartText $PID) -Marker `"$MarkerFile`""
    $startup = New-CimInstance -ClassName Win32_ProcessStartup -ClientOnly -Property @{ ShowWindow = [uint16]0 }
    $made = Invoke-CimMethod -ClassName Win32_Process -MethodName Create -Arguments @{ CommandLine = $line; ProcessStartupInformation = $startup }
    if ($made.ReturnValue -ne 0) { throw "the display guard did not start ($($made.ReturnValue))" }
    $made.ProcessId
}

# ---- Self-test ----

if ($SelfTest) {
    $failed = 0
    function Check([string]$What, [bool]$Ok) { if ($Ok) { Write-Host "  ok    $What" } else { Write-Host "  FAIL  $What"; $script:failed++ } }
    $heap = Read-HeapInfo " garbage-first heap   total 262144K, used 131072K [0x00000000c0000000, 0x0000000100000000)"
    Check "heap total" ($heap.HeapMB -eq 256)
    Check "heap used" ($heap.HeapUsedMB -eq 128)
    $heap = Read-HeapInfo " garbage-first heap   total reserved 1048576K, committed 262144K, used 131072K [0x00000000c0000000, 0x0000000100000000)"
    Check "heap committed and used on JDK 23+" ($heap.HeapMB -eq 256 -and $heap.HeapUsedMB -eq 128)
    $listed = @('"Octo.exe","50884","Console","1","nvspcap64.dll"', '"zen.exe","1234","Console","1","nvspcap64.dll"')
    Check "two hooked processes counted" ((Measure-HookedPids $listed) -eq 2)
    Check "no hooked process counted as none" ((Measure-HookedPids @("INFO: No tasks are running which match the specified criteria.")) -eq 0)
    $nvidia = Get-NvidiaSample
    Check "NVIDIA sample reads (overlay $($nvidia.NvidiaMB) MB, $($nvidia.HookedPids) hooked)" ($null -ne $nvidia.HookedPids)
    $nmt = Read-NativeMemory "Total: reserved=2097152KB, committed=524288KB`n-                 Java Heap (reserved=1048576KB, committed=262144KB)`n-                     Class (reserved=1048576KB, committed=10240KB)`n-                     Arena Chunk (reserved=2048KB, committed=2048KB)"
    Check "native total" ($nmt["NmtMB"] -eq 512)
    Check "native heap part" ($nmt["NmtJavaHeap"] -eq 256)
    Check "native class part" ($nmt["NmtClass"] -eq 10)
    Check "native part with a space in its name" ($nmt["NmtArenaChunk"] -eq 2)
    $points = 0..10 | ForEach-Object { [pscustomobject]@{ Minute = 15 + $_ * 6; Note = ""; PrivateMB = 1000 + $_ * 10 } }
    Check "growth an hour (10 MB each 6 min is 100 MB/h)" ((Get-Slope $points "PrivateMB") -eq 100)
    $line = { param($slopePerHour, $from) 0..44 | ForEach-Object { [pscustomobject]@{ Minute = $_; Note = ""; PrivateMB = 1000 + ($_ - 0) * $slopePerHour / 60 } } }
    Check "growth from minute 26 (60 MB/h line)" ((Get-Slope (& $line 60) "PrivateMB" 26) -eq 60)
    Check "growth from minute 26 ignores earlier jumps" ((Get-Slope ((0..9 | ForEach-Object { [pscustomobject]@{ Minute = $_; Note = ""; PrivateMB = 5000 } }) + (& $line 60)) "PrivateMB" 26) -eq 60)
    # still's baseline is 81.5, so its limit is 141.5 MB/h.
    Check "slope above baseline + 60 fails" (-not (Test-SlopeGate "still" (& $line 150)).Ok)
    Check "slope below baseline + 60 passes" ((Test-SlopeGate "still" (& $line 130)).Ok)
    Check "a run too short for the slope fails" (-not (Test-SlopeGate "still" @(& $line 100 | Select-Object -First 20)).Ok)
    # A run shaped like mini-long: graphics memory 196 MB, 260 at minute 9, 388 at 27; private bytes 290 MB up.
    $grown = 0..45 | ForEach-Object {
        $gpu = if ($_ -lt 9) { 196 } elseif ($_ -lt 27) { 260 + ($_ - 9) * (388 - 260) / 18 } else { 388 }
        [pscustomobject]@{ Minute = $_; Note = ""; GpuDedicatedMB = $gpu; PrivateMB = 1000 + [math]::Min($_, 27) * 290 / 27 }
    }
    Check "a climbing mini run fails the plateau" (-not (Test-PlateauGate $grown).Ok)
    # A run shaped like a trimmed one: graphics memory never over the first minutes' most + 32, private flat.
    $level = 0..45 | ForEach-Object { [pscustomobject]@{ Minute = $_; Note = ""; GpuDedicatedMB = 196 + ($_ % 3) * 10; PrivateMB = 1000 + ($_ % 2) * 20 } }
    Check "a levelled mini run passes the plateau" ((Test-PlateauGate $level).Ok)
    Check "a mini run without samples fails the plateau" (-not (Test-PlateauGate @()).Ok)
    $own = Get-Process -Id $PID
    $named = @($own.Threads | ForEach-Object { [OctoSoak.Win]::ThreadName($_.Id) } | Where-Object { $_ -ne $null })
    Check "reading thread names ($($named.Count) of $($own.Threads.Count) here)" ($named.Count -ge 0)
    # The harness's own checks, in a file of their own; -Only <group> runs
    # one group of them.
    function Test-Group([string]$Name) { -not $Only -or $Only -eq $Name }
    $checks = Join-Path $PSScriptRoot "soak-desktop-selftest.ps1"
    if (Test-Path $checks) { . $checks }
    if (-not (Test-Path (Join-Path $Jdk "bin\jcmd.exe"))) { Check "jcmd at $Jdk" $false }
    if ($failed) { throw "$failed self-test checks failed" }
    Write-Host "All self-test checks passed."
    return
}

if ($RestoreDisplays) {
    # A display soak still running puts its own screens back.
    $running = @(Get-LiveRuns ([IO.Path]::GetTempPath()) $RunLookup | Where-Object { $_.Display })
    if ($running.Count) { Write-Host "Display soak $($running[0].Label) is running; it puts the screens back itself."; return }
    $kind = Restore-FromMarker $Marker $DisplaySeams
    if ($kind) { Write-Host "Put back what a display run left changed ($kind)." } else { Write-Host "No display change to put back." }
    return
}

if ($Compare.Count) {
    # powershell -File hands "a,b" over as one string.
    $Compare = @($Compare | ForEach-Object { $_ -split ',' } | Where-Object { $_ })
    if ($Compare.Count -ne 2) { throw "-Compare takes two runs: -Compare <before>,<after>" }
    $folders = @($Compare | ForEach-Object { if ([IO.Path]::IsPathRooted($_)) { $_ } else { Join-Path $root "desktop\build\soak\$_" } })
    # A run has finished once its summary is written; a running soak's
    # samples are not yet whole.
    foreach ($folder in $folders) { if (-not (Test-Path (Join-Path $folder "summary.txt"))) { throw "No finished run in $folder" } }
    $verdict = Get-CompareVerdict (Read-RunResults $folders[0]) (Read-RunResults $folders[1])
    $verdict.Lines += "COMPARE $(if ($verdict.Ok) { 'PASS' } else { 'FAILED' }) $($folders[0]) against $($folders[1])"
    $verdict.Lines | ForEach-Object { Write-Host $_ }
    $verdict.Lines | Set-Content -Path (Join-Path $folders[1] "compare.txt")
    if (-not $verdict.Ok) { exit 3 }
    return
}

# ---- The run ----

if (-not $App) { $App = Join-Path $root "desktop\build\compose\binaries\main\app\Octo" }
$App = (Resolve-Path $App).Path
if (-not (Test-Path (Join-Path $Jdk "bin\jcmd.exe"))) { throw "No jcmd in $Jdk; pass -Jdk <a full JDK 17>" }
$displayEvery = @{ DisplaySleepEvery = $DisplaySleepEvery; DisplayModeEvery = $DisplayModeEvery; ScreenHopEvery = $ScreenHopEvery; DriverResetEvery = $DriverResetEvery }
$displayRun = @($displayEvery.Values | Where-Object { $_ -gt 0 }).Count -gt 0
$screenCount = if ($ScreenHopEvery -gt 0) { @(& $DisplaySeams.Screens).Count } else { 1 }
$refused = Test-DisplayOptions $displayEvery ([bool]$DisplayOk) $screenCount
if ($refused) { throw $refused }
$runFolder = [IO.Path]::GetTempPath()
$refused = Test-RunLock $runFolder $Label $displayRun $RunLookup
if ($refused) { throw $refused }
# No display run is running now (the lock refuses beside one), so a marker
# left here is from one that ended without putting the screens back.
$restored = Restore-FromMarker $Marker $DisplaySeams
if ($restored) { Write-Host "Put back what an earlier display run left changed ($restored)." }
$runFile = Enter-RunLock $runFolder $Label $displayRun
if ($DisplaySleepEvery -gt 0) { Start-DisplaySleepRun $DisplaySeams }
$sampleEvery = if ($GpuEvery -ge 0) { $GpuEvery } elseif ($Gate -eq "stillgpu") { 5 } else { 0 }
$soak = Join-Path $root "desktop\build\soak"
$out = Join-Path $soak $Label
if (Test-Path $out) { Remove-Item -Recurse -Force $out -Confirm:$false }
New-Item -ItemType Directory -Force $out | Out-Null
if (-not $Queue) { $Queue = Join-Path $soak "queue.txt" }
$profileDir = Join-Path ([IO.Path]::GetTempPath()) "octo-soak-$Label"

# The profile: the settings of the Octo in use made safe (measure-desktop.ps1),
# then this run's look, no volume and a fixed window.
& (Join-Path $PSScriptRoot "measure-desktop.ps1") -App $App -ProfileDir $profileDir -WithLibrary -DryRun | Out-Null
foreach ($place in "config\settings.json", "Roaming\Octo\settings.json") {
    $file = Join-Path $profileDir $place
    $settings = Get-Content -Raw -Encoding UTF8 $file | ConvertFrom-Json
    foreach ($group in "appearance", "playback") { if (-not $settings.$group) { $settings | Add-Member -NotePropertyName $group -NotePropertyValue ([pscustomobject]@{}) } }
    $settings.appearance | Add-Member -NotePropertyName animated_art -NotePropertyValue $Art -Force
    $settings.appearance | Add-Member -NotePropertyName ambience -NotePropertyValue $(if ($Wash -eq "on") { "Immersive" } else { "Glow" }) -Force
    $settings.playback | Add-Member -NotePropertyName volume -NotePropertyValue 0 -Force
    if (-not $settings.appearance.wash) { $settings.appearance | Add-Member -NotePropertyName wash -NotePropertyValue ([pscustomobject]@{}) }
    $settings.appearance.wash | Add-Member -NotePropertyName moving -NotePropertyValue ($WashMotion -eq "on") -Force
    $settings | Add-Member -NotePropertyName window -NotePropertyValue ([pscustomobject]@{ x = $X; y = $Y; width = $Width; height = $Height; maximized = $false }) -Force
    $settings.system | Add-Member -NotePropertyName closeToTray -NotePropertyValue ($TrayAfter -gt 0 -or $CycleTray -gt 0) -Force
    $settings.system | Add-Member -NotePropertyName miniPlayerOpen -NotePropertyValue ([bool]$MiniPlayer) -Force
    $settings.appearance | Add-Member -NotePropertyName ambientGlow -NotePropertyValue ($AmbientGlow -eq "on") -Force
    if ($Discord) {
        if (-not $settings.discord) { $settings | Add-Member -NotePropertyName discord -NotePropertyValue ([pscustomobject]@{}) }
        $settings.discord | Add-Member -NotePropertyName on -NotePropertyValue $true -Force
    }
    [IO.File]::WriteAllText($file, ($settings | ConvertTo-Json -Depth 32), (New-Object System.Text.UTF8Encoding($false)))
}
$plan = Join-Path $profileDir "soak.properties"
$planText = "source=$Source`nlyrics=$Lyrics`nfull=$Full`npauseAfter=$PauseAfter`ncacheAfter=$CacheAfter`nadvance=$Advance`nswitchOutputs=$SwitchOutputs`noutput=$Output`nminiOnly=$(if ($MiniOnly) { 'true' } else { 'false' })`npurgeEvery=$PurgeEvery`ntoggleMiniEvery=$ToggleMiniEvery`ncalibrate=$(if ($Calibrate) { 'true' } else { 'false' })`nqueue=$($Queue -replace '\\', '/')`n"
[IO.File]::WriteAllText($plan, $planText)

$gcLog = Join-Path $out "gc.log"
# A crash of the JVM writes its file into the run's folder.
$options = "-XX:NativeMemoryTracking=summary -Xlog:gc*:file=$($gcLog -replace '\\', '/'):time,uptime -XX:ErrorFile=$($out -replace '\\', '/')/hs_err_%p.log -Docto.soak=$($plan -replace '\\', '/') $Jvm".Trim()
if ($options -match ' "') { throw "Paths with spaces cannot go in JAVA_TOOL_OPTIONS" }

# Starts Octo on the test profile. A second start hands over to the one
# running, which brings its window back (out of the tray too); it gets no
# JVM options, so the first one's GC log is left alone.
$exe = Join-Path $App "Octo.exe"
function Start-Octo([string]$JavaOptions) {
    $saved = @{ OCTO_PROFILE_DIR = $env:OCTO_PROFILE_DIR; APPDATA = $env:APPDATA; LOCALAPPDATA = $env:LOCALAPPDATA; JAVA_TOOL_OPTIONS = $env:JAVA_TOOL_OPTIONS }
    try {
        $env:OCTO_PROFILE_DIR = $profileDir
        $env:APPDATA = Join-Path $profileDir "Roaming"
        $env:LOCALAPPDATA = Join-Path $profileDir "Local"
        if ($JavaOptions) { $env:JAVA_TOOL_OPTIONS = $JavaOptions } else { Remove-Item Env:JAVA_TOOL_OPTIONS -ErrorAction SilentlyContinue }
        Start-Process -FilePath $exe -WorkingDirectory $App -PassThru
    } finally {
        foreach ($name in $saved.Keys) { if ($saved[$name]) { Set-Item -Path "Env:$name" -Value $saved[$name] } else { Remove-Item "Env:$name" -ErrorAction SilentlyContinue } }
    }
}
$launcher = Start-Octo $options

$clock = [Diagnostics.Stopwatch]::StartNew()
$clockStartMs = [DateTimeOffset]::Now.ToUnixTimeMilliseconds()
$process = $null
$gpuJob = $null
$appStopped = $false
$logFound = $null
$displayLog = Join-Path $out "display.log"
$pidFile = Join-Path $out "pid.txt"

# Closes the app as a person would, stops it if it has not ended in 15 s,
# and notes in pid.txt when it began to close.
function Close-Octo {
    if (-not $process) { return }
    $process.Refresh()
    if ($process.HasExited) { return }
    Add-Content -Path $pidFile -Value "closing $([DateTimeOffset]::Now.ToUnixTimeMilliseconds())"
    [void]$process.CloseMainWindow()
    if (-not $process.WaitForExit(15000)) {
        Stop-Process -Id $process.Id -Force -Confirm:$false
        $script:appStopped = $true
        [void]$process.WaitForExit(5000)
    }
}

# One step of the display cycle that is due: notes what it changes first,
# makes the change, and writes a display.log line stamped before the call.
function Invoke-DisplayStep([string]$Name, [bool]$Away) {
    $stamp = Get-StampText
    $handle = $process.MainWindowHandle
    switch ($Name) {
        "sleep" {
            if (-not $Away) { Save-DisplayMarker $Marker @{ kind = "sleep" } }
            Invoke-SleepStep $Away $DisplaySeams $displayLog
            if ($Away) { Remove-Item -Force $Marker -ErrorAction SilentlyContinue }
        }
        "mode" {
            if (-not $Away) {
                Save-DisplayMarker $Marker @{ kind = "mode"; device = $modeDevice; mode = $modeStart }
                $rc = & $DisplaySeams.SetMode $modeDevice $modePick
                $now = & $DisplaySeams.GetMode $modeDevice
                Add-Content -Path $displayLog -Value "$stamp mode set $(Format-Mode $now) rc=$rc"
            } else {
                $rc = & $DisplaySeams.SetMode $modeDevice $modeStart
                $now = & $DisplaySeams.GetMode $modeDevice
                Remove-Item -Force $Marker -ErrorAction SilentlyContinue
                Add-Content -Path $displayLog -Value "$stamp mode back $(Format-Mode $now) rc=$rc"
            }
        }
        "hop" {
            if (-not $Away) {
                $rect = & $DisplaySeams.GetWindowRect $handle
                $script:hopStart = $rect
                Save-DisplayMarker $Marker @{ kind = "hop"; handle = [long]$handle; rect = $rect }
                $screens = @(& $DisplaySeams.Screens)
                $here = & $DisplaySeams.ScreenOf $handle
                $index = 0
                for ($i = 0; $i -lt $screens.Count; $i++) { if ($screens[$i].Device -eq $here) { $index = $i } }
                $target = $screens[($index + 1) % $screens.Count]
                $width = [math]::Min($rect.Right - $rect.Left, $target.Width - 80)
                $height = [math]::Min($rect.Bottom - $rect.Top, $target.Height - 80)
                $to = [pscustomobject]@{ Left = $target.Left + 40; Top = $target.Top + 40; Right = $target.Left + 40 + $width; Bottom = $target.Top + 40 + $height }
                $ok = & $DisplaySeams.MoveWindow $handle $to
                Add-Content -Path $displayLog -Value "$stamp hop to $(($index + 1) % $screens.Count) ok=$ok"
            } else {
                $ok = & $DisplaySeams.MoveWindow $handle $hopStart
                Remove-Item -Force $Marker -ErrorAction SilentlyContinue
                Add-Content -Path $displayLog -Value "$stamp hop back ok=$ok"
            }
        }
        "reset" {
            $sent = Send-ResetKeys $DisplaySeams
            Add-Content -Path $displayLog -Value "$stamp reset keys sent=$sent"
            # The restart stalls the screens for a moment a few seconds in;
            # within 10 s the app must be alive and its window answering.
            $deadline = (Get-Date).AddSeconds(10)
            Start-Sleep -Seconds 3
            $alive = 0; $answered = 0
            while ((Get-Date) -lt $deadline) {
                $process.Refresh()
                $alive = if ($process.HasExited) { 0 } else { 1 }
                if (-not $alive) { break }
                $answered = if (& $DisplaySeams.Answers $handle) { 1 } else { 0 }
                if ($answered) { break }
                Start-Sleep -Milliseconds 500
            }
            Add-Content -Path $displayLog -Value "$(Get-StampText) reset seen alive=$alive answered=$answered"
        }
    }
}

try {
    # The launcher starts the app as a child Octo.exe; that is the one to watch.
    while (-not $process -and $clock.Elapsed.TotalSeconds -lt 90) {
        $child = Get-CimInstance Win32_Process -Filter "ParentProcessId=$($launcher.Id) AND Name='Octo.exe'" | Select-Object -First 1
        if ($child) { $process = Get-Process -Id $child.ProcessId -ErrorAction SilentlyContinue }
        if (-not $process) { $launcher.Refresh(); if ($launcher.HasExited) { throw "Octo ended before starting" }; Start-Sleep -Milliseconds 200 }
    }
    if (-not $process) { throw "Octo did not start" }
    while ($clock.Elapsed.TotalSeconds -lt 120) {
        $process.Refresh()
        if ($process.MainWindowHandle -ne [IntPtr]::Zero -and [OctoSoak.Win]::IsWindowVisible($process.MainWindowHandle)) { break }
        Start-Sleep -Milliseconds 200
    }
    "pid $($process.Id)", "clock $clockStartMs" | Set-Content -Path $pidFile
    # The graphics card's memory and private bytes every few seconds, beside
    # the minute samples: the 5-minute trims make a square wave the minute
    # samples cannot follow.
    if ($sampleEvery -gt 0) {
        $gpuJob = Start-Job -ArgumentList $process.Id, (Join-Path $out "gpu5s.csv"), $sampleEvery -ScriptBlock {
            param([int]$TargetPid, [string]$File, [int]$EverySeconds)
            $invariant = [Globalization.CultureInfo]::InvariantCulture
            "EpochMs,DedicatedMB,CommittedMB,PrivateMB" | Set-Content -Path $File
            $next = [DateTimeOffset]::Now.ToUnixTimeMilliseconds()
            while ($p = Get-Process -Id $TargetPid -ErrorAction SilentlyContinue) {
                try {
                    $c = Get-Counter -Counter "\GPU Process Memory(pid_$($TargetPid)_*)\Dedicated Usage", "\GPU Process Memory(pid_$($TargetPid)_*)\Total Committed" -ErrorAction Stop
                    $d = ($c.CounterSamples | Where-Object { $_.Path -like '*dedicated usage' } | Measure-Object CookedValue -Sum).Sum
                    $t = ($c.CounterSamples | Where-Object { $_.Path -like '*total committed' } | Measure-Object CookedValue -Sum).Sum
                    $p.Refresh()
                    [string]::Format($invariant, "{0},{1},{2},{3}", [DateTimeOffset]::Now.ToUnixTimeMilliseconds(), [math]::Round($d / 1MB, 1), [math]::Round($t / 1MB, 1), [math]::Round($p.PrivateMemorySize64 / 1MB, 1)) | Add-Content -Path $File
                } catch {}
                $next += $EverySeconds * 1000
                $wait = $next - [DateTimeOffset]::Now.ToUnixTimeMilliseconds()
                if ($wait -gt 0) { Start-Sleep -Milliseconds $wait }
            }
        }
    }
    if ($displayRun) {
        # The guard puts the screens back if this run is killed before it can.
        [void](Start-DisplayGuard $Marker)
        if ($DisplayModeEvery -gt 0) {
            $modeDevice = & $DisplaySeams.PrimaryDevice
            $refused = Test-ModeScreen (& $DisplaySeams.ScreenOf $process.MainWindowHandle) $modeDevice
            if ($refused) { throw $refused }
            $modeStart = & $DisplaySeams.GetMode $modeDevice
            $modePick = Select-OtherMode $modeStart (& $DisplaySeams.GetModes $modeDevice)
            if (-not $modePick) { throw "$modeDevice has no other mode to switch to" }
        }
        New-Item -ItemType File -Force $displayLog | Out-Null
    }
    if ($Minimized) { Start-Sleep -Seconds 20; [void][OctoSoak.Win]::ShowWindow($process.MainWindowHandle, 6) }
    Write-Host "Soak $Label`: pid $($process.Id), art $Art, wash $Wash (moving $WashMotion), lyrics $Lyrics, full player $Full, $Source, $(if ($Minimized) { 'minimized' } else { 'shown' }), $Advance s a song, $Minutes min"

    $shown = $clock.Elapsed.TotalSeconds
    $minimizedLate = $false
    $trayed = $false
    $cycles = 0
    $gateFailed = $false
    $cycleState = New-CycleState @{ tray = $CycleTray; resize = $CycleResize; minimize = $CycleMinimize; sleep = $DisplaySleepEvery; mode = $DisplayModeEvery; hop = $ScreenHopEvery; reset = $DriverResetEvery } 120
    $shotsDue = @($Shots -split ',' | Where-Object { $_.Trim() } | ForEach-Object { [int]$_ } | Sort-Object)
    $csv = Join-Path $out "samples.csv"
    $samples = @()
    $end = $Minutes * 60
    $next = 0
    while ($clock.Elapsed.TotalSeconds -lt $end) {
        # A calibration run ends once the app has written its last step.
        if ($Calibrate -and (Test-Path "$plan.events") -and (Select-String -Path "$plan.events" -Pattern "calib done" -Quiet)) { break }
        if ($clock.Elapsed.TotalSeconds -ge $next) {
            $process.Refresh()
            if ($process.HasExited) { throw "Octo ended during the soak (exit $($process.ExitCode))" }
            $sample = Get-Sample $process.Id ($clock.Elapsed.TotalMinutes)
            $samples += $sample
            $sample | Export-Csv -NoTypeInformation -Append -Path $csv
            $next += $Every
        }
        if ($MinimizeAfter -gt 0 -and -not $minimizedLate -and $clock.Elapsed.TotalMinutes -ge $MinimizeAfter) {
            $process.Refresh()
            [void][OctoSoak.Win]::ShowWindow($process.MainWindowHandle, 6)
            $minimizedLate = $true
        }
        if ($TrayAfter -gt 0 -and -not $trayed -and $clock.Elapsed.TotalMinutes -ge $TrayAfter) {
            $process.Refresh()
            [void]$process.CloseMainWindow()
            $trayed = $true
        }
        # Half of each cycle away (in the tray, minimized or smaller), half
        # shown.
        foreach ($step in @(Step-Cycles $cycleState $clock.Elapsed.TotalSeconds)) {
            $process.Refresh()
            switch ($step.Name) {
                "tray" { if ($step.Away) { [void](Start-Octo "") } else { [void]$process.CloseMainWindow() } }
                "resize" {
                    $w = if ($step.Away) { $Width } else { [int]($Width * 0.7) }
                    $h = if ($step.Away) { $Height } else { [int]($Height * 0.7) }
                    [void][OctoSoak.Win]::SetWindowPos($process.MainWindowHandle, [IntPtr]::Zero, $X, $Y, $w, $h, 0x0014)
                }
                "minimize" { [void][OctoSoak.Win]::ShowWindow($process.MainWindowHandle, $(if ($step.Away) { 9 } else { 6 })) }
                default { Invoke-DisplayStep $step.Name $step.Away }
            }
            $cycles++
        }
        if ($DisplaySleepEvery -gt 0) { Write-OutsideInput $DisplaySeams $displayLog }
        while ($shotsDue.Count -gt 0 -and $clock.Elapsed.TotalSeconds - $shown -ge $shotsDue[0]) {
            $process.Refresh()
            Save-WindowShot $process.MainWindowHandle (Join-Path $out "shot-$($shotsDue[0]).png")
            $shotsDue = @($shotsDue | Select-Object -Skip 1)
        }
        Start-Sleep -Seconds 1
    }
    # A display cycle that is away at the end comes back while the app runs
    # on, so its last step is seen too.
    foreach ($cycle in @($cycleState.Cycles.Values)) {
        if ($cycle.Away -and $cycle.Name -in "sleep", "mode", "hop") {
            Invoke-DisplayStep $cycle.Name $true
            $cycle.Away = $false
            $cycles++
        }
    }
    # A full collection, twice (the first lets the cleaners run), then the
    # memory again.
    $before = Get-Sample $process.Id ($clock.Elapsed.TotalMinutes) "before GC"
    [void](Invoke-Jcmd $process.Id "GC.run")
    Start-Sleep -Seconds 20
    [void](Invoke-Jcmd $process.Id "GC.run")
    Start-Sleep -Seconds 20
    $after = Get-Sample $process.Id ($clock.Elapsed.TotalMinutes) "after GC"
    $before, $after | Export-Csv -NoTypeInformation -Append -Path $csv
    $samples += $before, $after

    # The app closes before the summary, so its log and the 5 s samples are
    # whole when they are read.
    Close-Octo
    if ($gpuJob) { Stop-Job $gpuJob -ErrorAction SilentlyContinue; Remove-Job $gpuJob -Force -ErrorAction SilentlyContinue; $gpuJob = $null }
    $logFound = Copy-AppLog $profileDir $out
    $exitText = if ($appStopped) { "stopped after 15 s" } else { try { "$($process.ExitCode)" } catch { "?" } }

    $regular = @($samples | Where-Object { $_.Note -eq "" })
    $mark = $regular | Where-Object { $_.Minute -ge 15 } | Select-Object -First 1
    $last = $regular[-1]
    $summary = @(
        "Soak $Label ($((Get-Date).ToString('yyyy-MM-dd HH:mm'))): art $Art, wash $Wash (moving $WashMotion), lyrics $Lyrics, full player $Full, $Source, $(if ($Minimized) { 'minimized' } elseif ($MinimizeAfter) { "minimized after $MinimizeAfter min" } else { 'shown' }), $(if ($PauseAfter) { "paused after $PauseAfter min, " })$Advance s a song, $Minutes min, $(if ($cycles) { "$cycles tray or minimize steps, " })JVM extra '$Jvm'",
        "Private MB: start $($regular[0].PrivateMB), 15 min $($mark.PrivateMB), end $($last.PrivateMB), most $(($regular | Measure-Object PrivateMB -Maximum).Maximum), after GC $($after.PrivateMB) (drop $([math]::Round($before.PrivateMB - $after.PrivateMB, 1)))",
        "Growth MB/h from 15 min: private $(Get-Slope $samples 'PrivateMB'), working set $(Get-Slope $samples 'WorkingSetMB'), outside the JVM $(Get-Slope $samples 'OutsideJvmMB'), JVM total $(Get-Slope $samples 'NmtMB'), heap used $(Get-Slope $samples 'HeapUsedMB'), GPU dedicated $(Get-Slope $samples 'GpuDedicatedMB'), GPU committed $(Get-Slope $samples 'GpuCommittedMB'), NVIDIA overlay processes $(Get-Slope $samples 'NvidiaMB')",
        "End: working set $($last.WorkingSetMB), threads $($last.Threads), octo-video threads $($last.VideoThreads), handles $($last.Handles), heap $($last.HeapUsedMB)/$($last.HeapMB), JVM total $($last.NmtMB), outside the JVM $($last.OutsideJvmMB), GPU dedicated $($last.GpuDedicatedMB)",
        "After GC: working set $($after.WorkingSetMB), heap $($after.HeapUsedMB)/$($after.HeapMB), JVM total $($after.NmtMB), outside the JVM $($after.OutsideJvmMB)",
        "Within 300 MB of the 15-minute mark at the end: $([math]::Abs($last.PrivateMB - $mark.PrivateMB) -le 300)"
    )
    $summary += (Measure-ForcedGcs (Get-Content $gcLog -ErrorAction SilentlyContinue)).Text
    $fast = @(Get-FastRows $out)
    if ($fast.Count) {
        $summary += (Test-StepCount $fast).Text + " (for information)"
        $summary += "Private floor: $((Test-PrivateFloor $fast).Text)"
    }
    if ($Gate -eq "stillgpu") { $summary += "Still slope (for information): $((Test-SlopeGate 'still' $samples).Text)" }
    $washVerdict = $null
    if ($logFound) {
        $appLines = @(Read-AppLogLines $out)
        $cheapRows = @(Get-CheapRows $appLines)
        $summary += "Native: $((Test-NativeRise $cheapRows).Text)"
        $summary += "Committed: $((Test-CommittedRise $cheapRows).Text)"
        $fields = @(Get-MemoryLineFields $appLines)
        $summary += "Memory lines: " + (($fields | ForEach-Object { "min=$($_.Minute) wash=$(if ($null -ne $_.Wash) { $_.Wash } else { '-' }) trims=$(if ($null -ne $_.Trims) { $_.Trims } else { '-' })" }) -join "; ")
        $washVerdict = Test-WashEngaged $fields
        $summary += $washVerdict.Text
    } else {
        $summary += "log missing"
    }
    $crashFiles = @(Get-ChildItem -Path $out -Filter "hs_err_*.log" -ErrorAction SilentlyContinue)
    $seen = $null
    if ($displayRun) {
        if ($DisplaySleepEvery -gt 0) { Write-OutsideInput $DisplaySeams $displayLog }
        $seen = Measure-DisplaySeen @(Get-Content $displayLog -ErrorAction SilentlyContinue) @(Read-AppLogLines $out) ($crashFiles.Count -gt 0)
        $summary += $seen.Text
    }
    $summary += "App exit $exitText$(if ($crashFiles.Count) { ", crash file $($crashFiles[0].Name)" })"
    if ($Gate) {
        $verdict = Get-GateVerdict $Gate (Test-Gate $Gate $samples) ([bool]$logFound) $seen ([bool]$ExpectWash) $washVerdict
        $summary += $verdict.Text
        $gateFailed = -not $verdict.Ok
    }
    $summary | Set-Content -Path (Join-Path $out "summary.txt")
    $summary | ForEach-Object { Write-Host $_ }
} finally {
    Close-Octo
    if ($gpuJob) { Stop-Job $gpuJob -ErrorAction SilentlyContinue; Remove-Job $gpuJob -Force -ErrorAction SilentlyContinue }
    if (-not $launcher.WaitForExit(5000)) { Stop-Process -Id $launcher.Id -Force -Confirm:$false -ErrorAction SilentlyContinue }
    if (Test-Path "$plan.events") { Copy-Item "$plan.events" (Join-Path $out "events.log") }
    # An aborted run keeps the app's log too.
    if ($null -eq $logFound) { [void](Copy-AppLog $profileDir $out) }
    if ($displayRun) {
        # Whatever a step left changed goes back, and the monitors are woken.
        [void](Restore-FromMarker $Marker $DisplaySeams)
        if ($DisplaySleepEvery -gt 0) { [void](& $DisplaySeams.MonitorPower $true) }
    }
    if ($DisplaySleepEvery -gt 0) { & $DisplaySeams.WatchInput $false }
    Remove-Item -Force $runFile -ErrorAction SilentlyContinue
    if (-not $Keep) { Remove-Item -Recurse -Force $profileDir -Confirm:$false -ErrorAction SilentlyContinue }
}
if ($gateFailed) { exit 3 }
