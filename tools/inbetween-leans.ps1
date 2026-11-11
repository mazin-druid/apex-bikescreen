<#
  Draw in-between lean frames with RIFE (AI frame interpolation) so leaning looks hand-animated:
  7 painted leans with 3 in-betweens per gap become 25 frames, one every 3.75 degrees.

  Needs RIFE unzipped in tools/rife (rife-ncnn-vulkan, MIT). Works on the riding-cycle frame 0 of
  each lean (bike_<style>_<lean>_0.png); writes the result back through cut-bike-sprites.ps1.

  Run:  powershell -ExecutionPolicy Bypass -File tools\inbetween-leans.ps1 -Style sport -Steps 3
#>
param(
    [ValidatePattern('^[a-z]+$')] [string]$Style = "sport",
    [int]$Steps = 3,
    [string]$Model = "rife-v4.6",
    [int]$Gpu = 1
)
$ErrorActionPreference = "Stop"
Add-Type -AssemblyName System.Drawing
$res = Resolve-Path (Join-Path $PSScriptRoot "..\app\src\main\res\drawable-nodpi")
$rifeDir = Get-ChildItem (Join-Path $PSScriptRoot "rife") -Directory | Where-Object { Test-Path (Join-Path $_.FullName "rife-ncnn-vulkan.exe") } | Select-Object -First 1
if (-not $rifeDir) { throw "RIFE not found in tools\rife" }
$rife = Join-Path $rifeDir.FullName "rife-ncnn-vulkan.exe"
$work = Join-Path ([IO.Path]::GetTempPath()) "bikescreen-inbetween"
Remove-Item -Recurse -Force $work -ErrorAction SilentlyContinue
New-Item -ItemType Directory $work | Out-Null

# the painted leans, in order (only the originals: _<lean>_0 where lean counts up from 0)
$src = @(); $i = 0
while (Test-Path (Join-Path $res "bike_${Style}_${i}_0.png")) { $src += (Join-Path $res "bike_${Style}_${i}_0.png"); $i++ }
if ($src.Count -lt 2) { throw "Need at least 2 lean frames for $Style" }
$green = [System.Drawing.Color]::FromArgb(255, 0, 255, 0)

# 1. RIFE ignores transparency: put each frame on flat green
$flat = @()
for ($k = 0; $k -lt $src.Count; $k++) {
    $img = [System.Drawing.Image]::FromFile($src[$k])
    $bmp = New-Object System.Drawing.Bitmap $img.Width, $img.Height, ([System.Drawing.Imaging.PixelFormat]::Format24bppRgb) # RIFE misreads alpha PNGs
    $g = [System.Drawing.Graphics]::FromImage($bmp); $g.Clear($green); $g.DrawImage($img, 0, 0, $img.Width, $img.Height); $g.Dispose(); $img.Dispose()
    $p = Join-Path $work "orig_$k.png"; $bmp.Save($p, [System.Drawing.Imaging.ImageFormat]::Png); $bmp.Dispose()
    $flat += $p
}

# 2. in-betweens for every gap
$sequence = @()
for ($k = 0; $k -lt $flat.Count; $k++) {
    $sequence += $flat[$k]
    if ($k -eq $flat.Count - 1) { break }
    for ($j = 1; $j -le $Steps; $j++) {
        $t = [math]::Round($j / ($Steps + 1), 4)
        $out = Join-Path $work "mid_${k}_$j.png"
        # RIFE reports progress on stderr; don't treat that as failure. GPU 1 = the NVIDIA card here
        $ErrorActionPreference = "Continue"
        & $rife -0 $flat[$k] -1 $flat[$k + 1] -o $out -m (Join-Path $rifeDir.FullName $Model) -s $t -g $Gpu 2>&1 | Out-Null
        $ErrorActionPreference = "Stop"
        if (-not (Test-Path $out)) { throw "RIFE failed between lean $k and $($k + 1)" }
        $sequence += $out
    }
}

# 3. one row on green with gaps, then the usual cutter keys and aligns them
$first = [System.Drawing.Image]::FromFile($sequence[0]); $cw = $first.Width; $ch = $first.Height; $first.Dispose()
$gap = 40
$sheet = New-Object System.Drawing.Bitmap (($cw + $gap) * $sequence.Count + $gap), ($ch + 2 * $gap)
$g = [System.Drawing.Graphics]::FromImage($sheet); $g.Clear($green)
for ($n = 0; $n -lt $sequence.Count; $n++) {
    $img = [System.Drawing.Image]::FromFile($sequence[$n]); $g.DrawImage($img, $gap + $n * ($cw + $gap), $gap, $cw, $ch); $img.Dispose()
}
$g.Dispose()
$sheetPath = Join-Path $work "sheet.png"; $sheet.Save($sheetPath, [System.Drawing.Imaging.ImageFormat]::Png); $sheet.Dispose()
& (Join-Path $PSScriptRoot "cut-bike-sprites.ps1") -Sheet $sheetPath -Style $Style -Leans $sequence.Count
