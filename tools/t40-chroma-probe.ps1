<#
T40 — 文本抗锯齿类型探针（T31 指标算法的深色背景版本）。

为什么需要它：T31 的 tools/t31-font-metrics.ps1 假设「白底黑字」（亮度 < 245 才算墨迹），
而桌面外壳是深底亮字，直接套用会把整张背景算成墨迹。本脚本把墨迹判据拆成 light / dark 两种模式。

指标含义（与 T31 一致）：
  chromaRatio — 墨迹像素中 R/G/B 三通道相差 > 8 的比例。
                灰度抗锯齿输出 R=G=B（恒为 0）；子像素抗锯齿（ClearType）会在字形边缘留彩色条纹。
                这是「中文发虚」最直接的判据。

用法：
  pwsh -File tools/t40-chroma-probe.ps1 -Path shot.png -Mode dark -X 167 -Y 540 -W 110 -H 30
  pwsh -File tools/t40-chroma-probe.ps1 -Path shot.png -Mode light -X 20 -Y 110 -W 920 -H 38

注意：采样图片必须是**真实屏幕抓取**。离屏截图（Electron capturePage / CDP screenshot）
会关掉 LCD text，测出来必然是 0.0000，不能作为结论。
#>
param(
    [Parameter(Mandatory = $true)][string[]]$Path,
    [ValidateSet('dark', 'light')][string]$Mode = 'dark',
    [int]$X = 0,
    [int]$Y = 0,
    [int]$W = 0,
    [int]$H = 0,
    [int]$Threshold = 55,
    [int]$ChromaDelta = 8
)

Add-Type -AssemblyName System.Drawing

if (-not ("T40Metrics" -as [type])) {
    Add-Type -TypeDefinition @'
using System;
using System.Globalization;

public static class T40Metrics
{
    // inkIsLight=true  -> 深色背景上的亮字：亮度高于阈值算墨迹
    // inkIsLight=false -> 浅色背景上的暗字：亮度低于阈值算墨迹
    public static string Analyze(byte[] px, int stride, int x0, int y0, int w, int h,
                                 bool inkIsLight, int threshold, int chromaDelta)
    {
        long ink = 0, chroma = 0, edgeCount = 0;
        double lumSum = 0, lumSqSum = 0, edgeSum = 0;
        var lum = new double[w * h];

        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++)
            {
                int o = (y0 + y) * stride + (x0 + x) * 4;
                int b = px[o], g = px[o + 1], r = px[o + 2];
                double l = 0.2126 * r + 0.7152 * g + 0.0722 * b;
                lum[y * w + x] = l;
                if (inkIsLight ? (l <= threshold) : (l >= threshold)) continue;
                ink++;
                int mn = Math.Min(r, Math.Min(g, b));
                int mx = Math.Max(r, Math.Max(g, b));
                if (mx - mn > chromaDelta) chroma++;
                lumSum += l; lumSqSum += l * l;
            }

        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++)
            {
                double l = lum[y * w + x];
                if (inkIsLight ? (l <= threshold) : (l >= threshold)) continue;
                double d = 0;
                if (x + 1 < w) d += Math.Abs(lum[y * w + x + 1] - l);
                if (y + 1 < h) d += Math.Abs(lum[(y + 1) * w + x] - l);
                edgeSum += d; edgeCount++;
            }

        double mean = ink > 0 ? lumSum / ink : 0;
        double std = ink > 0 ? Math.Sqrt(Math.Max(0, lumSqSum / ink - mean * mean)) : 0;
        return string.Format(CultureInfo.InvariantCulture,
            "ink={0} chroma={1} chromaRatio={2:F4} lumStd={3:F2} edge={4:F3}",
            ink, chroma, ink > 0 ? (double)chroma / ink : 0, std,
            edgeCount > 0 ? edgeSum / edgeCount : 0);
    }

    public static long InkInRowBand(byte[] px, int stride, int x0, int y0, int w, int h,
                                    bool inkIsLight, int threshold)
    {
        long ink = 0;
        for (int y = y0; y < y0 + h; y++)
            for (int x = x0; x < x0 + w; x++)
            {
                int o = y * stride + x * 4;
                int b = px[o], g = px[o + 1], r = px[o + 2];
                double l = 0.2126 * r + 0.7152 * g + 0.0722 * b;
                if (inkIsLight ? (l > threshold) : (l < threshold)) ink++;
            }
        return ink;
    }
}
'@
}

function Get-Pixels {
    param([string]$File)
    $bmp = [System.Drawing.Bitmap]::new($File)
    try {
        $rect = [System.Drawing.Rectangle]::new(0, 0, $bmp.Width, $bmp.Height)
        $data = $bmp.LockBits($rect,
            [System.Drawing.Imaging.ImageLockMode]::ReadOnly,
            [System.Drawing.Imaging.PixelFormat]::Format32bppArgb)
        try {
            $length = [Math]::Abs($data.Stride) * $bmp.Height
            $bytes = [byte[]]::new($length)
            [System.Runtime.InteropServices.Marshal]::Copy($data.Scan0, $bytes, 0, $length)
        }
        finally { $bmp.UnlockBits($data) }
        return [pscustomobject]@{
            Bytes = $bytes; Stride = $data.Stride; Width = $bmp.Width; Height = $bmp.Height
        }
    }
    finally { $bmp.Dispose() }
}

$inkIsLight = ($Mode -eq 'dark')

foreach ($file in $Path) {
    if (-not (Test-Path $file)) { Write-Host "MISSING $file"; continue }
    $img = Get-Pixels -File (Resolve-Path $file).Path
    $w = if ($W -gt 0) { $W } else { $img.Width - $X }
    $h = if ($H -gt 0) { $H } else { $img.Height - $Y }
    $row = [T40Metrics]::Analyze($img.Bytes, $img.Stride, $X, $Y, $w, $h, $inkIsLight, $Threshold, $ChromaDelta)
    [pscustomobject]@{
        file = (Split-Path $file -Leaf)
        mode = $Mode
        region = "$X,$Y ${w}x${h}"
        metrics = $row
    }
}
