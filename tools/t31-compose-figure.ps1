<#
T31 — build a labelled, nearest-neighbour-magnified comparison sheet from probe screenshots.

All probe screenshots are 1440×1080 at the same density, so cutting the *same* text rectangle out
of two of them and stacking the crops at the same zoom gives a like-for-like visual comparison (no
resampling, no scaling differences).

Usage:

    pwsh -File tools/t31-compose-figure.ps1 `
        -Paths docs/evidence/t31/render-default.png,docs/evidence/t31/render-software.png `
        -Labels "renderApi=default (Direct3D)","renderApi=SOFTWARE" `
        -Rects "20,144,700,56;20,144,700,56" `
        -Scale 2 -Out docs/evidence/t31/fig-backend.png
#>
param(
    [Parameter(Mandatory = $true)][string[]]$Paths,
    [Parameter(Mandatory = $true)][string[]]$Labels,
    [Parameter(Mandatory = $true)][string]$Rects,
    [int]$Scale = 2,
    [Parameter(Mandatory = $true)][string]$Out,
    [string]$Title = ""
)

Add-Type -AssemblyName System.Drawing

$rectSpecs = $Rects -split ';' | Where-Object { $_ -ne '' }
if ($rectSpecs.Count -ne $Paths.Count) {
    throw "Need one rect per image: $($rectSpecs.Count) rects vs $($Paths.Count) images"
}

$parsed = foreach ($spec in $rectSpecs) {
    $p = $spec -split ','
    [System.Drawing.Rectangle]::new([int]$p[0], [int]$p[1], [int]$p[2], [int]$p[3])
}

$labelWidth = 300
$pad = 8
$rowGap = 6
$titleHeight = if ($Title -ne "") { 30 } else { 0 }

$scaled = for ($i = 0; $i -lt $parsed.Count; $i++) {
    [pscustomobject]@{
        W = $parsed[$i].Width * $Scale
        H = $parsed[$i].Height * $Scale
    }
}
$canvasW = $labelWidth + ($scaled | Measure-Object -Property W -Maximum).Maximum + $pad * 3
$canvasH = $titleHeight + $pad + (($scaled | Measure-Object -Property H -Sum).Sum) + ($rowGap * ($scaled.Count - 1)) + $pad

$canvas = [System.Drawing.Bitmap]::new($canvasW, $canvasH, [System.Drawing.Imaging.PixelFormat]::Format32bppArgb)
$g = [System.Drawing.Graphics]::FromImage($canvas)
try {
    $g.Clear([System.Drawing.Color]::FromArgb(232, 234, 237))
    $g.InterpolationMode = [System.Drawing.Drawing2D.InterpolationMode]::NearestNeighbor
    $g.PixelOffsetMode = [System.Drawing.Drawing2D.PixelOffsetMode]::Half
    $g.TextRenderingHint = [System.Drawing.Text.TextRenderingHint]::ClearTypeGridFit

    $font = [System.Drawing.Font]::new("Microsoft YaHei UI", 11, [System.Drawing.FontStyle]::Regular, [System.Drawing.GraphicsUnit]::Pixel)
    $titleFont = [System.Drawing.Font]::new("Microsoft YaHei UI", 15, [System.Drawing.FontStyle]::Bold, [System.Drawing.GraphicsUnit]::Pixel)
    $brush = [System.Drawing.Brushes]::Black
    try {
        if ($Title -ne "") {
            $g.DrawString($Title, $titleFont, $brush, [float]($pad), [float]$pad)
        }

        $y = $titleHeight + $pad
        for ($i = 0; $i -lt $parsed.Count; $i++) {
            $img = [System.Drawing.Bitmap]::new((Resolve-Path $Paths[$i]).Path)
            try {
                $g.DrawString($Labels[$i], $font, $brush, [float]$pad, [float]($y + 4))

                $dst = [System.Drawing.Rectangle]::new($labelWidth, $y, $parsed[$i].Width * $Scale, $parsed[$i].Height * $Scale)
                $src = [System.Drawing.Rectangle]::new($parsed[$i].X, $parsed[$i].Y, $parsed[$i].Width, $parsed[$i].Height)
                $g.DrawImage($img, $dst, $src, [System.Drawing.GraphicsUnit]::Pixel)

                $pen = [System.Drawing.Pen]::new([System.Drawing.Color]::FromArgb(180, 180, 185))
                try { $g.DrawRectangle($pen, $dst) } finally { $pen.Dispose() }
            }
            finally { $img.Dispose() }
            $y += $scaled[$i].H + $rowGap
        }
    }
    finally { $font.Dispose(); $titleFont.Dispose() }
}
finally { $g.Dispose() }

$outPath = [System.IO.Path]::GetFullPath($Out)
[System.IO.Directory]::CreateDirectory([System.IO.Path]::GetDirectoryName($outPath)) | Out-Null
$canvas.Save($outPath, [System.Drawing.Imaging.ImageFormat]::Png)
$canvas.Dispose()
Write-Host "FIGURE $outPath (${canvasW}x${canvasH})"
