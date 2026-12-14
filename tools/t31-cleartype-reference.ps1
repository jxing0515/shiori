<#
T31 — Windows *system* text-rendering reference.

The user compares Shiori's Chinese text against Explorer's. To make that comparison honest the
reference has to come from the same OS text stack: a real WinForms window painted with GDI
(`TextRenderer`), at the same physical pixel sizes as the Compose probe (14sp × 1.5 = 21 px body,
22sp × 1.5 = 33 px heading), then screenshotted from screen memory — not `DrawToBitmap`, which
would render into a DIB and lose ClearType.

Output: a PNG the same 1440×360 device pixels as the probe crops, plus chromaRatio measured on it
(see tools/t31-font-metrics.ps1) as evidence of subpixel antialiasing.
#>
param(
    [string]$Out = "docs/evidence/t31/reference-cleartype.png",
    [int]$Width = 1440,
    [int]$Height = 360
)

Add-Type -AssemblyName System.Windows.Forms
Add-Type -AssemblyName System.Drawing

# Composable probe sizes at density 1.5: titleLarge 22sp → 33 px, bodyMedium 14sp → 21 px.
$headingText = "书架 · Shiori Library"
$bodyText = "中英混排正文：漫画更新检查已完成，共 128 章未读。All synced on 2026-11-25 — 第 42 话。"
$captionText = "最后更新：刚刚 · 来源：Komikku / MangaDex · 已下载 3 章 · Last read 2026-11-25"

$headingFamily = "Microsoft YaHei UI"
$headingFont = [System.Drawing.Font]::new($headingFamily, 33, [System.Drawing.FontStyle]::Bold, [System.Drawing.GraphicsUnit]::Pixel)
$bodyFont = [System.Drawing.Font]::new($headingFamily, 21, [System.Drawing.FontStyle]::Regular, [System.Drawing.GraphicsUnit]::Pixel)
$captionFont = [System.Drawing.Font]::new($headingFamily, 18, [System.Drawing.FontStyle]::Regular, [System.Drawing.GraphicsUnit]::Pixel)

$form = [System.Windows.Forms.Form]::new()
try {
    if (-not ("T31Dpi" -as [type])) {
        Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;
public static class T31Dpi
{
    [DllImport("user32.dll", SetLastError = true)]
    public static extern bool SetProcessDpiAwarenessContext(IntPtr value);
}
'@
    }
    # Try per-monitor-v2 first; the process may already be DPI-aware, which is fine for a
    # 1:1 screenshot either way as long as we position in device pixels.
    try { [T31Dpi]::SetProcessDpiAwarenessContext([IntPtr](-4)) | Out-Null } catch { }

    $form.Text = "T31 ClearType reference"
    $form.FormBorderStyle = [System.Windows.Forms.FormBorderStyle]::None
    $form.StartPosition = [System.Windows.Forms.FormStartPosition]::Manual
    $form.Location = [System.Drawing.Point]::new(0, 0)
    $form.Size = [System.Drawing.Size]::new($Width, $Height)
    $form.BackColor = [System.Drawing.Color]::White
    $form.TopMost = $true
    $form.ShowInTaskbar = $false

    $draw = {
        param($sender, $e)
        $g = $e.Graphics
        $flags = [System.Windows.Forms.TextFormatFlags]::NoPadding -bor [System.Windows.Forms.TextFormatFlags]::PreserveGraphicsClipping
        [System.Windows.Forms.TextRenderer]::DrawText($g, $headingText, $headingFont, [System.Drawing.Point]::new(14, 12), [System.Drawing.Color]::FromArgb(21, 24, 28), $flags)
        [System.Windows.Forms.TextRenderer]::DrawText($g, $bodyText, $bodyFont, [System.Drawing.Point]::new(14, 64), [System.Drawing.Color]::FromArgb(21, 24, 28), $flags)
        [System.Windows.Forms.TextRenderer]::DrawText($g, $captionText, $captionFont, [System.Drawing.Point]::new(14, 112), [System.Drawing.Color]::FromArgb(74, 79, 85), $flags)
    }.GetNewClosure()
    $form.add_Paint($draw)

    $form.Show()
    [System.Windows.Forms.Application]::DoEvents()
    Start-Sleep -Milliseconds 700
    [System.Windows.Forms.Application]::DoEvents()

    $bmp = [System.Drawing.Bitmap]::new($Width, $Height, [System.Drawing.Imaging.PixelFormat]::Format32bppArgb)
    $gfx = [System.Drawing.Graphics]::FromImage($bmp)
    try {
        $gfx.CopyFromScreen(0, 0, 0, 0, [System.Drawing.Size]::new($Width, $Height))
    }
    finally { $gfx.Dispose() }

    $outPath = [System.IO.Path]::GetFullPath($Out)
    [System.IO.Directory]::CreateDirectory([System.IO.Path]::GetDirectoryName($outPath)) | Out-Null
    $bmp.Save($outPath, [System.Drawing.Imaging.ImageFormat]::Png)
    $bmp.Dispose()
    Write-Host "REFERENCE $outPath (${Width}x${Height}) hwnd=$($form.Handle) dpiAware=$([T31Dpi]::SetProcessDpiAwarenessContext([IntPtr](-4)))"
}
finally {
    $form.Close()
    $form.Dispose()
    $headingFont.Dispose(); $bodyFont.Dispose(); $captionFont.Dispose()
}
