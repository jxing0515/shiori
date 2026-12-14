# 快捷键验收：把真实按键发给 Shiori 窗口（SendKeys 走 OS 输入队列），
# 然后由调用方检查主进程日志里的 blocked-shortcut 行数与 did-finish-load 次数。
#
# 用法（DSH 的 pwsh 工具会拒绝 -File，所以用点号在当前作用域执行）：
#   . .\scripts\verify-shortcuts.ps1 -Keys @('^r','{F5}','^+i') -CloseWindow

[CmdletBinding()]
param(
  [string]$WindowTitle = 'Shiori',
  [string[]]$Keys = @(),
  [int]$WaitSeconds = 30,
  [int]$SettleMs = 800,
  [int]$BetweenMs = 260,
  [switch]$CloseWindow
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

if (-not ('ShioriKeys.Native' -as [type])) {
  Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;
using System.Text;

namespace ShioriKeys {
  public static class Native {
    [DllImport("shcore.dll")]
    public static extern int SetProcessDpiAwareness(int value);

    [DllImport("user32.dll")]
    public static extern bool EnumWindows(EnumWindowsProc callback, IntPtr lParam);

    public delegate bool EnumWindowsProc(IntPtr hWnd, IntPtr lParam);

    [DllImport("user32.dll", CharSet = CharSet.Unicode)]
    public static extern int GetWindowText(IntPtr hWnd, StringBuilder text, int maxCount);

    [DllImport("user32.dll")]
    public static extern bool IsWindowVisible(IntPtr hWnd);

    [DllImport("user32.dll")]
    public static extern bool GetWindowRect(IntPtr hWnd, out RECT rect);

    [DllImport("user32.dll")]
    public static extern IntPtr GetForegroundWindow();

    [DllImport("user32.dll")]
    public static extern bool SetForegroundWindow(IntPtr hWnd);

    [DllImport("user32.dll")]
    public static extern bool ShowWindow(IntPtr hWnd, int command);

    [DllImport("user32.dll")]
    public static extern bool BringWindowToTop(IntPtr hWnd);

    [DllImport("user32.dll")]
    public static extern uint GetWindowThreadProcessId(IntPtr hWnd, IntPtr processId);

    [DllImport("kernel32.dll")]
    public static extern uint GetCurrentThreadId();

    [DllImport("user32.dll")]
    public static extern bool AttachThreadInput(uint attach, uint attachTo, bool enable);

    [DllImport("user32.dll")]
    public static extern bool PostMessage(IntPtr hWnd, uint message, IntPtr wParam, IntPtr lParam);

    [StructLayout(LayoutKind.Sequential)]
    public struct RECT {
      public int Left;
      public int Top;
      public int Right;
      public int Bottom;
    }

    public static IntPtr FindVisibleWindow(string title) {
      IntPtr found = IntPtr.Zero;
      EnumWindows(delegate (IntPtr hWnd, IntPtr lParam) {
        if (!IsWindowVisible(hWnd)) return true;
        StringBuilder text = new StringBuilder(512);
        GetWindowText(hWnd, text, text.Capacity);
        if (text.ToString() != title) return true;
        RECT rect;
        if (!GetWindowRect(hWnd, out rect)) return true;
        if (rect.Right - rect.Left < 400) return true;
        found = hWnd;
        return false;
      }, IntPtr.Zero);
      return found;
    }

    public static bool ForceForeground(IntPtr hWnd) {
      ShowWindow(hWnd, 9);
      BringWindowToTop(hWnd);
      IntPtr foreground = GetForegroundWindow();
      if (foreground == hWnd) return true;
      uint foregroundThread = GetWindowThreadProcessId(foreground, IntPtr.Zero);
      uint currentThread = GetCurrentThreadId();
      bool attached = AttachThreadInput(currentThread, foregroundThread, true);
      SetForegroundWindow(hWnd);
      if (attached) AttachThreadInput(currentThread, foregroundThread, false);
      return GetForegroundWindow() == hWnd;
    }
  }
}
'@
}

[void][ShioriKeys.Native]::SetProcessDpiAwareness(2)
Add-Type -AssemblyName System.Windows.Forms

$deadline = (Get-Date).AddSeconds($WaitSeconds)
$hwnd = [IntPtr]::Zero
while ((Get-Date) -lt $deadline) {
  $hwnd = [ShioriKeys.Native]::FindVisibleWindow($WindowTitle)
  if ($hwnd -ne [IntPtr]::Zero) { break }
  Start-Sleep -Milliseconds 250
}
if ($hwnd -eq [IntPtr]::Zero) {
  throw "在 $WaitSeconds 秒内没有找到可见的「$WindowTitle」窗口"
}

if (-not [ShioriKeys.Native]::ForceForeground($hwnd)) {
  throw '无法把 Shiori 窗口切到前台，拒绝发键（避免把按键发到别的窗口）'
}
Start-Sleep -Milliseconds $SettleMs
Write-Output "FOCUSED hwnd=$hwnd"

foreach ($key in $Keys) {
  [System.Windows.Forms.SendKeys]::SendWait($key)
  Write-Output "SENT $key"
  Start-Sleep -Milliseconds $BetweenMs
}

if ($CloseWindow) {
  [void][ShioriKeys.Native]::PostMessage($hwnd, 0x0010, [IntPtr]::Zero, [IntPtr]::Zero)
  $closeDeadline = (Get-Date).AddSeconds(15)
  while ((Get-Date) -lt $closeDeadline) {
    if ([ShioriKeys.Native]::FindVisibleWindow($WindowTitle) -eq [IntPtr]::Zero) { break }
    Start-Sleep -Milliseconds 250
  }
  Write-Output 'WINDOW-CLOSED'
}
