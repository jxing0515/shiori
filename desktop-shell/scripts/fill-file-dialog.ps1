# 把路径填进 Windows 原生文件对话框（打开 / 保存），再点对话框自己的确认按钮。
#
# 为什么需要它：真实窗口里的模态对话框不接受 SendKeys（T60 实测按键没有进入对话框）。
# 这里用 Win32 消息把路径填进对话框**自己的文件名控件**（ComboBoxEx32/Edit，WM_SETTEXT），
# 再 BM_CLICK 它的确认按钮（buttonLabel 由主进程 dialog.showSaveDialog/showOpenDialog 写死，
# 例如「保存备份」/「选择此备份」）。等价于用户键入路径并点按钮：
# 对话框仍由 Windows 弹出，返回的路径仍由 dialog.showSaveDialog/showOpenDialog 交给主进程。
#
# 用法（DSH 的 pwsh 工具会拒绝 -File，所以用点号在当前作用域执行）：
#   . '<repo-root>\desktop-shell\scripts\fill-file-dialog.ps1' `
#       -WindowTitle '导出 Shiori 备份' -Path 'D:\…\t62\backup.zip' -ButtonText '保存备份'
#
# 找不到窗口 / 找不到 Edit / 找不到按钮时抛错（不静默成功）。成功时打印 DIALOG-FILLED 行。

[CmdletBinding()]
param(
  [Parameter(Mandatory = $true)][string]$WindowTitle,
  [Parameter(Mandatory = $true)][string]$Path,
  [Parameter(Mandatory = $true)][string]$ButtonText,
  [int]$WaitSeconds = 25,
  [switch]$KeepOpen
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

if (-not ('ShioriDialog.Native' -as [type])) {
  Add-Type -TypeDefinition @'
using System;
using System.Collections.Generic;
using System.Runtime.InteropServices;
using System.Text;

namespace ShioriDialog {
  public static class Native {
    public delegate bool EnumWindowsProc(IntPtr hWnd, IntPtr lParam);

    [DllImport("user32.dll")]
    public static extern bool EnumWindows(EnumWindowsProc callback, IntPtr lParam);

    [DllImport("user32.dll")]
    public static extern bool EnumChildWindows(IntPtr parent, EnumWindowsProc callback, IntPtr lParam);

    [DllImport("user32.dll", CharSet = CharSet.Unicode)]
    public static extern int GetWindowText(IntPtr hWnd, StringBuilder text, int maxCount);

    [DllImport("user32.dll")]
    public static extern int GetWindowTextLength(IntPtr hWnd);

    [DllImport("user32.dll", CharSet = CharSet.Unicode)]
    public static extern int GetClassName(IntPtr hWnd, StringBuilder text, int maxCount);

    [DllImport("user32.dll")]
    public static extern bool IsWindowVisible(IntPtr hWnd);

    [DllImport("user32.dll")]
    public static extern bool IsWindowEnabled(IntPtr hWnd);

    [DllImport("user32.dll")]
    public static extern int GetDlgCtrlID(IntPtr hWnd);

    [DllImport("user32.dll", CharSet = CharSet.Unicode)]
    public static extern IntPtr SendMessage(IntPtr hWnd, uint msg, IntPtr wParam, string lParam);

    [DllImport("user32.dll")]
    public static extern IntPtr SendMessage(IntPtr hWnd, uint msg, IntPtr wParam, IntPtr lParam);

    [DllImport("user32.dll")]
    public static extern bool PostMessage(IntPtr hWnd, uint msg, IntPtr wParam, IntPtr lParam);

    [DllImport("user32.dll")]
    public static extern bool SetForegroundWindow(IntPtr hWnd);

    public static string TextOf(IntPtr hWnd) {
      int length = GetWindowTextLength(hWnd);
      StringBuilder text = new StringBuilder(Math.Max(length + 2, 64));
      GetWindowText(hWnd, text, text.Capacity);
      return text.ToString();
    }

    public static string ClassOf(IntPtr hWnd) {
      StringBuilder text = new StringBuilder(256);
      GetClassName(hWnd, text, text.Capacity);
      return text.ToString();
    }

    public static IntPtr FindTopLevel(string titleContains) {
      IntPtr found = IntPtr.Zero;
      EnumWindows(delegate (IntPtr hWnd, IntPtr lParam) {
        if (!IsWindowVisible(hWnd)) return true;
        string text = TextOf(hWnd);
        if (text.IndexOf(titleContains, StringComparison.OrdinalIgnoreCase) < 0) return true;
        found = hWnd;
        return false;
      }, IntPtr.Zero);
      return found;
    }

    public static List<IntPtr> Children(IntPtr parent) {
      List<IntPtr> result = new List<IntPtr>();
      EnumChildWindows(parent, delegate (IntPtr hWnd, IntPtr lParam) {
        result.Add(hWnd);
        return true;
      }, IntPtr.Zero);
      return result;
    }
  }
}
'@
}

$deadline = (Get-Date).AddSeconds($WaitSeconds)
$dialog = [IntPtr]::Zero
while ((Get-Date) -lt $deadline) {
  $dialog = [ShioriDialog.Native]::FindTopLevel($WindowTitle)
  if ($dialog -ne [IntPtr]::Zero) { break }
  Start-Sleep -Milliseconds 250
}
if ($dialog -eq [IntPtr]::Zero) {
  throw "在 $WaitSeconds 秒内没有找到标题包含「$WindowTitle」的对话框"
}

[void][ShioriDialog.Native]::SetForegroundWindow($dialog)
Start-Sleep -Milliseconds 400

$children = [ShioriDialog.Native]::Children($dialog)
$edits = @()
foreach ($child in $children) {
  $class = [ShioriDialog.Native]::ClassOf($child)
  $text = [ShioriDialog.Native]::TextOf($child)
  $id = [ShioriDialog.Native]::GetDlgCtrlID($child)
  if ($class -eq 'Edit') {
    $parentClass = ''
    try {
      $parent = [ShioriDialog.Native]::ClassOf($child)
      $parentClass = $parent
    } catch {
      $parentClass = ''
    }
    $edits += [pscustomobject]@{ Handle = $child; Class = $class; Id = $id; Text = $text; Enabled = [ShioriDialog.Native]::IsWindowEnabled($child) }
  }
}
if ($edits.Count -eq 0) {
  $dump = $children | ForEach-Object {
    "[$([ShioriDialog.Native]::ClassOf($_))] id=$([ShioriDialog.Native]::GetDlgCtrlID($_)) text=$([ShioriDialog.Native]::TextOf($_))"
  }
  throw "对话框里找不到 Edit 控件。控件清单：`n$($dump -join "`n")"
}

# 优先选可见、可用、文本最长的 Edit（文件名控件通常预填了默认文件名）。
$edit = $edits | Sort-Object -Property @{ Expression = { $_.Enabled }; Descending = $true }, @{ Expression = { $_.Text.Length }; Descending = $true } | Select-Object -First 1

[void][ShioriDialog.Native]::SendMessage($edit.Handle, 0x000C, [IntPtr]::Zero, $Path)  # WM_SETTEXT
Start-Sleep -Milliseconds 350
$applied = [ShioriDialog.Native]::TextOf($edit.Handle)

$buttons = @()
foreach ($child in $children) {
  $class = [ShioriDialog.Native]::ClassOf($child)
  if ($class -ne 'Button') { continue }
  $text = [ShioriDialog.Native]::TextOf($child)
  $id = [ShioriDialog.Native]::GetDlgCtrlID($child)
  if (-not [ShioriDialog.Native]::IsWindowVisible($child)) { continue }
  $buttons += [pscustomobject]@{ Handle = $child; Id = $id; Text = $text; Enabled = [ShioriDialog.Native]::IsWindowEnabled($child) }
}

$target = $buttons | Where-Object { $_.Text -and $_.Text.Contains($ButtonText) } | Select-Object -First 1
if (-not $target) {
  $target = $buttons | Where-Object { $_.Id -eq 1 } | Select-Object -First 1
}
if (-not $target) {
  $dump = $buttons | ForEach-Object { "id=$($_.Id) text=$($_.Text)" }
  throw "对话框里找不到确认按钮（期望文本包含「$ButtonText」）。按钮清单：`n$($dump -join "`n")"
}

Write-Output ("DIALOG-FILLED title={0} editText={1} button={2} id={3}" -f $WindowTitle, $applied, $target.Text, $target.Id)
if (-not $KeepOpen) {
  [void][ShioriDialog.Native]::PostMessage($target.Handle, 0x00F5, [IntPtr]::Zero, [IntPtr]::Zero)  # BM_CLICK
  $closeDeadline = (Get-Date).AddSeconds(20)
  while ((Get-Date) -lt $closeDeadline) {
    if ([ShioriDialog.Native]::FindTopLevel($WindowTitle) -eq [IntPtr]::Zero) { break }
    Start-Sleep -Milliseconds 250
  }
  if ([ShioriDialog.Native]::FindTopLevel($WindowTitle) -ne [IntPtr]::Zero) {
    throw '点了确认按钮，但对话框 20 秒内没有关闭'
  }
  Write-Output 'DIALOG-CLOSED'
}
