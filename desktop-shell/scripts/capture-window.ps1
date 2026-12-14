# 抓取 Shiori 主窗口的「真实屏幕像素」。
#
# 为什么必须 CopyFromScreen：webContents.capturePage() 与 CDP 截图走离屏合成，
# 会把 LCD text 关掉（T40 实测 chromaRatio 0.0000）；PrintWindow 对 GPU 合成的
# Chromium 窗口只返回背景色。抓屏才是唯一可信的证据。
#
# 用法（DSH 的 pwsh 工具会拒绝 -File，所以用点号在当前作用域执行）：
#   . .\scripts\capture-window.ps1 -OutFile .\evidence\t45\t45-01-library-grid-1200x800.png
#
# 脚本会用 WM_CLOSE 正常关闭窗口（触发窗口状态保存），不会强杀进程。

[CmdletBinding()]
param(
  [Parameter(Mandatory = $true)][string]$OutFile,
  [string]$WindowTitle = 'Shiori',
  [int]$WaitSeconds = 40,
  [int]$SettleMs = 1400,
  [switch]$KeepOpen
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

if (-not ('ShioriCapture.Native' -as [type])) {
  Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;
using System.Text;

namespace ShioriCapture {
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

    [DllImport("dwmapi.dll")]
    public static extern int DwmGetWindowAttribute(IntPtr hWnd, int attribute, out RECT rect, int size);

    public const int DWMWA_EXTENDED_FRAME_BOUNDS = 9;

    [DllImport("user32.dll")]
    public static extern bool SetForegroundWindow(IntPtr hWnd);

    [DllImport("user32.dll")]
    public static extern bool ShowWindow(IntPtr hWnd, int command);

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
  }
}
'@
}

# 抓屏进程必须是 per-monitor DPI aware，否则 GetWindowRect / CopyFromScreen 会在
# 125% 缩放下拿到虚拟化坐标，截出来的区域是错的。
[void][ShioriCapture.Native]::SetProcessDpiAwareness(2)

$deadline = (Get-Date).AddSeconds($WaitSeconds)
$hwnd = [IntPtr]::Zero
while ((Get-Date) -lt $deadline) {
  $hwnd = [ShioriCapture.Native]::FindVisibleWindow($WindowTitle)
  if ($hwnd -ne [IntPtr]::Zero) { break }
  Start-Sleep -Milliseconds 250
}
if ($hwnd -eq [IntPtr]::Zero) {
  throw "在 $WaitSeconds 秒内没有找到可见的「$WindowTitle」窗口"
}

[void][ShioriCapture.Native]::ShowWindow($hwnd, 9)
[void][ShioriCapture.Native]::SetForegroundWindow($hwnd)
Start-Sleep -Milliseconds $SettleMs

# GetWindowRect 含 Win10/11 的透明边框（约 8px），会把窗口背后的桌面截进来；
# DWMWA_EXTENDED_FRAME_BOUNDS 是可见边框，用它裁到「看得见的窗口」。
$rect = New-Object ShioriCapture.Native+RECT
$hr = [ShioriCapture.Native]::DwmGetWindowAttribute(
  $hwnd,
  [ShioriCapture.Native]::DWMWA_EXTENDED_FRAME_BOUNDS,
  [ref]$rect,
  [System.Runtime.InteropServices.Marshal]::SizeOf($rect)
)
if ($hr -ne 0) {
  if (-not [ShioriCapture.Native]::GetWindowRect($hwnd, [ref]$rect)) {
    throw 'GetWindowRect 失败'
  }
}
$width = $rect.Right - $rect.Left
$height = $rect.Bottom - $rect.Top

Add-Type -AssemblyName System.Drawing
$bitmap = New-Object System.Drawing.Bitmap $width, $height
$graphics = [System.Drawing.Graphics]::FromImage($bitmap)
$graphics.CopyFromScreen($rect.Left, $rect.Top, 0, 0, (New-Object System.Drawing.Size $width, $height))
$graphics.Dispose()

$outPath = [System.IO.Path]::GetFullPath($OutFile)
$outDir = [System.IO.Path]::GetDirectoryName($outPath)
if ($outDir -and -not (Test-Path $outDir)) {
  New-Item -ItemType Directory -Force -Path $outDir | Out-Null
}
$bitmap.Save($outPath, [System.Drawing.Imaging.ImageFormat]::Png)
$bitmap.Dispose()

Write-Output "CAPTURED $outPath ${width}x${height} rect=$($rect.Left),$($rect.Top)"

if (-not $KeepOpen) {
  [void][ShioriCapture.Native]::PostMessage($hwnd, 0x0010, [IntPtr]::Zero, [IntPtr]::Zero)
  $closeDeadline = (Get-Date).AddSeconds(15)
  while ((Get-Date) -lt $closeDeadline) {
    if ([ShioriCapture.Native]::FindVisibleWindow($WindowTitle) -eq [IntPtr]::Zero) { break }
    Start-Sleep -Milliseconds 250
  }
  Write-Output 'WINDOW-CLOSED'
}
