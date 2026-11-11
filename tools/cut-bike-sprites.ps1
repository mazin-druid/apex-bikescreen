<#
  Cut a green-screen sprite sheet (one row of 7 lean frames: 45L 30L 15L upright 15R 30R 45R)
  into transparent PNGs the app uses: app/src/main/res/drawable-nodpi/bike_<style>_0..6.png

  Every frame is lined up on the rear tyre's contact patch (bottom centre of the output), so the
  bike doesn't jump when the app switches frames.

  Run:  powershell -ExecutionPolicy Bypass -File tools\cut-bike-sprites.ps1 -Sheet path\to\sheet.png -Style sport
#>
param(
    [Parameter(Mandatory)] [string]$Sheet,
    [Parameter(Mandatory)] [ValidatePattern('^[a-z]+$')] [string]$Style,
    [int]$Frames = 7
)
$ErrorActionPreference = "Stop"
Add-Type -ReferencedAssemblies System.Drawing -TypeDefinition @"
using System; using System.Drawing; using System.Drawing.Imaging; using System.Runtime.InteropServices; using System.Collections.Generic;
public static class BikeSprites {
    public static string Cut(string src, string outDir, string style, int frames) {
        int W, H; int[] px;
        using (var bmp = new Bitmap(src)) {
            W = bmp.Width; H = bmp.Height; px = new int[W * H];
            var d = bmp.LockBits(new Rectangle(0, 0, W, H), ImageLockMode.ReadOnly, PixelFormat.Format32bppArgb);
            Marshal.Copy(d.Scan0, px, 0, px.Length); bmp.UnlockBits(d);
        }
        // 1. key out the green: alpha from how much green beats red/blue; strip green spill from edges
        for (int i = 0; i < px.Length; i++) {
            int c = px[i], r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
            int m = Math.Max(r, b), spill = g - m;
            int a = spill >= 90 ? 0 : spill <= 25 ? 255 : (int)(255 * (1 - (spill - 25) / 65f));
            g = Math.Min(g, m);
            px[i] = (a << 24) | (r << 16) | (g << 8) | b;
        }
        Func<int, int, bool> solid = (x, y) => ((px[y * W + x] >> 24) & 255) > 128;
        // 2. split into frames by empty columns
        var segs = new List<int[]>(); int start = -1, gap = 0;
        for (int x = 0; x < W; x++) {
            int n = 0; for (int y = 0; y < H; y++) if (solid(x, y)) n++;
            if (n > 2) { if (start < 0) start = x; gap = 0; }
            else if (start >= 0 && ++gap >= 8) { segs.Add(new[] { start, x - gap }); start = -1; gap = 0; }
        }
        if (start >= 0) segs.Add(new[] { start, W - 1 });
        segs.RemoveAll(s => s[1] - s[0] < 40); // specks
        if (segs.Count != frames) return "Found " + segs.Count + " frames, expected " + frames + ". Leave clear green gaps between the bikes.";
        // 3. per frame: vertical extent and the tyre's contact point (middle of the lowest solid rows)
        var top = new int[frames]; var bot = new int[frames]; var cx = new int[frames];
        for (int f = 0; f < frames; f++) {
            int l = segs[f][0], r = segs[f][1]; top[f] = H; bot[f] = 0;
            for (int y = 0; y < H; y++) for (int x = l; x <= r; x++) if (solid(x, y)) { top[f] = Math.Min(top[f], y); bot[f] = Math.Max(bot[f], y); }
            long sum = 0; int cnt = 0;
            for (int y = bot[f] - 5; y <= bot[f]; y++) for (int x = l; x <= r; x++) if (solid(x, y)) { sum += x; cnt++; }
            cx[f] = (int)(sum / Math.Max(1, cnt));
        }
        // 4. one canvas size for all frames, contact patch at bottom centre
        int half = 0, tall = 0;
        for (int f = 0; f < frames; f++) {
            half = Math.Max(half, Math.Max(cx[f] - segs[f][0], segs[f][1] - cx[f]) + 2);
            tall = Math.Max(tall, bot[f] - top[f] + 3);
        }
        int cw = half * 2, ch = tall;
        for (int f = 0; f < frames; f++) {
            var o = new int[cw * ch];
            for (int y = top[f]; y <= bot[f]; y++) for (int x = segs[f][0]; x <= segs[f][1]; x++) {
                int ox = x - cx[f] + half, oy = y - bot[f] + ch - 2;
                if (ox >= 0 && ox < cw && oy >= 0 && oy < ch) o[oy * cw + ox] = px[y * W + x];
            }
            using (var ob = new Bitmap(cw, ch, PixelFormat.Format32bppArgb)) {
                var d = ob.LockBits(new Rectangle(0, 0, cw, ch), ImageLockMode.WriteOnly, PixelFormat.Format32bppArgb);
                Marshal.Copy(o, 0, d.Scan0, o.Length); ob.UnlockBits(d);
                ob.Save(System.IO.Path.Combine(outDir, "bike_" + style + "_" + f + ".png"), ImageFormat.Png);
            }
        }
        return "OK: " + frames + " frames, " + cw + "x" + ch + " each";
    }
}
"@
$out = Join-Path $PSScriptRoot "..\app\src\main\res\drawable-nodpi"
New-Item -ItemType Directory -Force $out | Out-Null
[BikeSprites]::Cut((Resolve-Path $Sheet).Path, (Resolve-Path $out).Path, $Style, $Frames)
