# Installs Kinostash on a real Windows and uses it like a person does (mouse, keys, media keys, links clicked elsewhere),
# with pictures of each step in shots/. The lines "CHECK …" say how it went; anything that failed fails the run.
# Usage: drive.ps1 <installer.msi> [-Only open,player,glances,tv,pieces,notices,taskbar,metered,links,opening,uninstall,update,cost,room,frozen,asking,unfinished,damaged]
param([Parameter(Mandatory)] [string] $Msi, [string] $Only = "")
Add-Type -AssemblyName System.Windows.Forms, System.Drawing
Add-Type @"
using System; using System.Runtime.InteropServices; using System.Text; using System.Collections.Generic;
public class W {
  [DllImport("user32.dll")] public static extern bool SetCursorPos(int x, int y);
  [DllImport("user32.dll")] public static extern void mouse_event(int f, int x, int y, int d, int e);
  [DllImport("user32.dll")] public static extern bool SetForegroundWindow(IntPtr h);
  [DllImport("user32.dll")] public static extern IntPtr GetForegroundWindow();
  [DllImport("user32.dll")] public static extern bool GetWindowRect(IntPtr h, out RECT r);
  [DllImport("user32.dll")] public static extern bool GetClientRect(IntPtr h, out RECT r);
  [DllImport("user32.dll")] public static extern bool ClientToScreen(IntPtr h, ref POINT p);
  [DllImport("user32.dll")] public static extern bool MoveWindow(IntPtr h, int x, int y, int w, int hh, bool repaint);
  [DllImport("user32.dll")] public static extern bool ShowWindow(IntPtr h, int how);
  [DllImport("user32.dll")] public static extern bool PostMessage(IntPtr h, int msg, IntPtr w, IntPtr l);
  [DllImport("ntdll.dll")] public static extern int NtSuspendProcess(IntPtr process);
  [StructLayout(LayoutKind.Sequential)] public struct POINT { public int X, Y; }
  // Client-area rectangle in screen coordinates (no borders / title bar).
  public static RECT Client(IntPtr h) { RECT c; GetClientRect(h, out c); var p = new POINT(); ClientToScreen(h, ref p); var r = new RECT(); r.L = p.X; r.T = p.Y; r.R = p.X + c.R; r.B = p.Y + c.B; return r; }
  [DllImport("user32.dll", CharSet = CharSet.Unicode)] public static extern int GetWindowText(IntPtr h, StringBuilder s, int n);
  [DllImport("user32.dll")] public static extern bool IsWindowVisible(IntPtr h);
  public delegate bool EnumProc(IntPtr h, IntPtr p);
  [DllImport("user32.dll")] public static extern bool EnumWindows(EnumProc f, IntPtr p);
  [StructLayout(LayoutKind.Sequential)] public struct RECT { public int L, T, R, B; }
  public static string Title(IntPtr h) { var s = new StringBuilder(256); GetWindowText(h, s, 256); return s.ToString(); }
  static List<IntPtr> All(Func<IntPtr, bool> which) { var l = new List<IntPtr>(); EnumWindows((h, p) => { if (IsWindowVisible(h) && which(h)) l.Add(h); return true; }, IntPtr.Zero); return l; }
  static int Width(IntPtr h) { RECT r; return GetWindowRect(h, out r) ? r.R - r.L : 0; }
  public static List<string> Windows() { var l = new List<string>(); foreach (var h in All(x => Title(x).Length > 0)) { RECT r; GetWindowRect(h, out r); l.Add(Title(h) + " [" + r.L + "," + r.T + " " + (r.R-r.L) + "x" + (r.B-r.T) + "]"); } return l; }
  // The app's own windows: its messages have the same title, but they're small. (One that's minimized is too.)
  public static List<IntPtr> Apps() { return All(h => Title(h).StartsWith("Kinostash") && Width(h) >= 700); }
  public static IntPtr App() { var l = Apps(); return l.Count > 0 ? l[0] : IntPtr.Zero; }
  public static IntPtr Message() { var l = All(h => Title(h) == "Kinostash" && Width(h) > 200 && Width(h) < 700); return l.Count > 0 ? l[0] : IntPtr.Zero; }
  // Windows' own (a notification, the notification centre): the list of windows leaves them out.
  [DllImport("user32.dll", CharSet = CharSet.Unicode)] static extern IntPtr FindWindowEx(IntPtr parent, IntPtr after, string cls, string title);
  public static IntPtr Shell(string title) { return FindWindowEx(IntPtr.Zero, IntPtr.Zero, "Windows.UI.Core.CoreWindow", title); }
  public static IntPtr FindLike(string part) { var l = All(h => Title(h).Contains(part)); return l.Count > 0 ? l[0] : IntPtr.Zero; }
  [DllImport("user32.dll")] public static extern void keybd_event(byte vk, byte scan, int flags, IntPtr extra);
  // A media key: 0xB3 play/pause, 0xB2 stop, 0xB0 next, 0xB1 previous.
  public static void Media(byte vk) { keybd_event(vk, 0, 1, IntPtr.Zero); System.Threading.Thread.Sleep(60); keybd_event(vk, 0, 3, IntPtr.Zero); }
  // Alt and Tab as a person presses them. (All at once, Windows' switcher now and then missed that Alt was let go: it stayed open and took the keys after that.)
  public static void AltTab() { Action<byte, int, int> key = (k, how, ms) => { keybd_event(k, 0, how, IntPtr.Zero); System.Threading.Thread.Sleep(ms); }; key(0x12, 0, 80); key(9, 0, 60); key(9, 2, 250); key(0x12, 2, 0); }
  public static IntPtr Bar() { return FindWindowEx(IntPtr.Zero, IntPtr.Zero, "Shell_TrayWnd", null); }
  public static void RightClick(int x, int y) { SetCursorPos(x, y); System.Threading.Thread.Sleep(400); mouse_event(8,0,0,0,0); System.Threading.Thread.Sleep(80); mouse_event(16,0,0,0,0); }
  public static void Click(int x, int y) { SetCursorPos(x, y); System.Threading.Thread.Sleep(150); mouse_event(2,0,0,0,0); mouse_event(4,0,0,0,0); }
}
"@

New-Item -ItemType Directory shots -Force | Out-Null
$log = "shots\log.txt"
$script:n = 0
$script:failed = @()
$film = "$env:RUNNER_TEMP\uitest.mkv"
$none = [IntPtr]::Zero
$screen = [System.Windows.Forms.Screen]::PrimaryScreen.Bounds
filter Log { $_ | Tee-Object -Append $log }

function Shot($name) {
  $script:n++
  $bmp = New-Object System.Drawing.Bitmap $screen.Width, $screen.Height
  $g = [System.Drawing.Graphics]::FromImage($bmp); $g.CopyFromScreen($screen.Location, [System.Drawing.Point]::Empty, $screen.Size)
  $bmp.Save("shots\{0:D2}-$name.png" -f $script:n); $g.Dispose(); $bmp.Dispose()
  "--- $name | foreground: " + [W]::Title([W]::GetForegroundWindow()) | Log
  ([W]::Windows() | Where-Object { $_ -match "Kinostash|uitest" }) -join "`n" | Log
}
function Key($k) { [System.Windows.Forms.SendKeys]::SendWait($k); Start-Sleep -Milliseconds 2500 }
function Result($what, $ok, $more = "") {
  if (-not $ok) { $script:failed += $what }
  "CHECK $what`: " + $(if ($ok) { "ok" } else { "FAILED" }) + $(if ("$more") { " | $more" }) | Log
}
function Plays { (powercfg /requests | Out-String) -match "Kinostash\.exe" }
function Check($what, $playing) {
  Start-Sleep -Milliseconds 1800
  $is = Plays
  Result $what ($is -eq $playing) ("playing: $is, foreground: " + [W]::Title([W]::GetForegroundWindow()))
  if ($is -ne $playing) { Get-Content "$env:APPDATA\Kinostash\problems.log" -Tail 4 -ErrorAction SilentlyContinue | ForEach-Object { "the app's own log: $_" } | Log }
}
function Until($seconds, $what) { foreach ($s in 1..($seconds * 2)) { if (& $what) { return $true }; Start-Sleep -Milliseconds 500 }; $false }
# The web server with the film in pieces. (Python can take its time to start on a machine that has only just been set up.)
function Start-Pieces {
  $web = Start-Process python -ArgumentList ".github\windows-ui-check\pieces.py `"$env:RUNNER_TEMP\pieces`" 8766" -WindowStyle Hidden -PassThru
  if (-not (Until 60 { try { (Invoke-WebRequest "http://127.0.0.1:8766/film.m3u8" -UseBasicParsing -TimeoutSec 3).StatusCode -eq 200 } catch { $false } })) { "!! the film's server doesn't answer" | Log }
  $web
}
function Stop-App { Get-Process Kinostash -ErrorAction SilentlyContinue | Stop-Process -Force -ErrorAction SilentlyContinue; Start-Sleep 3 }
function Wait-App($seconds = 60) { Until $seconds { [W]::App() -ne $none } }
# Left alone, it has nothing to do: how much of one of the processor's cores it keeps busy, and its memory.
function Rests($where, $most = 0.35) {
  function Used { (Get-Process Kinostash -ErrorAction SilentlyContinue | Measure-Object CPU -Sum).Sum }
  $before = Used; Start-Sleep 12; $share = ((Used) - $before) / 12
  Result "$where`: it comes to rest" ($share -lt $most) ("{0:P0} of a core, {1:N0} MB" -f $share, ((Get-Process Kinostash -ErrorAction SilentlyContinue | Measure-Object WorkingSet64 -Sum).Sum / 1MB))
}
function Hover($c) { [W]::SetCursorPos(($c.L + $c.R) / 2, ($c.T + $c.B) / 2); Start-Sleep -Milliseconds 400; [W]::SetCursorPos(($c.L + $c.R) / 2 + 15, ($c.T + $c.B) / 2 + 10); Start-Sleep 1 }
# Windows' installer, with a log. One that stands still is shown and ended: it once took all the time there was, and nobody could tell why.
function Msi($arguments, $as) {
  $p = Start-Process msiexec -ArgumentList "$arguments /qn /norestart /l*v `"$((Get-Location).Path)\shots\$as.log`"" -PassThru; $p.Handle | Out-Null
  if ($p.WaitForExit(240000)) { if ($p.ExitCode) { "msiexec $arguments says $($p.ExitCode)" | Log }; return }
  Shot "installer-stands-still"
  Get-CimInstance Win32_Process | Where-Object Name -match "msiexec|Kinostash|node|cmd|conhost" | ForEach-Object { "$($_.ProcessId), started by $($_.ParentProcessId) at $($_.CreationDate): $($_.CommandLine)" } | Log
  Get-Content "shots\$as.log" -Tail 25 -ErrorAction SilentlyContinue | Log
  Result "Windows' installer comes to its end" $false $arguments
  $p.Kill(); Start-Sleep 5
}
function Install($more = "", $from = $Msi) { Msi "/i `"$from`" $more" "install" }
function Installed { Get-ItemProperty HKCU:\Software\Microsoft\Windows\CurrentVersion\Uninstall\*, HKLM:\Software\Microsoft\Windows\CurrentVersion\Uninstall\* -ErrorAction SilentlyContinue | Where-Object DisplayName -eq "Kinostash" }
function Uninstall { Stop-App; Installed | ForEach-Object { Msi "/x $($_.PSChildName)" "uninstall" } }
# Not somebody's very first start, so that no greeting is in the way.
function Used-Before($roaming) { New-Item -ItemType Directory -Force "$roaming\Kinostash\prefs" | Out-Null; "done=true" | Set-Content "$roaming\Kinostash\prefs\welcome.properties" }
function Reg($key, $name = "(default)") { (Get-ItemProperty -LiteralPath $key -ErrorAction SilentlyContinue).$name }
# What a click in another program does: that one is in front, and starts it.
function From-Elsewhere($command) {
  "@echo off`r`n$command`r`n" | Set-Content "$env:RUNNER_TEMP\go.cmd" -NoNewline
  if ([W]::FindLike("OtherWindow") -eq $none) { Start-Process cmd.exe -ArgumentList "/k title OtherWindow" -WorkingDirectory $env:RUNNER_TEMP; Start-Sleep 4 }
  [W]::SetForegroundWindow([W]::FindLike("OtherWindow")) | Out-Null; Start-Sleep 1
  Key "go.cmd{ENTER}"
}

# What's in Windows' own windows (a notification, the taskbar), and pressing it.
Add-Type -AssemblyName UIAutomationClient, UIAutomationTypes
function Shell($title) { $h = [W]::Shell($title); if ($h -ne $none) { [System.Windows.Automation.AutomationElement]::FromHandle($h) } }
function Inside($e) { if ($e) { $e.FindAll([System.Windows.Automation.TreeScope]::Descendants, [System.Windows.Automation.Condition]::TrueCondition) } }
function Says($e) { (Inside $e | ForEach-Object { $_.Current.Name } | Where-Object { $_ } | Select-Object -Unique) -join " / " }
function Press($e) { $r = $e.Current.BoundingRectangle; "Pressing '$($e.Current.Name)' at $r" | Log; [W]::Click([int]($r.X + $r.Width / 2), [int]($r.Y + $r.Height / 2)); Start-Sleep 2 }
function Kept-Lists($text) { $u = [Text.Encoding]::GetEncoding(28591); $want = $u.GetString([Text.Encoding]::Unicode.GetBytes($text)); Get-ChildItem "$env:APPDATA\Microsoft\Windows\Recent\CustomDestinations" -ErrorAction SilentlyContinue | Where-Object { $u.GetString([IO.File]::ReadAllBytes($_.FullName)).Contains($want) } }

# Where "Play" is on a title's page, in a window of 1200 x 800.
$play = 182, 300

$parts = [ordered]@{

  # What Kinostash needs besides the film while one plays, is paused, or is out of sight: thread by thread. (Without a name: the
  # player's own, for the film itself. There's no graphics card here, so all drawing is done by the processor, too.)
  cost = {
    function Threads-Now {
      $times = @{}; $names = @{}
      # (The app itself: the one that has the window. Not the one that started it, nor the one that prepares the classes for the next start.)
      foreach ($p in Get-Process Kinostash -ErrorAction SilentlyContinue | Sort-Object WorkingSet64 -Descending | Where-Object { $_.MainWindowHandle -ne 0 -or $_.Threads.Count -gt 25 } | Select-Object -First 1) {
        foreach ($t in $p.Threads) { try { $times[[int]$t.Id] = $t.TotalProcessorTime.TotalMilliseconds } catch {} }
        & "$env:JAVA_HOME\bin\jcmd.exe" $p.Id Thread.print 2>$null | ForEach-Object {
          if ($_ -match '^"([^"]+)".*\bnid=(0x[0-9a-fA-F]+|\d+)') { $names[[int]$(if ($Matches[2] -like "0x*") { [Convert]::ToInt32($Matches[2], 16) } else { $Matches[2] })] = $Matches[1] -replace "[-_ #]*\d+", "" }
        }
      }
      @{ times = $times; names = $names; at = Get-Date }
    }
    function Cost($what, $most) {
      $a = Threads-Now; Start-Sleep 15; $b = Threads-Now; $ms = ($b.at - $a.at).TotalMilliseconds; $by = @{}
      foreach ($id in $b.times.Keys) { $n = $b.names[$id]; if (-not $n) { $n = "(the player's)" }; $by[$n] += ($b.times[$id] - [double]$a.times[$id]) / $ms * 100 }
      $alone = ($b.times.Keys | Where-Object { -not $b.names[$_] } | ForEach-Object { ($b.times[$_] - [double]$a.times[$_]) / $ms * 100 } | Sort-Object -Descending | Select-Object -First 5 | ForEach-Object { "{0:N1}" -f $_ }) -join " "
      $own = ($by.GetEnumerator() | Where-Object { $_.Key -ne "(the player's)" } | Measure-Object Value -Sum).Sum
      $top = ($by.GetEnumerator() | Sort-Object Value -Descending | Where-Object { $_.Value -ge 0.1 } | Select-Object -First 12 | ForEach-Object { "{0} {1:N1}%" -f $_.Key, $_.Value }) -join ", "
      Result "$what`: Kinostash itself has little to do" ($own -lt $most) ("{0:N1}% of a core besides the player's: {1}; the player's threads: {2}" -f $own, $top, $alone)
    }
    Start-Process $exe -ArgumentList "`"$film`""
    Start-Sleep 40; if (-not (Plays)) { throw "The film isn't on (nothing after this counts)" }
    $main = [W]::App(); [W]::MoveWindow($main, 0, 0, 1000, 730, $true) | Out-Null; [W]::SetForegroundWindow($main) | Out-Null
    [W]::SetCursorPos(2, $screen.Height - 2); Start-Sleep 8; Shot "cost-playing"
    Cost "a film, playing" 25
    $c = [W]::Client($main); Hover $c; Cost "with the controls" 40
    [W]::SetCursorPos(2, $screen.Height - 2); [W]::SetForegroundWindow($main) | Out-Null; Key " "; Start-Sleep 5; Check "paused" $false
    Cost "paused" 5
    [W]::ShowWindow($main, 6) | Out-Null; Start-Sleep 4; Cost "paused and minimized" 3
    [W]::ShowWindow($main, 9) | Out-Null; Start-Sleep 2; Key " "; Start-Sleep 3; [W]::ShowWindow($main, 6) | Out-Null; Start-Sleep 4; Cost "playing, minimized" 15
    Stop-App
    Start-Process $exe; Start-Sleep 30; Cost "Home" 5
    Stop-App
  }

  # A real torrent (Big Buck Bunny, free for everybody): on the disk with room for it, in memory with drive C: nearly full. And
  # nothing of it stays there.
  room = {
    $cache = "$env:APPDATA\Kinostash\stremio-server\stremio-cache"; $fill = "$env:SystemDrive\kinostash-fill.bin"
    $bunny = "magnet:?xt=urn:btih:dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c&dn=Big+Buck+Bunny&tr=udp%3A%2F%2Ftracker.opentrackr.org%3A1337%2Fannounce"
    # (Windows only writes down how big a file is once it's closed: until then one has to look into it.)
    function Cached {
      $n = 0; foreach ($f in Get-ChildItem $cache -Recurse -File -ErrorAction SilentlyContinue) { try { $h = [IO.File]::Open($f.FullName, "Open", "Read", "ReadWrite,Delete"); $n += $h.Length; $h.Close() } catch { $n += $f.Length } }
      [math]::Round($n / 1MB)
    }
    function Free { [math]::Round((Get-PSDrive ($env:SystemDrive[0])).Free / 1GB, 1) }
    foreach ($little in $false, $true) {
      $what = if ($little) { "little room" } else { "room enough" }
      if ($little) { fsutil file createnew $fill ([long]((Get-PSDrive ($env:SystemDrive[0])).Free - 9.5GB)) | Log }
      Start-Process $exe -ArgumentList "`"$bunny`""; Wait-App | Out-Null; Start-Sleep 25
      $main = [W]::App(); [W]::MoveWindow($main, 0, 0, 1200, 800, $true) | Out-Null; [W]::SetForegroundWindow($main) | Out-Null; Start-Sleep 3
      Shot "torrent-$little-page"
      $c = [W]::Client($main); [W]::Click($c.L + $play[0], $c.T + $play[1])
      $began = Get-Date; $plays = Until 90 { Plays }; $after = ((Get-Date) - $began).TotalSeconds; Start-Sleep 25; Shot "torrent-$little-plays"
      Result "$what`: the torrent plays" $plays ("after {0:N0} s; {1} MB on the disk, {2} GB free" -f $after, (Cached), (Free))
      if ($plays) { Result "$what`: where it's kept" ($(if ($little) { (Cached) -lt 5 } else { (Cached) -gt 20 })) "$(Cached) MB on the disk" }
      Get-Content "$env:APPDATA\Kinostash\stremio-server\server.log" -Tail 6 -ErrorAction SilentlyContinue | ForEach-Object { "server: $_" } | Log
      [W]::PostMessage($main, 0x10, $none, $none) | Out-Null; Until 20 { -not (Get-Process Kinostash -ErrorAction SilentlyContinue) } | Out-Null; Start-Sleep 1
      Result "$what`: what stays once it's closed" ($(if ($little) { (Cached) -eq 0 } else { (Cached) -lt 2100 })) "$(Cached) MB on the disk"
      Stop-App
    }
    Remove-Item $fill -Force -ErrorAction SilentlyContinue
  }

  # A film is watched a few seconds after its download began: it plays from what's there, the download finishes meanwhile, and gets its
  # name although the player is still reading it (Windows doesn't let everybody do that).
  unfinished = {
    $bunny = "magnet:?xt=urn:btih:dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c&dn=Big+Buck+Bunny&tr=udp%3A%2F%2Ftracker.opentrackr.org%3A1337%2Fannounce"
    function Kept { $f = Get-ChildItem "$env:APPDATA\Kinostash" -Recurse -Filter offline_downloads.json -ErrorAction SilentlyContinue | Select-Object -First 1; if ($f) { try { [IO.File]::ReadAllText($f.FullName) | ConvertFrom-Json | Select-Object -Last 1 } catch {} } }
    function Look { $b = New-Object Drawing.Bitmap 1000, 560; $g = [Drawing.Graphics]::FromImage($b); $g.CopyFromScreen(100, 120, 0, 0, $b.Size); $g.Dispose(); $l = foreach ($x in 0..24) { foreach ($y in 0..13) { $c = $b.GetPixel($x * 40, $y * 40); $c.R + $c.G + $c.B } }; $b.Dispose(); ,$l }
    function Moves { $a = Look; Start-Sleep -Milliseconds 700; $b = Look; $n = 0; for ($i = 0; $i -lt $a.Count; $i++) { if ([math]::Abs($a[$i] - $b[$i]) -gt 12) { $n++ } }; $n -gt 20 }
    Start-Process $exe -ArgumentList "`"$bunny`""; Wait-App | Out-Null; Start-Sleep 25
    $main = [W]::App(); [W]::MoveWindow($main, 0, 0, 1200, 800, $true) | Out-Null; [W]::SetForegroundWindow($main) | Out-Null; Start-Sleep 3
    $c = [W]::Client($main); [W]::Click($c.L + 905, $c.T + 155); Start-Sleep 9; Shot "downloading"; $d = Kept; "The download: $($d.status), $([math]::Round($d.bytesDone / 1MB)) of $([math]::Round($d.bytesTotal / 1MB)) MB" | Log
    [W]::Click($c.L + $play[0], $c.T + $play[1]); $began = Get-Date; $plays = Until 60 { Plays }; $after = ((Get-Date) - $began).TotalSeconds; $d = Kept
    Result "it plays" $plays ("after {0:N1} s; the download has {1} of {2} MB, {3}" -f $after, [math]::Round($d.bytesDone / 1MB), [math]::Round($d.bytesTotal / 1MB), $d.status)
    Start-Sleep 8; Result "its picture moves" (Until 20 { Moves }); [W]::SetCursorPos(500, 600) | Out-Null; [W]::mouse_event(1, 5, 5, 0, 0); Start-Sleep 1; Shot "watching-it"
    $done = Until 300 { (Kept).status -eq "COMPLETED" }; $d = Kept; Result "it's downloaded while it plays" $done "$($d.status) $($d.error) $($d.filePath)"
    # (What's missing, and whether it comes once nobody watches any more: enough to find out why.)
    function Missing { $f = Get-ChildItem "$env:USERPROFILE\Videos\Kinostash" -Recurse -Filter download.segments -ErrorAction SilentlyContinue | Select-Object -First 1; if ($f) { $s = [IO.File]::ReadAllText($f.FullName) | ConvertFrom-Json; ($s.ranges | Where-Object { $_[0] + $_[2] -le $_[1] } | ForEach-Object { "$([math]::Round(($_[0] + $_[2]) / 1KB))..$([math]::Round($_[1] / 1KB))" }) -join ", " } }
    if (-not $done) {
      Shot "stands-still"; "It has $($d.bytesDone) of $($d.bytesTotal) bytes, these KB are missing: $(Missing)" | Log
      Get-Content "$env:APPDATA\Kinostash\problems.log" -Tail 12 -ErrorAction SilentlyContinue | ForEach-Object { "the app's own log: $_" } | Log
      Get-Content "$env:APPDATA\Kinostash\stremio-server\server.log" -Tail 12 -ErrorAction SilentlyContinue | ForEach-Object { "server: $($_ -replace '[?&]tr=\S*', '?…')" } | Log
      [W]::SetForegroundWindow($main) | Out-Null; Start-Sleep 1; Key "{ESC}"; "With the player closed it comes to its end: $(Until 60 { (Kept).status -eq "COMPLETED" })" | Log
    }
    Start-Sleep 4; Result "and plays on" ((Until 20 { Moves }) -and (Plays)); Shot "still-watching"
    if ($d.filePath) { $sum = (Get-FileHash -Algorithm SHA1 -LiteralPath $d.filePath).Hash; Result "it's the right file" ($sum -eq "18CD76F6A91B799E7170B0EF51FAC0CF6BB6882B") $sum }
    [W]::PostMessage($main, 0x10, $none, $none) | Out-Null; Until 20 { -not (Get-Process Kinostash -ErrorAction SilentlyContinue) } | Out-Null; Start-Sleep 2
    if ($d.filePath) { "In its folder: $((Get-ChildItem (Split-Path $d.filePath) -ErrorAction SilentlyContinue | ForEach-Object { "$($_.Name) $([math]::Round($_.Length / 1MB)) MB" }) -join ', ')" | Log }
    Stop-App
    # (The parts after this one stream the same film: it would be played from here, or go on being downloaded beside them.)
    if ($d.filePath) { Remove-Item (Split-Path $d.filePath) -Recurse -Force -ErrorAction SilentlyContinue }
    if (-not $done) { Get-ChildItem "$env:APPDATA\Kinostash" -Recurse -Filter offline_downloads.json -ErrorAction SilentlyContinue | Remove-Item -Force -ErrorAction SilentlyContinue; Remove-Item "$env:USERPROFILE\Videos\Kinostash\*" -Recurse -Force -ErrorAction SilentlyContinue }
  }

  # A finished download that turns out to be damaged, as those up to 1.32.0 can be: it plays, and it's put right meanwhile, although VLC has the
  # file open. Then one that's as good as gone from a certain place on: that's not the end of the film. (Big Buck Bunny again, free for everybody.)
  damaged = {
    $bunny = "magnet:?xt=urn:btih:dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c&dn=Big+Buck+Bunny&tr=udp%3A%2F%2Ftracker.opentrackr.org%3A1337%2Fannounce"; $right = "18CD76F6A91B799E7170B0EF51FAC0CF6BB6882B"
    function List { Get-ChildItem "$env:APPDATA\Kinostash" -Recurse -Filter offline_downloads.json -ErrorAction SilentlyContinue | Select-Object -First 1 }
    function Kept { $f = List; if ($f) { try { [IO.File]::ReadAllText($f.FullName) | ConvertFrom-Json | Select-Object -Last 1 } catch {} } }
    function Sum { (Get-FileHash -Algorithm SHA1 -LiteralPath (Kept).filePath).Hash }
    # Something else in the file from here to there (in shares of it), and nobody has ever compared it with anything.
    function Damage($from, $to) {
      Stop-App; $path = (Kept).filePath; $s = [IO.File]::Open($path, "Open", "Write"); $r = New-Object Random 7; $b = New-Object byte[] 1MB
      $s.Position = [long]($s.Length * $from); $end = [long]($s.Length * $to)
      while ($s.Position -lt $end) { $r.NextBytes($b); $s.Write($b, 0, [int][math]::Min($b.Length, $end - $s.Position)) }
      $s.Close(); Remove-Item "$(Split-Path $path)\checksums" -ErrorAction SilentlyContinue
      $f = (List).FullName; $all = [IO.File]::ReadAllText($f) | ConvertFrom-Json
      $all | ForEach-Object { $_.PSObject.Properties.Remove("damaged"); $_.PSObject.Properties.Remove("repair") }
      [IO.File]::WriteAllText($f, (ConvertTo-Json -InputObject @($all | ForEach-Object { $_ }) -Depth 20)); Result "(it's damaged now)" ((Sum) -ne $right)
    }
    function Open-Page { Start-Process $exe -ArgumentList "`"$bunny`""; Wait-App | Out-Null; Start-Sleep 25; $m = [W]::App(); [W]::MoveWindow($m, 0, 0, 1200, 800, $true) | Out-Null; [W]::SetForegroundWindow($m) | Out-Null; Start-Sleep 3; $m }
    # (The file is only looked into once the app says that it's done: Windows wouldn't let the app write to it meanwhile.)
    # (A new download that came out right only has its checksums beside it; an old one is marked once it has been compared.)
    function Is-Right($what, $seconds, $old = $true) {
      $done = Until $seconds { $d = Kept; -not $d.repair -and ($d.damaged -eq -1 -or (-not $old -and (Test-Path "$(Split-Path $d.filePath)\checksums"))) }; $d = Kept; Start-Sleep 2; $sum = Sum
      Result $what ($done -and $sum -eq $right) "damaged: $($d.damaged), being repaired: $($d.repair), $($d.error) $sum"
      if (-not $done -or $sum -ne $right) {
        "beside it: $((Get-ChildItem (Split-Path $d.filePath) | ForEach-Object { "$($_.Name) $($_.Length)" }) -join ', '); the server told of: $((Get-ChildItem "$env:APPDATA\Kinostash\stremio-server\torrents" -ErrorAction SilentlyContinue).Name -join ', '); $([math]::Round((Get-PSDrive C).Free / 1GB)) GB free" | Log
        Get-Content "$env:APPDATA\Kinostash\problems.log" -Tail 12 -ErrorAction SilentlyContinue | ForEach-Object { "the app's own log: $_" } | Log
        Get-Content "$env:APPDATA\Kinostash\stremio-server\server.log" -Tail 12 -ErrorAction SilentlyContinue | ForEach-Object { "server: $($_ -replace '[?&]tr=\S*', '?…')" } | Log
      }
    }
    # (Another part may have downloaded the same film before.)
    Stop-App; List | Remove-Item -Force -ErrorAction SilentlyContinue
    $main = Open-Page; $c = [W]::Client($main); [W]::Click($c.L + 905, $c.T + 155)
    Result "it's downloaded" (Until 300 { (Kept).status -eq "COMPLETED" }); Is-Right "and all of it is right" 60 $false
    Damage 0.5 0.51; $main = Open-Page; $c = [W]::Client($main); [W]::Click($c.L + $play[0], $c.T + $play[1]); Result "a damaged one plays" (Until 60 { Plays }); Shot "damaged-plays"
    Is-Right "it's put right while it plays" 180; Result "and plays on" (Plays); Shot "damaged-repaired"
    Damage 0.02 1.0; $main = Open-Page; $c = [W]::Client($main); [W]::Click($c.L + $play[0], $c.T + $play[1]); Start-Sleep 12; Shot "as-good-as-gone"
    Is-Right "one that's as good as gone is put right, too" 420; Result "and plays by itself then" (Until 30 { Plays }); Shot "as-good-as-gone-repaired"
    $folder = Split-Path (Kept).filePath; Stop-App; Remove-Item $folder -Recurse -Force -ErrorAction SilentlyContinue
  }

  # What it takes to ask the streaming server something: the ones Kinostash asks, and what they start.
  asking = {
    Start-Process $exe -ArgumentList "`"magnet:?xt=urn:btih:dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c&dn=Big+Buck+Bunny`""; Wait-App | Out-Null; Start-Sleep 25
    $at = "http://127.0.0.1:11470"
    # (Windows' newest versions come without it, those before with it.)
    "wmic: $((Add-WindowsCapability -Online -Name "WMIC~~~~" -ErrorAction SilentlyContinue | Out-String).Trim() -replace '\s+', ' ')" | Log
    foreach ($q in "/heartbeat", "/settings", "/stats.json", "/settings", "/heartbeat") {
      $times = foreach ($n in 1..8) { [math]::Round((Measure-Command { try { Invoke-WebRequest "$at$q" -UseBasicParsing -TimeoutSec 20 | Out-Null } catch { "$q`: $_" | Log } }).TotalMilliseconds) }
      "GET $q takes $($times -join ', ') ms" | Log
    }
    "wmic by itself: $([math]::Round((Measure-Command { cmd /c "wmic logicaldisk where drivetype=3 get caption" }).TotalMilliseconds)) ms; it says: $((cmd /c "wmic logicaldisk where drivetype=3 get caption 2>&1" | Out-String).Trim() -replace '\s+', ' ')" | Log
    # Which programs come and go while a question is answered?
    $seen = @{}; $job = Start-Job { 1..6 | ForEach-Object { try { Invoke-WebRequest "http://127.0.0.1:11470/settings" -UseBasicParsing | Out-Null } catch {}; Start-Sleep -Milliseconds 200 } }
    $end = (Get-Date).AddSeconds(9); while ((Get-Date) -lt $end) { Get-CimInstance Win32_Process -Filter "Name='WMIC.exe' OR Name='cmd.exe'" | ForEach-Object { $seen["$($_.Name) $($_.CommandLine)".Substring(0, [math]::Min(110, "$($_.Name) $($_.CommandLine)".Length))] = 1 } }
    $job | Remove-Job -Force; "Programs seen meanwhile: $($seen.Keys -join ' | ')" | Log
    Stop-App
  }

  # The streaming server stops answering in the middle of a film: another one's started, and the film goes on by itself.
  frozen = {
    $bunny = "magnet:?xt=urn:btih:dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c&dn=Big+Buck+Bunny&tr=udp%3A%2F%2Ftracker.opentrackr.org%3A1337%2Fannounce"
    function Server { Get-Process node -ErrorAction SilentlyContinue | Where-Object { $_.Path -like "*Kinostash*" -and $_.Id -ne $script:froze } }
    function Look { $b = New-Object Drawing.Bitmap 1000, 560; $g = [Drawing.Graphics]::FromImage($b); $g.CopyFromScreen(100, 120, 0, 0, $b.Size); $g.Dispose(); $l = foreach ($x in 0..24) { foreach ($y in 0..13) { $c = $b.GetPixel($x * 40, $y * 40); $c.R + $c.G + $c.B } }; $b.Dispose(); ,$l }
    # The picture moves: many dots of it are others a moment later.
    function Moves { $a = Look; Start-Sleep -Milliseconds 700; $b = Look; $n = 0; for ($i = 0; $i -lt $a.Count; $i++) { if ([math]::Abs($a[$i] - $b[$i]) -gt 12) { $n++ } }; $n -gt 20 }
    $script:froze = 0
    Start-Process $exe -ArgumentList "`"$bunny`""; Wait-App | Out-Null; Start-Sleep 25
    $main = [W]::App(); [W]::MoveWindow($main, 0, 0, 1200, 800, $true) | Out-Null; [W]::SetForegroundWindow($main) | Out-Null; Start-Sleep 3
    $c = [W]::Client($main); [W]::Click($c.L + $play[0], $c.T + $play[1])
    Result "the torrent plays" (Until 90 { Plays }); Start-Sleep 20
    Result "its picture moves" (Until 20 { Moves })
    foreach ($time in 1..2) {
      $node = Server | Select-Object -First 1; $script:froze = $node.Id; "Freezing $($node.Id) ($($node.Path)): $([W]::NtSuspendProcess($node.Handle))" | Log; $began = Get-Date
      $new = Until 60 { Server }; $after = ((Get-Date) - $began).TotalSeconds; Shot "frozen-$time"
      Result "frozen, time $time`: another server's started" $new ("after {0:N0} s" -f $after)
      # (What the player asked the new one, and whom it's connected to.)
      foreach ($look in 1..3) {
        $said = Get-Content "$env:APPDATA\Kinostash\stremio-server\server.log" -ErrorAction SilentlyContinue | Where-Object { $_ -notmatch "heartbeat|stats.json" } | ForEach-Object { $_ -replace "[?&]tr=tracker\S*", "?…" }
        "after $([int]((Get-Date) - $began).TotalSeconds) s, the new one's log: $(($said | Select-Object -Last 12) -join ' / ')" | Log
        "connections: $((Get-NetTCPConnection -ErrorAction SilentlyContinue | Where-Object { $_.RemotePort -in 11470..11474 -or $_.LocalPort -in 11470..11474 } | ForEach-Object { "$($_.LocalPort)>$($_.RemotePort) $($_.State) $((Get-Process -Id $_.OwningProcess -ErrorAction SilentlyContinue).Name)" }) -join '; ')" | Log
        Start-Sleep 2
      }
      $moves = Until 30 { (Moves) -and (Plays) }; $on = ((Get-Date) - $began).TotalSeconds; Shot "goes-on-$time"
      Result "frozen, time $time`: the film goes on" $moves ("{0:N0} s after it froze" -f $on)
      Result "frozen, time $time`: the stuck one is gone" (-not (Get-Process -Id $node.Id -ErrorAction SilentlyContinue))
      Start-Sleep 8
    }
    # Something else fills the drive: the film goes on from memory, and what's on the drive is gone.
    $cache = "$env:APPDATA\Kinostash\stremio-server\stremio-cache"; $fill = "$env:SystemDrive\kinostash-fill.bin"
    function Cached { $n = 0; foreach ($f in Get-ChildItem $cache -Recurse -File -ErrorAction SilentlyContinue) { try { $h = [IO.File]::Open($f.FullName, "Open", "Read", "ReadWrite,Delete"); $n += $h.Length; $h.Close() } catch { $n += $f.Length } }; [math]::Round($n / 1MB) }
    "$(Cached) MB of the film on the drive" | Log; fsutil file createnew $fill ([long]((Get-PSDrive ($env:SystemDrive[0])).Free - 1.2GB)) | Log; $began = Get-Date
    $gone = Until 40 { (Cached) -lt 5 }; Result "the drive fills up: the film goes to memory" $gone ("{0} MB on the drive after {1:N0} s" -f (Cached), ((Get-Date) - $began).TotalSeconds)
    Start-Sleep 2; $moves = Until 60 { (Moves) -and (Plays) }; $on = ((Get-Date) - $began).TotalSeconds; Shot "goes-on-from-memory"
    Result "the drive fills up: the film goes on" $moves ("{0:N0} s after it did" -f $on)
    Start-Sleep 10; Result "the drive fills up: and stays on" (Until 10 { (Moves) -and (Plays) }) "$(Cached) MB on the drive"
    Remove-Item $fill -Force -ErrorAction SilentlyContinue
    [W]::PostMessage($main, 0x10, $none, $none) | Out-Null; Until 20 { -not (Get-Process Kinostash -ErrorAction SilentlyContinue) } | Out-Null; Start-Sleep 4
    Result "closed: no server is left" (-not (Get-Process node -ErrorAction SilentlyContinue | Where-Object { $_.Path -like "*Kinostash*" }))
  }

  # Opened with a film, again and again: the window comes and stays, and the film plays. (1.10.0 could close its
  # window right then and play on without one.) Every other time the computer is busy with other things.
  open = {
    foreach ($i in 1..8) {
      $busy = @(); if ($i % 2 -eq 0) { 1..4 | ForEach-Object { $busy += Start-Process pwsh -ArgumentList '-NoProfile -Command "$t = Get-Date; while (((Get-Date) - $t).TotalSeconds -lt 40) {}"' -WindowStyle Hidden -PassThru } }
      Start-Process $exe -ArgumentList "`"$film`""
      Wait-App | Out-Null; Start-Sleep 6
      $there = [W]::App() -ne $none; $plays = Plays
      if (-not ($there -and $plays)) { Shot "opened-$i" }
      Result "opened with a film, time $i" ($there -and $plays) "window: $there, plays: $plays"
      $busy | Stop-Process -Force -ErrorAction SilentlyContinue
      Stop-App
    }
  }

  # The mouse over the seek bar: what the film shows there, above it. A click goes there.
  glances = {
    # How much of a part of the screen isn't what it was (0 to 1), and that part as it is now.
    function Part($x, $y, $w, $h) { $b = New-Object System.Drawing.Bitmap $w, $h; $g = [System.Drawing.Graphics]::FromImage($b); $g.CopyFromScreen($x, $y, 0, 0, $b.Size); $g.Dispose(); $b }
    function New-Share($a, $b) {
      $n = 0; $all = 0
      for ($i = 0; $i -lt $a.Width; $i += 5) { for ($j = 0; $j -lt $a.Height; $j += 5) { $p = $a.GetPixel($i, $j); $q = $b.GetPixel($i, $j); $all++; if ([Math]::Abs($p.R - $q.R) + [Math]::Abs($p.G - $q.G) + [Math]::Abs($p.B - $q.B) -gt 90) { $n++ } } }
      $n / $all
    }
    $dll = Get-ChildItem (Split-Path $exe) -Recurse -Filter decoders.dll | Select-Object -First 1
    Result "what decodes them came with the app" ($null -ne $dll) $(if ($dll) { "$($dll.FullName), {0:N1} MB" -f ($dll.Length / 1MB) })
    Start-Process $exe -ArgumentList "`"$film`""
    if (-not (Wait-App) -or -not (Until 60 { Plays })) { throw "The film isn't on (nothing after this counts)" }
    Start-Sleep 5; $main = [W]::App(); [W]::MoveWindow($main, 0, 0, 1000, 730, $true) | Out-Null; [W]::SetForegroundWindow($main) | Out-Null; Start-Sleep 4
    Key " "; Check "paused" $false
    $c = [W]::Client($main); $y = $c.B - 38; $w = $c.R - $c.L; $x = $c.L + [int]($w * 0.5)
    [W]::SetCursorPos($c.L + 200, $c.T + 200); Start-Sleep 1; [W]::SetCursorPos($c.L + 230, $c.T + 210); Start-Sleep 1
    $before = Part ($x - 85) ($y - 130) 170 85; $middle = Part ($c.L + 60) ($c.T + 100) ($w - 120) 150; Shot "before-the-bar"
    $began = Get-Date; [W]::SetCursorPos($x - 30, $y); Start-Sleep -Milliseconds 80; [W]::SetCursorPos($x, $y)
    $there = Until 10 { (New-Share $before (Part ($x - 85) ($y - 130) 170 85)) -gt 0.5 }
    Result "the mouse on the bar shows what's there" $there ("{0:P0} of the place above it is new, after {1:N1} s" -f (New-Share $before (Part ($x - 85) ($y - 130) 170 85)), ((Get-Date) - $began).TotalSeconds); Shot "over-the-bar"
    Result "the film stays where it is" ((New-Share $middle (Part ($c.L + 60) ($c.T + 100) ($w - 120) 150)) -lt 0.02)
    foreach ($k in 1..12) { [W]::SetCursorPos($x + $k * 14, $y); Start-Sleep -Milliseconds 60 }; Start-Sleep 1; Shot "further-along"
    [W]::SetCursorPos($c.L + 200, $c.T + 200); Start-Sleep 1
    Result "away from the bar it's gone" ((New-Share $before (Part ($x - 85) ($y - 130) 170 85)) -lt 0.05)
    [W]::Click($x, $y); Start-Sleep 3; [W]::SetCursorPos($c.L + 200, $c.T + 200); Start-Sleep 1; Shot "after-the-click"
    Result "a click goes there" ((New-Share $middle (Part ($c.L + 60) ($c.T + 100) ($w - 120) 150)) -gt 0.02)
    Get-Content "$env:APPDATA\Kinostash\problems.log" -Tail 4 -ErrorAction SilentlyContinue | ForEach-Object { "the app's own log: $_" } | Log
  }

  player = {
    Start-Process $exe -ArgumentList "`"$film`""
    Start-Sleep 40
    $main = [W]::App()
    [W]::MoveWindow($main, 0, 0, 1000, 730, $true) | Out-Null; Start-Sleep 2
    [W]::SetForegroundWindow($main) | Out-Null; Start-Sleep 1
    $c = [W]::Client($main)
    "Client: $($c.L),$($c.T) - $($c.R),$($c.B)" | Log
    Hover $c; Shot "playing-in-window"
    "--- powercfg /requests while playing:" | Log
    powercfg /requests | Out-String | Log
    if (-not (Plays)) { throw "The film isn't on (nothing after this counts)" }
    # Fullscreen button: right-most icon of the player's top bar (8px padding + 48px button, centred 28px down).
    [W]::Click($c.R - 32, $c.T + 28); Start-Sleep 3
    Shot "after-fullscreen-button"
    # Leave via the same button, now at the screen's top-right.
    [W]::SetCursorPos($screen.Width / 2, $screen.Height / 2); Start-Sleep -Milliseconds 400; [W]::SetCursorPos($screen.Width / 2 + 15, $screen.Height / 2); Start-Sleep 1
    [W]::Click($screen.Width - 32, 28); Start-Sleep 3
    Shot "after-exit-button"
    # F, Alt-Tab away and back, then Esc.
    [W]::SetForegroundWindow($main) | Out-Null; Start-Sleep 1
    Key "f"; Shot "after-F"
    [W]::AltTab(); Start-Sleep 3; Shot "after-alt-tab-away"
    [W]::AltTab(); Start-Sleep 3; Shot "after-alt-tab-back"
    if ([W]::Title([W]::GetForegroundWindow()) -eq "Task Switching") { "Windows' switcher stayed open: closing it" | Log; [W]::keybd_event(0x12, 0, 2, $none); Key "{ENTER}"; [W]::SetForegroundWindow($main) | Out-Null; Start-Sleep 1 }
    Key "{ESC}"; Shot "after-esc"
    # Mute: speaker icon left of the volume slider (16px padding + 120px slider + 24px half button), 32px up.
    [W]::SetForegroundWindow($main) | Out-Null; Start-Sleep 1
    Hover $c; [W]::Click($c.R - 160, $c.B - 32); Start-Sleep 2
    Hover $c; Shot "after-mute"
    Start-Sleep 4; Hover $c; Shot "mute-still-playing"
    [W]::SetForegroundWindow($main) | Out-Null; Start-Sleep 1
    Key " "; Start-Sleep 2; Hover $c; Shot "after-pause-space"
    "--- powercfg /requests after pausing (Space, right after clicking Mute):" | Log
    powercfg /requests | Out-String | Log
    Check "paused with Space" $false
    [W]::Media(0xB3); Check "the play key plays it, with the player in front" $true
    # The keys count with another window in front too, as long as the film is on (or was paused by the key itself).
    Start-Process cmd.exe -ArgumentList "/k title OtherWindow" -WorkingDirectory $env:RUNNER_TEMP; Start-Sleep 4
    [W]::SetForegroundWindow([W]::FindLike("OtherWindow")) | Out-Null; Start-Sleep 1
    Shot "another-window"
    [W]::Media(0xB3); Check "the play key pauses it from another window" $false
    [W]::Media(0xB3); Check "and plays it again" $true
    [W]::Media(0xB2); Check "the stop key pauses it" $false
    [W]::Media(0xB3); Check "the play key after that" $true
    [W]::SetForegroundWindow($main) | Out-Null; Start-Sleep 1
    Hover $c; Shot "after-media-keys"
    [W]::Media(0xB0); [W]::Media(0xB0); Start-Sleep 1; Hover $c; Shot "two-jumps-forward-with-next"
    # A double click in the middle: full screen, and the film plays on.
    $x = [int](($c.L + $c.R) / 2); $y = [int]($c.T + ($c.B - $c.T) / 4)
    [W]::Click($x, $y); [W]::Click($x, $y); Start-Sleep 3
    Shot "after-double-click"
    Check "a double click doesn't pause it" $true
    Key "{ESC}"
    # Paused by hand, then another window: the keys belong to other apps again.
    [W]::SetForegroundWindow($main) | Out-Null; Start-Sleep 1
    Key " "; Check "paused with Space again" $false
    [W]::SetForegroundWindow([W]::FindLike("OtherWindow")) | Out-Null; Start-Sleep 2
    [W]::Media(0xB3); Check "the play key is left to other apps" $false
    Shot "end"
  }

  # A TV in the network without an app on it (.github/android-ui-check/tv.py, on this machine): the film goes on there from the player,
  # Windows stays awake for it, and it stops when Kinostash is closed.
  tv = {
    $env:PATH += ";C:\ProgramData\chocolatey\bin"
    $tv = Start-Process python -ArgumentList ".github\android-ui-check\tv.py" -WindowStyle Hidden -PassThru
    function Tv { try { (Invoke-WebRequest "http://127.0.0.1:8767/state" -UseBasicParsing -TimeoutSec 3).Content | ConvertFrom-Json } catch { $null } }
    if (-not (Until 60 { (Tv) -ne $null })) { throw "The TV for this check isn't there" }
    Start-Process $exe -ArgumentList "`"$film`""
    if (-not (Wait-App) -or -not (Until 60 { Plays })) { throw "The film isn't on (nothing after this counts)" }
    Start-Sleep 5; $main = [W]::App(); [W]::MoveWindow($main, 0, 0, 1000, 730, $true) | Out-Null; [W]::SetForegroundWindow($main) | Out-Null; Start-Sleep 12
    $c = [W]::Client($main); Hover $c; Shot "tv-the-player"
    # (A part before this one may have left it anywhere.)
    $was = ((Get-Content "$env:APPDATA\Kinostash\watch_history.json" -Raw) | ConvertFrom-Json | Sort-Object updatedAt | Select-Object -Last 1).positionMs / 1000
    # (The third of the player's buttons from the right.)
    [W]::Click($c.R - 128, $c.T + 28); Start-Sleep 7; Shot "tv-which"
    [W]::Click([int](($c.L + $c.R) / 2) - 60, [int](($c.T + $c.B) / 2) - 13)
    $on = Until 40 { (Tv).state -eq "PLAYING" }; Start-Sleep 3; Shot "tv-remote"; $t = Tv
    Result "the film goes on on the TV" $on ("$($t.state) at {0:N0} s of {1:N0}, told: $($t.told -join ', '), $($t.trouble)" -f $t.at, $t.length)
    if ($on) {
      Result "from where it was" ($t.at -gt 10 -and [Math]::Abs($t.at - $was) -lt 45) ("{0:N0} s here, {1:N0} s there" -f $was, $t.at)
      $keeps = powercfg /requests | Out-String; Result "Windows stays awake for it, its screen needn't" ($keeps -match "(?s)SYSTEM:\s+\[PROCESS\][^\r\n]*Kinostash" -and $keeps -notmatch "(?s)DISPLAY:\s+\[PROCESS\][^\r\n]*Kinostash") ($keeps -replace "\s+", " ")
      Start-Sleep 15; $u = Tv; Result "it goes on" ($u.state -eq "PLAYING" -and $u.at -gt $t.at + 12) ("{0:N0} -> {1:N0} s" -f $t.at, $u.at); Shot "tv-later"
      [W]::PostMessage($main, 0x10, $none, $none) | Out-Null
      Result "the TV stops when Kinostash is closed" (Until 15 { (Tv).state -eq "STOPPED" }) "$((Tv).state)"
    }
    Get-Content "$env:APPDATA\Kinostash\problems.log" -Tail 6 -ErrorAction SilentlyContinue | ForEach-Object { "the app's own log: $_" } | Log
    $tv | Stop-Process -Force -ErrorAction SilentlyContinue
  }

  # A film that comes in pieces (HLS), and a channel that never ends: played by the VLC that comes with the app.
  pieces = {
    $web = Start-Pieces
    foreach ($what in "film.m3u8", "channel") {
      Stop-App
      Start-Process $exe -ArgumentList "http://127.0.0.1:8766/$what"
      Wait-App | Out-Null; Start-Sleep 15
      $main = [W]::App(); [W]::MoveWindow($main, 0, 0, 1000, 730, $true) | Out-Null; [W]::SetForegroundWindow($main) | Out-Null; Start-Sleep 2
      $c = [W]::Client($main)
      Check "in pieces: $what plays" $true
      Hover $c; Shot "in-pieces-$what"
      [W]::Media(0xB3); Check "$what paused" $false
      Start-Sleep 30
      [W]::Media(0xB3); Start-Sleep 6; Check "$what goes on" $true
      Hover $c; Shot "in-pieces-$what-later"
    }
    $web | Stop-Process -Force -ErrorAction SilentlyContinue
  }

  # A download that's done while another program is in front: Windows says so, and a click on that leads to it.
  notices = {
    Stop-App
    # Win+N: the notification centre comes, or goes.
    function Centre { [W]::keybd_event(0x5B, 0, 0, $none); [W]::keybd_event(0x4E, 0, 0, $none); [W]::keybd_event(0x4E, 0, 2, $none); [W]::keybd_event(0x5B, 0, 2, $none); Start-Sleep 3; Shell "Notification Center" }

    # This Windows starts out as "do not disturb", and shows none then. That button is the one that's selected as the centre opens.
    "The notification centre: $(Says (Centre))" | Log
    Shot "do-not-disturb"
    Key " "
    Shot "disturb-me"
    "And now: $(Says (Shell "Notification Center"))" | Log
    Centre | Out-Null

    Copy-Item "$env:RUNNER_TEMP\part.mkv" "$env:RUNNER_TEMP\pieces\waiting.mkv"
    $web = Start-Pieces
    $list = "$env:APPDATA\Kinostash\offline_downloads.json"
    # (Left from last time: it goes on as Kinostash starts.)
    '[{"id":"n1","title":"Check film","subtitle":"720P","metaType":"movie","metaId":"tt0000001","videoId":"tt0000001","showName":"Check film","sourceUrl":"http://127.0.0.1:8766/waiting.mkv","filename":"waiting.mkv","status":"QUEUED"}]' | Set-Content $list -NoNewline
    Start-Process $exe; Wait-App | Out-Null; Start-Sleep 5
    if ([W]::FindLike("OtherWindow") -eq $none) { Start-Process cmd.exe -ArgumentList "/k title OtherWindow" -WorkingDirectory $env:RUNNER_TEMP; Start-Sleep 3 }
    [W]::SetForegroundWindow([W]::FindLike("OtherWindow")) | Out-Null
    Result "the download is done" (Until 90 { (Get-Content $list -Raw) -match '"status":"COMPLETED"' })
    # A window of its own at the bottom right, for some seconds; after that it's in the notification centre.
    $script:it = $null
    $banner = Until 8 { $script:it = Inside (Shell "New notification") | Where-Object { $_.Current.Name -match "Ready to watch: Check film" } | Select-Object -First 1; $null -ne $script:it }
    Shot "windows-says-its-ready"
    "The notification says: $(Says (Shell "New notification"))" | Log
    if (-not $banner) {
      $centre = Centre
      Shot "in-the-notification-centre"
      "The notification centre: $(Says $centre)" | Log
      $script:it = Inside $centre | Where-Object { $_.Current.Name -match "Ready to watch: Check film" } | Select-Object -First 1
    }
    Result "Windows says it's ready" ($null -ne $script:it) $(if ($banner) { "by itself" } else { "in the notification centre" })
    Get-ChildItem "HKCU:\Control Panel\NotifyIconSettings" -ErrorAction SilentlyContinue | ForEach-Object { "Icon by the clock: $((Get-ItemProperty $_.PSPath).ExecutablePath) $((Get-ItemProperty $_.PSPath).InitialTooltip)" } | Log
    if ($script:it) {
      Press $script:it; Start-Sleep 3
      Shot "after-a-click-on-it"
      Result "a click brings Kinostash to the front" ([W]::Title([W]::GetForegroundWindow()) -like "Kinostash*") "in front: $([W]::Title([W]::GetForegroundWindow()))"
    }
    $web | Stop-Process -Force -ErrorAction SilentlyContinue
    Stop-App
  }

  # A right click on Kinostash in the taskbar: what you were watching is there, and a click goes on with it.
  taskbar = {
    Stop-App
    $id = ("file:" + (Get-Item $film).FullName) | ConvertTo-Json
    $history = "$env:APPDATA\Kinostash\watch_history.json"
    New-Item -ItemType Directory -Force (Split-Path $history) | Out-Null
    ('[{"videoId":' + $id + ',"metaId":' + $id + ',"type":"movie","name":"A film to go on with","positionMs":300000,"durationMs":1200000,"updatedAt":' + [DateTimeOffset]::Now.ToUnixTimeMilliseconds() + '}]') | Set-Content $history -NoNewline
    Start-Process $exe; Wait-App | Out-Null
    Result "Windows has the list" (Until 45 { Kept-Lists "A film to go on with" }) "$((Kept-Lists "A film to go on with").Name)"
    $bar = [System.Windows.Automation.AutomationElement]::FromHandle([W]::Bar())
    $button = Inside $bar | Where-Object { $_.Current.Name -match "^Kinostash" } | Select-Object -First 1
    "On the taskbar: $(Says $bar)" | Log
    if ($button) {
      $r = $button.Current.BoundingRectangle; [W]::RightClick([int]($r.X + $r.Width / 2), [int]($r.Y + $r.Height / 2)); Start-Sleep 3
      Shot "right-click-on-the-taskbar"
      $menu = $null; foreach ($t in "Jump List for Kinostash", "Jump List") { if (-not $menu) { $menu = Shell $t } }
      if (-not $menu) { $menu = [System.Windows.Automation.AutomationElement]::RootElement.FindAll([System.Windows.Automation.TreeScope]::Children, [System.Windows.Automation.Condition]::TrueCondition) | Where-Object { $_.Current.Name -match "Jump List" } | Select-Object -First 1 }
      "The list says: $(Says $menu)" | Log
      $line = Inside $menu | Where-Object { $_.Current.Name -match "A film to go on with" } | Select-Object -First 1
      Result "the film is in it" ($null -ne $line)
      if ($line) {
        Press $line
        Result "a click plays it" (Until 40 { Plays })
        Start-Sleep 12; Shot "gone-on-from-the-taskbar"
        $now = ((Get-Content $history -Raw) | ConvertFrom-Json | Where-Object name -match "film to go on|uitest" | Sort-Object updatedAt | Select-Object -Last 1).positionMs
        Result "from where it was" ($now -gt 300000 -and $now -lt 400000) "$now ms"
      }
    } else { Shot "no-button"; Result "its button is on the taskbar" $false }
    Stop-App
  }

  # Windows knows when the connection is metered, and Kinostash asks it. (Not on a server edition: that one doesn't know.)
  metered = {
    $jars = (Get-ChildItem "$(Split-Path $exe)\app\*.jar").FullName -join ";"
    # The app's own code, from where it's installed.
    'var c = app.kinostash.desktop.NetworkCost.INSTANCE; var a = c.ask(); System.out.println("COST " + a + " " + c.counts(a));', '/exit' | Set-Content "$env:RUNNER_TEMP\cost.jsh"
    function Cost { (& "$env:JAVA_HOME\bin\jshell.exe" --class-path $jars -s "$env:RUNNER_TEMP\cost.jsh" 2>&1 | Out-String).Trim() }
    if (-not (Get-Service DusmSvc -ErrorAction SilentlyContinue)) { "$((Get-CimInstance Win32_OperatingSystem).Caption) doesn't know what a connection costs: $(Cost)" | Log; return }
    $card = Get-NetAdapter -InterfaceIndex (Get-NetRoute -DestinationPrefix 0.0.0.0/0 | Sort-Object RouteMetric | Select-Object -First 1).InterfaceIndex
    # What the switch "Metered connection" in Windows' settings does.
    function Set-Metered($on) {
      [Microsoft.Win32.Registry]::LocalMachine.CreateSubKey("SOFTWARE\Microsoft\DusmSvc\Profiles\$($card.InterfaceGuid)\*").SetValue("UserCost", $(if ($on) { 2 } else { 0 }), "DWord")
      Restart-Service DusmSvc -Force; Start-Sleep 5
    }
    $says = Cost; Result "as it is, the connection costs nothing" ($says -match "COST \d+ false") $says
    Set-Metered $true
    $says = Cost; Result "set to metered in Windows' settings, it counts" ($says -match "COST \d+ true") $says
    Set-Metered $false
    $says = Cost; Result "and then not any more" ($says -match "COST \d+ false") $says
  }

  # Links and films opened from elsewhere, and Kinostash started again while it runs: always the one Kinostash, in front.
  links = {
    Stop-App
    $hash = "dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c"
    $magnet = "magnet:?xt=urn:btih:$hash&dn=Big+Buck+Bunny&tr=udp%3A%2F%2Ftracker.opentrackr.org%3A1337"
    $ours = "`"$exe`" `"%1`""
    function Command($scheme, $root = "HKCU:") { Reg "$root\Software\Classes\$scheme\shell\open\command" }
    # (Without the one that prepares the app's classes for the next start, which comes and goes by itself.)
    function Ids { (Get-CimInstance Win32_Process -Filter "Name='Kinostash.exe'" | Where-Object { $_.CommandLine -notmatch "--(prepare|nothing)" }).ProcessId | Sort-Object }
    function One($what) {
      $title = [W]::Title([W]::GetForegroundWindow())
      Result "$what`: one Kinostash" ([W]::Apps().Count -eq 1) "$([W]::Apps().Count) windows, processes $(Ids)"
      Result "$what`: it's in front" ($title -like "Kinostash*") "in front: $title"
    }
    Start-Process $exe; Wait-App | Out-Null; Start-Sleep 12
    Get-CimInstance Win32_Process -Filter "Name='Kinostash.exe'" | ForEach-Object { "Process $($_.ProcessId), started by $($_.ParentProcessId): $($_.CommandLine)" } | Log
    Result "magnet links lead here" ((Command magnet) -eq $ours) (Command magnet)
    Result "Stremio links lead here" ((Command stremio) -eq $ours) (Command stremio)
    Result "films can be opened with it" ($null -ne (Reg "HKCU:\Software\Classes\.mkv\OpenWithProgids" "Kinostash.Video")) (Reg "HKCU:\Software\Classes\Kinostash.Video\shell\open\command")
    Result "it's among Windows' default apps" ((Reg "HKCU:\Software\RegisteredApplications" "Kinostash") -eq "Software\Kinostash\Capabilities")
    Stop-App

    Start-Process $magnet; Wait-App | Out-Null; Start-Sleep 15
    Shot "a-magnet-starts-it"
    # (Cinemeta's search has days on which it doesn't know this film: then the link stays by itself.)
    $known = "$((Invoke-RestMethod "https://v3-cinemeta.strem.io/catalog/movie/top/search=big%20buck%20bunny.json" -TimeoutSec 20 -ErrorAction SilentlyContinue).metas.id)" -match "tt1254207"
    $links = Get-Content "$env:APPDATA\Kinostash\own_links.json" -Raw -ErrorAction SilentlyContinue
    Result "a magnet link finds its title" ($links -match $(if ($known) { "$hash.*tt1254207" } else { $hash })) "Cinemeta knows it: $known | $links"
    $before = "$(Ids)"
    From-Elsewhere 'start "" "stremio:///detail/series/tt0903747/tt0903747%%3A1%%3A2"'; Start-Sleep 9
    Shot "a-link-while-it-runs"
    One "a link while it runs"
    [W]::ShowWindow([W]::App(), 6) | Out-Null; Start-Sleep 2
    From-Elsewhere "start `"`" `"$exe`""; Start-Sleep 4
    Shot "started-again-while-minimized"
    One "started again while minimized"
    Result "it's still the same one" ("$(Ids)" -eq $before) "before: $before, now: $(Ids)"

    # A film whose name has letters of several alphabets; the same while it's closed; and another one in full screen.
    $named = "$env:RUNNER_TEMP\Amélie — été 水.mkv"; Copy-Item $film $named
    Start-Process $exe -ArgumentList "`"$named`""; Start-Sleep 12
    Check "a film with other letters in its name, while it runs" $true
    [W]::SetForegroundWindow([W]::App()) | Out-Null; Hover ([W]::Client([W]::App())); Shot "other-letters"
    Stop-App
    Start-Process $exe -ArgumentList "`"$named`""; Wait-App | Out-Null; Start-Sleep 8
    Check "a film with other letters in its name starts it" $true
    [W]::SetForegroundWindow([W]::App()) | Out-Null; Start-Sleep 1; Key "f"
    From-Elsewhere "start `"`" `"$exe`" `"$film`""; Start-Sleep 10
    Check "another film while one is on in full screen" $true
    Shot "another-film-in-full-screen"
    [W]::SetForegroundWindow([W]::App()) | Out-Null; Start-Sleep 1; Key "{ESC}"

    # Closed, and started again in the same moment.
    $old = Ids; $t = Get-Date
    [W]::PostMessage([W]::App(), 0x10, $none, $none) | Out-Null
    $gone = Until 20 { [W]::App() -eq $none }; $window = ((Get-Date) - $t).TotalSeconds
    Start-Process $exe
    $ended = Until 20 { -not (Get-Process -Id $old -ErrorAction SilentlyContinue) }
    Result "it closes" ($gone -and $ended) ("window after {0:N1} s, all of it after {1:N1} s" -f $window, ((Get-Date) - $t).TotalSeconds)
    Result "started again as it closes" (Wait-App 40) "processes $(Ids)"
    Start-Sleep 5; Shot "started-again-as-it-closed"

    # One that has frozen.
    $old = (Get-Content "$env:APPDATA\Kinostash\running.json" -Raw | ConvertFrom-Json).pid
    [W]::NtSuspendProcess((Get-Process -Id $old).Handle) | Out-Null
    Start-Process $exe
    $asks = Until 40 { [W]::Message() -ne $none }
    Start-Sleep 1; Shot "frozen"
    Result "a frozen one: it asks" $asks
    [W]::SetForegroundWindow([W]::Message()) | Out-Null; Start-Sleep 1; Key "{ENTER}"
    $ended = Until 20 { -not (Get-Process -Id $old -ErrorAction SilentlyContinue) }
    Result "a frozen one is ended, and a new one starts" ($ended -and (Until 40 { [W]::Apps().Count -eq 1 })) "processes before $old, now $(Ids)"
    Start-Sleep 5; Shot "after-frozen"
    Stop-App

    # Another program put on the computer for everybody opens magnets: they're its own again.
    New-Item -Force HKLM:\Software\Classes\magnet\shell\open\command | Set-Item -Value '"C:\Windows\System32\notepad.exe" "%1"'
    Start-Process $exe; Wait-App | Out-Null; Start-Sleep 12
    Result "magnets are left to a program that was installed for them" ($null -eq (Command magnet)) (Command magnet)
    Stop-App; Remove-Item -Recurse HKLM:\Software\Classes\magnet
    Start-Process $exe; Wait-App | Out-Null; Start-Sleep 12
    Result "and come back when that's gone" ((Command magnet) -eq $ours) (Command magnet)
    Stop-App
  }

  # How long it takes until there's something to see, before and after its classes are prepared (ClassArchive.kt), with a
  # library and a history of years. Then the list of classes, from a look at everything: for resources/common/classes.lst.
  opening = {
    $files = "$env:APPDATA\Kinostash"; $said = "$env:RUNNER_TEMP\times.txt"; $app = "$env:LOCALAPPDATA\Kinostash\app"
    Start-Process $exe; Wait-App | Out-Null; Start-Sleep 25; [W]::PostMessage([W]::App(), 0x10, $none, $none) | Out-Null; Start-Sleep 5; Stop-App
    $now = [DateTimeOffset]::Now.ToUnixTimeMilliseconds()
    $seen = foreach ($s in 0..119) { foreach ($n in 0..49) { @{ videoId = "tt9$s`:1:$n"; metaId = "tt9$s"; type = "series"; name = "Show number $s"; label = "S1E$n · The one with the number $n"; positionMs = 1; durationMs = 1; updatedAt = $now - 3600000 * (24 + $s * 60 + $n) } } }
    $begun = foreach ($s in 0..39) { @{ videoId = "tt9$s`:2:1"; metaId = "tt9$s"; type = "series"; name = "Show number $s"; label = "S2E1"; positionMs = 900000; durationMs = 2400000; updatedAt = $now - 3600000 * (20 + $s * 60) } }
    ConvertTo-Json @($seen + $begun) -Compress | Set-Content "$files\watch_history.json" -Encoding utf8NoBOM
    ConvertTo-Json @(foreach ($n in 0..399) { @{ id = "tt8$n"; type = "movie"; name = "A title in the library, $n"; addedAt = $now - 86400000 * $n } }) -Compress | Set-Content "$files\library.json" -Encoding utf8NoBOM
    $env:KINOSTASH_TIMES = $said
    function Times($what, $n = 7) {
      $all = @(); $steps = @{}
      foreach ($i in 0..$n) {
        Remove-Item $said -ErrorAction SilentlyContinue; $t = [Diagnostics.Stopwatch]::StartNew(); Start-Process $exe
        while (-not (Test-Path $said) -and $t.ElapsedMilliseconds -lt 60000) { Start-Sleep -Milliseconds 15 }
        $ms = $t.ElapsedMilliseconds; Start-Sleep 2
        if ($i) { $all += $ms; [regex]::Matches((Get-Content $said -Raw -ErrorAction SilentlyContinue), "(\w+) (\d+)") | ForEach-Object { $steps[$_.Groups[1].Value] += @([int]$_.Groups[2].Value) } }
        Stop-App
      }
      "TIMES $what`: $(($all | Sort-Object)[[int][Math]::Floor($all.Count / 2)]) ms ($(($all | Sort-Object) -join ' ')); " + (($steps.GetEnumerator() | ForEach-Object { [pscustomobject]@{ n = $_.Key; ms = ($_.Value | Sort-Object)[[int][Math]::Floor($_.Value.Count / 2)] } } | Sort-Object ms | ForEach-Object { "$($_.n) $($_.ms)" }) -join ", ") | Log
    }
    Get-ChildItem $app -Filter *.jsa | Remove-Item -Force
    Times "as it comes"
    $t = Get-Date; Start-Process $exe -ArgumentList "--prepare"
    $there = Until 90 { (Get-ChildItem $app -Filter "classes-*.jsa") -and -not (Get-Process Kinostash -ErrorAction SilentlyContinue) }
    Result "its classes are prepared" $there ("after {0:N0} s: $((Get-ChildItem $app -Filter *.jsa | ForEach-Object { "$($_.Name) $([int]($_.Length / 1MB)) MB" }) -join ', ')" -f ((Get-Date) - $t).TotalSeconds)
    Get-Content "$env:LOCALAPPDATA\KinostashCache\prepare.log" -Tail 12 -ErrorAction SilentlyContinue | ForEach-Object { "Java said: $_" } | Log
    if (-not $there) {
      # What it does when it's started by hand.
      Push-Location $app; $env:_JAVA_OPTIONS = "-Xshare:dump -XX:SharedClassListFile=resources/classes.lst -XX:SharedArchiveFile=by-hand.jsa"
      $p = Start-Process $exe -ArgumentList "--nothing" -Wait -PassThru -RedirectStandardOutput "$env:RUNNER_TEMP\hand.txt" -RedirectStandardError "$env:RUNNER_TEMP\hand2.txt"
      $env:_JAVA_OPTIONS = $null; Pop-Location
      "By hand it ends with $($p.ExitCode): $((Get-ChildItem $app -Filter *.jsa | ForEach-Object { "$($_.Name) $($_.Length)" }) -join ', ')" | Log
      Get-Content "$env:RUNNER_TEMP\hand.txt", "$env:RUNNER_TEMP\hand2.txt" -Tail 12 | ForEach-Object { "  $_" } | Log
      (Get-Content "$app\Kinostash.cfg" | Select-String "java-options") | ForEach-Object { "  $_" } | Log
    }
    Times "with its classes prepared"
    # Everything once, for the list.
    $env:_JAVA_OPTIONS = "-XX:DumpLoadedClassList=$((Get-Location).Path)\shots\classes.lst"
    Start-Process $exe; Wait-App | Out-Null; Start-Sleep 15; $env:_JAVA_OPTIONS = $null
    [W]::MoveWindow([W]::App(), 0, 0, 1000, 730, $true) | Out-Null; [W]::SetForegroundWindow([W]::App()) | Out-Null; Start-Sleep 1; Shot "opening-home"
    Start-Sleep 20; Rests "Home"
    [W]::ShowWindow([W]::App(), 6) | Out-Null; Start-Sleep 5; Rests "minimized" 0.1; [W]::ShowWindow([W]::App(), 9) | Out-Null; Start-Sleep 3
    foreach ($k in "^2", "^3", "^4", "^5", "^6", "^7", "^8", "^1", "{F1}", "{ESC}") { Key $k }
    Key "^f"; Key "Dune"; Start-Sleep 5; Shot "opening-search"; Key "{ESC}"; Key "^1"
    [W]::Click(450, 420); Start-Sleep 8; Shot "opening-a-title"; Key "{ESC}"
    Start-Process $exe -ArgumentList "`"$film`""; Start-Sleep 15; Shot "opening-a-film"; Key " "; Key "f"; Key "f"; Key "{ESC}"; Key "{ESC}"
    [W]::PostMessage([W]::App(), 0x10, $none, $none) | Out-Null
    Until 30 { -not (Get-Process Kinostash -ErrorAction SilentlyContinue) } | Out-Null
    "The list has $((Get-Content shots\classes.lst -ErrorAction SilentlyContinue).Count) lines" | Log
    $env:KINOSTASH_TIMES = $null; Stop-App; Remove-Item "$files\watch_history.json", "$files\library.json"
  }

  # Nothing of what Windows was told stays behind, wherever Kinostash was installed. Another program's links aren't touched.
  uninstall = {
    foreach ($folder in "", "$env:LOCALAPPDATA\Zoë & Co\Kinostash") {
      $what = $(if ($folder) { "uninstalled from another folder" } else { "uninstalled" })
      if ($folder) { Install "INSTALLDIR=`"$folder`""; $exe = "$folder\Kinostash.exe" }
      if (-not (Test-Path $exe)) { Result "$what`: it's there" $false $exe; continue }
      Start-Process $exe -ArgumentList "`"$film`""; Wait-App | Out-Null; Start-Sleep 15
      Check "$what`: it ran, and played" $true
      Stop-App
      Set-Item HKCU:\Software\Classes\stremio\shell\open\command -Value '"C:\Windows\System32\notepad.exe" "%1"'
      $t = Get-Date; Uninstall
      $left = @("magnet", "Kinostash.Link", "Kinostash.Video" | ForEach-Object { "HKCU:\Software\Classes\$_" }) + "HKCU:\Software\Kinostash" | Where-Object { Test-Path $_ }
      if (Reg "HKCU:\Software\RegisteredApplications" "Kinostash") { $left += "default apps" }
      if ($null -ne (Reg "HKCU:\Software\Classes\.mkv\OpenWithProgids" "Kinostash.Video")) { $left += "Open with" }
      if (Test-Path $exe) { $left += $exe }
      if (Test-Path "$env:LOCALAPPDATA\KinostashCache") { $left += "its cache" }
      Result "$what`: nothing is left" (-not $left) ("left: $left, {0:N0} s" -f ((Get-Date) - $t).TotalSeconds)
      Result "$what`: another program's links are still its own" ((Reg "HKCU:\Software\Classes\stremio\shell\open\command") -like "*notepad*")
      Remove-Item -Recurse HKCU:\Software\Classes\stremio
      Remove-Item shots\uninstall-*.log -ErrorAction SilentlyContinue; Copy-Item shots\uninstall.log "shots\uninstall-$(if ($folder) { 'other' } else { 'usual' }).log" -ErrorAction SilentlyContinue
    }
  }

  # It gets the newest release by itself: with the button (then it comes back), and as it's closed, from another folder
  # and for somebody whose name isn't plain English. The newest release itself is tried as people get it, from the one
  # before (Windows doesn't put the same version over itself from a file with another name); any other version takes
  # itself for an old one.
  update = {
    $latest = (gh release view --repo $env:GITHUB_REPOSITORY --json tagName -q .tagName).TrimStart("v")
    $from = $Msi; $asItIs = $env:V -eq $latest
    if ($asItIs) {
      $before = (gh release list --repo $env:GITHUB_REPOSITORY --limit 6 --exclude-drafts --exclude-pre-releases --json tagName -q ".[].tagName" | Where-Object { $_ -ne "v$latest" } | Select-Object -First 1).TrimStart("v")
      $from = "$env:RUNNER_TEMP\kinostash-$before-windows-x64.msi"
      curl.exe -fsSL --retry 4 -o $from "https://github.com/$env:GITHUB_REPOSITORY/releases/download/v$before/kinostash-$before-windows-x64.msi"
      "From $before to $latest" | Log
    }
    $was = $env:LOCALAPPDATA, $env:APPDATA
    foreach ($button in $true, $false) {
      $what = $(if ($button) { "update with the button" } else { "update on closing, for Zoë, in another folder" })
      Uninstall
      $folder = $(if ($button) { "$($was[0])\Kinostash" } else { "$($was[0])\Zoë & Co\Apps\Kinostash" })
      Install $(if (-not $button) { "INSTALLDIR=`"$folder`"" }) $from
      $cfg = "$folder\app\Kinostash.cfg"
      if (-not $asItIs) { (Get-Content $cfg) -replace '-Dkinostash\.version=.*', '-Dkinostash.version=1.0.1' | Set-Content $cfg }
      if (-not $button) { $env:LOCALAPPDATA = "$($was[0])\Zoë & Co\Local"; $env:APPDATA = "$($was[0])\Zoë & Co\Roaming"; New-Item -ItemType Directory -Force $env:LOCALAPPDATA | Out-Null }
      Used-Before $env:APPDATA
      Start-Process "$folder\Kinostash.exe"
      $fetched = { Get-ChildItem "$env:LOCALAPPDATA\Kinostash*" -Recurse -Filter "kinostash-$latest-windows-x64.msi" -ErrorAction SilentlyContinue }
      Result "$what`: $latest is fetched" (Until 240 { & $fetched }) "$((& $fetched).FullName)"
      Start-Sleep 8
      $updates = (& $fetched).DirectoryName
      Shot "update-ready"
      $old = (Get-Process Kinostash).Id
      if ($button) {
        # The button is the last thing in the accent's colour at the bottom right of the message.
        $c = [W]::Client([W]::App()); [W]::SetForegroundWindow([W]::App()) | Out-Null
        $b = New-Object System.Drawing.Bitmap ($c.R - $c.L), ($c.B - $c.T); $g = [System.Drawing.Graphics]::FromImage($b); $g.CopyFromScreen($c.L, $c.T, 0, 0, $b.Size)
        $at = $null
        for ($y = $b.Height - 1; $y -gt 0 -and -not $at; $y--) { for ($x = [int]($b.Width * 0.8); $x -gt $b.Width * 0.4; $x--) { $p = $b.GetPixel($x, $y); if ([Math]::Abs($p.R - 255) + [Math]::Abs($p.G - 181) + [Math]::Abs($p.B - 71) -lt 40) { $at = $x, $y; break } } }
        "The button is at $at" | Log
        if ($at) { [W]::Click($c.L + $at[0] - 4, $c.T + $at[1] - 5) }
      } else { [W]::PostMessage([W]::App(), 0x10, $none, $none) | Out-Null }
      $there = Until 240 { (Get-Content $cfg -Raw -ErrorAction SilentlyContinue) -match "kinostash\.version=$([regex]::Escape($latest))\s" }
      Result "$what`: $latest is there, where the old one was" $there
      if (-not $there) { Get-ChildItem $was[0] -Recurse -Filter Kinostash.cfg -ErrorAction SilentlyContinue | ForEach-Object { "$($_.FullName): $(Select-String 'kinostash.version' $_.FullName)" } | Log }
      if ($button) { Result "$what`: it comes back by itself" (Until 60 { [W]::App() -ne $none -and -not (Get-Process -Id $old -ErrorAction SilentlyContinue) }); Start-Sleep 5; Shot "updated" }
      "What's left of the update in $updates`: $((Get-ChildItem $updates -ErrorAction SilentlyContinue).Name)" | Log
      Get-Content "$updates\install-failed.txt" -ErrorAction SilentlyContinue | ForEach-Object { "The installer said $_" } | Log
      Copy-Item "$updates\install.log" "shots\update-$button.log" -ErrorAction SilentlyContinue
      $env:LOCALAPPDATA, $env:APPDATA = $was
    }
    Uninstall
  }
}

"Screen: $($screen.Width)x$($screen.Height)" | Log
Used-Before $env:APPDATA
Install
$exe = "$env:LOCALAPPDATA\Kinostash\Kinostash.exe"
if (-not (Test-Path $exe)) { throw "Kinostash.exe isn't there after installing" }
"$exe, $(Select-String 'kinostash.version=(.*)' "$env:LOCALAPPDATA\Kinostash\app\Kinostash.cfg" | ForEach-Object { $_.Matches[0].Groups[1] })" | Log
$chosen = $Only.Split(",", [StringSplitOptions]"RemoveEmptyEntries, TrimEntries")
foreach ($name in $parts.Keys) {
  if ($(if ($chosen) { $name -notin $chosen } else { $name -in "cost", "room", "frozen", "asking", "unfinished", "damaged" })) { continue }  # (these take their name: the first only measures, the second needs people who share a torrent)
  "=== $name" | Log
  try { & $parts[$name] } catch { $script:failed += "$name`: $_"; "CHECK $name`: FAILED | $_ at $($_.InvocationInfo.ScriptLineNumber)" | Log; Shot "error-in-$name" }
}
if ($script:failed.Count) { throw "Failed: " + ($script:failed -join "; ") }
