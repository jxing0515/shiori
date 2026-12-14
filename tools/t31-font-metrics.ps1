<#
T31 — objective metrics for the font-rendering screenshots.

Why: "looks blurry" is a judgement, but two of its causes are measurable in the PNG itself:

  * chroma    — pixels whose R/G/B channels differ. Grayscale AA produces ink where R=G=B;
                ClearType/subpixel AA produces coloured fringes on glyph edges. A ~0 ratio is
                direct evidence that the text was rasterised with grayscale AA.
  * contrast  — the luminance spread of the ink pixels (`lumStd`) and how much of the ink is
                really dark (`darkRatio`). Higher = fewer washed-out, half-covered pixels.
  * edge      — mean absolute luminance step between neighbouring ink pixels. Sharp stems and
                terminals keep this high; soft/gamma-heavy AA lowers it.

Usage (Windows PowerShell 7, reads the PNGs produced by `:desktop:fontProbe`):

    pwsh -File tools/t31-font-metrics.ps1 -Path docs/evidence/t31/render-default.png `
        -X 0 -Y 90 -W 1440 -H 310
#>
param(
    [Parameter(Mandatory = $true)][string[]]$Path,
    [int]$X = 0,
    [int]$Y = 0,
    [int]$W = 0,
    [int]$H = 0
)

Add-Type -AssemblyName System.Drawing

# The pixel loop lives in C# (PowerShell per-pixel is far too slow), but it takes a plain byte[]
# so it needs no System.Drawing reference at compile time.
if (-not ("T31ImageMetrics" -as [type])) {
    Add-Type -TypeDefinition @'
using System;
using System.Globalization;

public static class T31ImageMetrics
{
    public static double[] Luma(byte[] px, int stride, int w, int h)
    {
        var lum = new double[w * h];
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++)
            {
                int o = y * stride + x * 4;
                lum[y * w + x] = 0.2126 * px[o + 2] + 0.7152 * px[o + 1] + 0.0722 * px[o];
            }
        return lum;
    }

    public static string Analyze(byte[] px, int stride, int x0, int y0, int w, int h)
    {
        long ink = 0, chroma = 0, dark = 0, edgeCount = 0;
        double lumSum = 0, lumSqSum = 0, edgeSum = 0;
        var lum = new double[w * h];

        for (int y = 0; y < h; y++)
        {
            for (int x = 0; x < w; x++)
            {
                int o = (y0 + y) * stride + (x0 + x) * 4;
                int b = px[o], g = px[o + 1], r = px[o + 2];
                double l = 0.2126 * r + 0.7152 * g + 0.0722 * b;
                lum[y * w + x] = l;
                int mn = Math.Min(r, Math.Min(g, b));
                int mx = Math.Max(r, Math.Max(g, b));
                bool isInk = (l < 245) || (mx - mn) > 12;
                if (!isInk) continue;
                ink++;
                if (mx - mn > 8) chroma++;
                if (l < 96) dark++;
                lumSum += l; lumSqSum += l * l;
            }
        }

        for (int y = 0; y < h; y++)
        {
            for (int x = 0; x < w; x++)
            {
                double l = lum[y * w + x];
                if (l >= 245) continue;
                double d = 0;
                if (x + 1 < w) d += Math.Abs(lum[y * w + x + 1] - l);
                if (y + 1 < h) d += Math.Abs(lum[(y + 1) * w + x] - l);
                edgeSum += d; edgeCount++;
            }
        }

        double mean = ink > 0 ? lumSum / ink : 0;
        double std = ink > 0 ? Math.Sqrt(Math.Max(0, lumSqSum / ink - mean * mean)) : 0;
        return string.Format(CultureInfo.InvariantCulture,
            "ink={0} chroma={1} chromaRatio={2:F4} lumStd={3:F2} darkRatio={4:F4} edge={5:F3}",
            ink, chroma, ink > 0 ? (double)chroma / ink : 0, std,
            ink > 0 ? (double)dark / ink : 0, edgeCount > 0 ? edgeSum / edgeCount : 0);
    }
}
'@
}

function Get-Pixels {
    param([string]$File)
    $bmp = [System.Drawing.Bitmap]::new($File)
    try {
        $rect = [System.Drawing.Rectangle]::new(0, 0, $bmp.Width, $bmp.Height)
        $data = $bmp.LockBits(
            $rect,
            [System.Drawing.Imaging.ImageLockMode]::ReadOnly,
            [System.Drawing.Imaging.PixelFormat]::Format32bppArgb)
        try {
            $length = [Math]::Abs($data.Stride) * $bmp.Height
            $bytes = [byte[]]::new($length)
            [System.Runtime.InteropServices.Marshal]::Copy($data.Scan0, $bytes, 0, $length)
        }
        finally { $bmp.UnlockBits($data) }
        return [pscustomobject]@{ Bytes = $bytes; Stride = $data.Stride; Width = $bmp.Width; Height = $bmp.Height }
    }
    finally { $bmp.Dispose() }
}

foreach ($file in $Path) {
    if (-not (Test-Path $file)) { Write-Host "MISSING $file"; continue }
    $img = Get-Pixels -File (Resolve-Path $file).Path
    $w = if ($W -gt 0) { $W } else { $img.Width - $X }
    $h = if ($H -gt 0) { $H } else { $img.Height - $Y }
    $row = [T31ImageMetrics]::Analyze($img.Bytes, $img.Stride, $X, $Y, $w, $h)
    [pscustomobject]@{ file = (Split-Path $file -Leaf); metrics = $row }
}
