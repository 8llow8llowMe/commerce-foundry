# Prints the Codex Cloud session list from a hidden console. Read only: it sends no keys.
# "codex agents --cloud" is a full-screen picker, so it needs a console; a hidden one works.
# Keep this file ASCII: Windows PowerShell 5.1 misreads UTF-8 without BOM.
param([int]$WaitSeconds = 12)
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = New-Object Text.UTF8Encoding $false
$stdout = New-Object IO.StreamWriter ([Console]::OpenStandardOutput()), (New-Object Text.UTF8Encoding $false)
$repo = (Resolve-Path "$PSScriptRoot\..\..\..\..").Path
$helpText = (& codex agents --help 2>$null | Out-String)
if ($LASTEXITCODE -ne 0 -or $helpText -notmatch '(?m)^\s+--cloud\s*$' -or
    $helpText -notmatch '(?m)^\s+--no-daemon\s*$') {
  throw 'Installed Codex does not advertise agents --cloud --no-daemon.'
}

Add-Type -TypeDefinition @"
using System; using System.Text; using System.Runtime.InteropServices;
public static class HiddenConsole {
  [DllImport("kernel32.dll")] static extern bool FreeConsole();
  [DllImport("kernel32.dll", SetLastError=true)] static extern bool AttachConsole(uint pid);
  [DllImport("kernel32.dll", SetLastError=true, CharSet=CharSet.Unicode)] static extern IntPtr CreateFileW(string n, uint a, uint s, IntPtr p, uint c, uint f, IntPtr t);
  [DllImport("kernel32.dll")] static extern bool CloseHandle(IntPtr h);
  [StructLayout(LayoutKind.Sequential)] struct COORD { public short X, Y; }
  [StructLayout(LayoutKind.Sequential)] struct RECT { public short L, T, R, B; }
  [StructLayout(LayoutKind.Sequential)] struct INFO { public COORD Size, Cur; public short Attr; public RECT Win; public COORD Max; }
  [DllImport("kernel32.dll")] static extern bool GetConsoleScreenBufferInfo(IntPtr h, out INFO i);
  [DllImport("kernel32.dll", CharSet=CharSet.Unicode)] static extern bool ReadConsoleOutputCharacterW(IntPtr h, [Out] char[] b, uint n, COORD c, out uint r);
  public static string Read(uint pid) {
    FreeConsole();
    if (!AttachConsole(pid)) return "";
    var sb = new StringBuilder();
    IntPtr h = CreateFileW("CONOUT$", 0xC0000000, 3, IntPtr.Zero, 3, 0, IntPtr.Zero);
    INFO i;
    if (GetConsoleScreenBufferInfo(h, out i)) {
      for (int y = 0; y <= Math.Max(i.Win.B, i.Cur.Y) && y < i.Size.Y; y++) {
        var b = new char[i.Size.X]; uint r; COORD c; c.X = 0; c.Y = (short)y;
        ReadConsoleOutputCharacterW(h, b, (uint)b.Length, c, out r);
        string s = new string(b, 0, (int)r).TrimEnd();
        if (s.Length > 0) sb.AppendLine(s);
      }
    }
    CloseHandle(h); FreeConsole();
    return sb.ToString();
  }
}
"@

$p = Start-Process powershell -WindowStyle Hidden -WorkingDirectory $repo -PassThru -ArgumentList '-NoProfile', '-NoExit', '-Command', "mode con cols=180 lines=90; codex agents --cloud --no-daemon; 'EXIT=' + `$LASTEXITCODE"
$screen = ''
try {
    for ($n = 0; $n -lt $WaitSeconds; $n += 3) {
        Start-Sleep 3
        $screen = [HiddenConsole]::Read([uint32]$p.Id)
        if ($screen -match 'EXIT=\d') { break }
    }
} finally {
    taskkill /PID $p.Id /T /F | Out-Null
}
$bar = [string][char]0x2502
$cloud = [string][char]0x2601
$found = 0
foreach ($line in $screen -split "`r?`n") {
    $left = $line.Split($bar)[0].TrimEnd()
    if ($left.Contains($cloud)) { $found++ }
    if ($left.Trim()) { $stdout.WriteLine($left) }
}
$stdout.WriteLine("CLOUD_SESSIONS_SHOWN=$found")
$stdout.Flush()
if ($found -eq 0) { exit 1 }
exit 0
