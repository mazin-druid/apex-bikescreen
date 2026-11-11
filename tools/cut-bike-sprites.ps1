<#
  Cut a green-screen sprite sheet into the transparent frames the app uses:
      app/src/main/res/drawable-nodpi/bike_<style>_<lean>_<cycle>.png

  Sheet layout: COLUMNS are lean angles, evenly spaced from 45 deg left to 45 deg right (7 or 13);
  ROWS are the riding cycle (wheel turning, suspension, fabric), played at 24 fps while moving.
  A single row is fine (no cycle). Leave clear green gaps between all the bikes.

  Every frame is lined up on the rear tyre's contact patch (bottom centre of the output), so the
  bike doesn't jump when the app switches frames.

  Run:  powershell -ExecutionPolicy Bypass -File tools\cut-bike-sprites.ps1 -Sheet sheet.png -Style sport -Leans 7
#>
param(
    [Parameter(Mandatory)] [string]$Sheet,
    [Parameter(Mandatory)] [ValidatePattern('^[a-z]+$')] [string]$Style,
    [int]$Leans = 7
)
$ErrorActionPreference = "Stop"
Add-Type -ReferencedAssemblies System.Drawing -TypeDefinition @"
using System; using System.Drawing; using System.Drawing.Imaging; using System.Runtime.InteropServices; using System.Collections.Generic;
public static class BikeSprites {
    static int W, H; static int[] px;
    static bool Solid(int x, int y) { return ((px[y * W + x] >> 24) & 255) > 128; }

    // runs of "occupied" positions along one axis, split by gaps of at least minGap, dropping specks
    static List<int[]> Runs(int len, Func<int, bool> occupied, int minGap, int minSize) {
        var runs = new List<int[]>(); int start = -1, gap = 0;
        for (int i = 0; i < len; i++) {
            if (occupied(i)) { if (start < 0) start = i; gap = 0; }
            else if (start >= 0 && ++gap >= minGap) { runs.Add(new[] { start, i - gap }); start = -1; gap = 0; }
        }
        if (start >= 0) runs.Add(new[] { start, len - 1 });
        runs.RemoveAll(r => r[1] - r[0] < minSize);
        return runs;
    }

    public static string Cut(string src, string outDir, string style, int leans) {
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
        // 2. rows of bikes (by empty horizontal bands), then the bikes in each row (by empty columns)
        var rows = Runs(H, y => { int n = 0; for (int x = 0; x < W; x++) if (Solid(x, y)) n++; return n > 2; }, 8, 40);
        var cells = new List<int[]>(); // lean, cycle, left, right, top, bottom
        for (int ri = 0; ri < rows.Count; ri++) {
            int y0 = rows[ri][0], y1 = rows[ri][1];
            var cols = Runs(W, x => { int n = 0; for (int y = y0; y <= y1; y++) if (Solid(x, y)) n++; return n > 2; }, 8, 40);
            if (cols.Count != leans) return "Row " + (ri + 1) + ": found " + cols.Count + " bikes, expected " + leans + ". Leave clear green gaps between the bikes.";
            for (int ci = 0; ci < leans; ci++) cells.Add(new[] { ci, ri, cols[ci][0], cols[ci][1], y0, y1 });
        }
        // 3. per cell: tight vertical extent and the tyre's contact point (middle of the lowest solid rows)
        var cx = new int[cells.Count]; var top = new int[cells.Count]; var bot = new int[cells.Count];
        for (int k = 0; k < cells.Count; k++) {
            var c = cells[k]; top[k] = H; bot[k] = 0;
            for (int y = c[4]; y <= c[5]; y++) for (int x = c[2]; x <= c[3]; x++) if (Solid(x, y)) { top[k] = Math.Min(top[k], y); bot[k] = Math.Max(bot[k], y); }
            long sum = 0; int cnt = 0;
            for (int y = bot[k] - 5; y <= bot[k]; y++) for (int x = c[2]; x <= c[3]; x++) if (Solid(x, y)) { sum += x; cnt++; }
            cx[k] = (int)(sum / Math.Max(1, cnt));
        }
        // 4. one canvas size for every frame, contact patch at bottom centre
        int half = 0, tall = 0;
        for (int k = 0; k < cells.Count; k++) {
            half = Math.Max(half, Math.Max(cx[k] - cells[k][2], cells[k][3] - cx[k]) + 2);
            tall = Math.Max(tall, bot[k] - top[k] + 3);
        }
        int cw = half * 2, ch = tall;
        foreach (var old in System.IO.Directory.GetFiles(outDir, "bike_" + style + "_*.png")) System.IO.File.Delete(old);
        for (int k = 0; k < cells.Count; k++) {
            var o = new int[cw * ch];
            for (int y = top[k]; y <= bot[k]; y++) for (int x = cells[k][2]; x <= cells[k][3]; x++) {
                int ox = x - cx[k] + half, oy = y - bot[k] + ch - 2;
                if (ox >= 0 && ox < cw && oy >= 0 && oy < ch) o[oy * cw + ox] = px[y * W + x];
            }
            using (var ob = new Bitmap(cw, ch, PixelFormat.Format32bppArgb)) {
                var d = ob.LockBits(new Rectangle(0, 0, cw, ch), ImageLockMode.WriteOnly, PixelFormat.Format32bppArgb);
                Marshal.Copy(o, 0, d.Scan0, o.Length); ob.UnlockBits(d);
                ob.Save(System.IO.Path.Combine(outDir, "bike_" + style + "_" + cells[k][0] + "_" + cells[k][1] + ".png"), ImageFormat.Png);
            }
        }
        return "OK: " + leans + " leans x " + rows.Count + " cycle frames, " + cw + "x" + ch + " each";
    }
}
"@
$out = Join-Path $PSScriptRoot "..\app\src\main\res\drawable-nodpi"
New-Item -ItemType Directory -Force $out | Out-Null
[BikeSprites]::Cut((Resolve-Path $Sheet).Path, (Resolve-Path $out).Path, $Style, $Leans)
