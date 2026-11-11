<#
  BikeScreen speed slider — drag to fake riding speed on the bench.

  Sends the speed to the MAIN phone (debug build of BikeScreen) over adb; the main phone passes it
  to the bike screen exactly like real GPS speed. Real GPS is ignored until you press "Real GPS".

  Run:   powershell -ExecutionPolicy Bypass -File tools\speed-slider.ps1
#>
Add-Type -AssemblyName System.Windows.Forms
Add-Type -AssemblyName System.Drawing

# adb from the Android SDK, or from PATH
$adb = Join-Path $env:LOCALAPPDATA "Android\Sdk\platform-tools\adb.exe"
if (-not (Test-Path $adb)) { $adb = "adb" }

function Get-Phones {
    $lines = & $adb devices 2>$null | Select-Object -Skip 1 | Where-Object { $_ -match "\tdevice$" }
    foreach ($l in $lines) {
        $serial = ($l -split "\t")[0]
        $model = (& $adb -s $serial shell getprop ro.product.model 2>$null) -join ""
        [pscustomobject]@{ Serial = $serial; Label = "$($model.Trim())  ($serial)" }
    }
}

function Send-Sim([string]$serial, [string]$extras) {
    if (-not $serial) { return }
    # async so dragging never stutters while adb runs
    Start-Process -FilePath $adb -ArgumentList "-s $serial shell am broadcast -a dev.bikescreen.SIM $extras" `
        -WindowStyle Hidden | Out-Null
}

# ---------- window ----------
$bg = [System.Drawing.Color]::FromArgb(21, 23, 27)
$card = [System.Drawing.Color]::FromArgb(35, 39, 44)
$chalk = [System.Drawing.Color]::FromArgb(236, 238, 240)
$dust = [System.Drawing.Color]::FromArgb(154, 161, 169)
$sign = [System.Drawing.Color]::FromArgb(255, 198, 41)

$form = New-Object System.Windows.Forms.Form
$form.Text = "BikeScreen speed"
$form.ClientSize = New-Object System.Drawing.Size(460, 330)
$form.BackColor = $bg
$form.FormBorderStyle = "FixedSingle"
$form.MaximizeBox = $false
$form.StartPosition = "CenterScreen"
$form.TopMost = $true

$phoneLabel = New-Object System.Windows.Forms.Label
$phoneLabel.Text = "Main phone"
$phoneLabel.ForeColor = $dust
$phoneLabel.Location = New-Object System.Drawing.Point(20, 16)
$phoneLabel.AutoSize = $true
$form.Controls.Add($phoneLabel)

$phones = New-Object System.Windows.Forms.ComboBox
$phones.DropDownStyle = "DropDownList"
$phones.Location = New-Object System.Drawing.Point(20, 38)
$phones.Size = New-Object System.Drawing.Size(420, 28)
$phones.BackColor = $card
$phones.ForeColor = $chalk
$form.Controls.Add($phones)
$found = @(Get-Phones)
foreach ($p in $found) { [void]$phones.Items.Add($p.Label) }
# pick the OnePlus by default if it's there, otherwise the first phone
$default = [array]::FindIndex($found, [Predicate[object]]{ param($p) $p.Label -match "CPH|OnePlus" })
if ($phones.Items.Count -gt 0) { $phones.SelectedIndex = [Math]::Max(0, $default) }
function Selected-Serial { if ($phones.SelectedIndex -ge 0) { $found[$phones.SelectedIndex].Serial } }

$readout = New-Object System.Windows.Forms.Label
$readout.Font = New-Object System.Drawing.Font("Segoe UI", 44, [System.Drawing.FontStyle]::Bold)
$readout.ForeColor = $chalk
$readout.Location = New-Object System.Drawing.Point(16, 74)
$readout.Size = New-Object System.Drawing.Size(420, 80)
$readout.Text = "0 km/h"
$form.Controls.Add($readout)

$slider = New-Object System.Windows.Forms.TrackBar
$slider.Minimum = 0
$slider.Maximum = 140
$slider.TickFrequency = 10
$slider.LargeChange = 10
$slider.SmallChange = 1
$slider.Location = New-Object System.Drawing.Point(16, 160)
$slider.Size = New-Object System.Drawing.Size(428, 45)
$slider.BackColor = $bg
$form.Controls.Add($slider)

$leanout = New-Object System.Windows.Forms.Label
$leanout.Font = New-Object System.Drawing.Font("Segoe UI", 16, [System.Drawing.FontStyle]::Bold)
$leanout.ForeColor = $sign
$leanout.Location = New-Object System.Drawing.Point(300, 100)
$leanout.Size = New-Object System.Drawing.Size(150, 34)
$leanout.TextAlign = "MiddleRight"
$leanout.Text = "upright"
$form.Controls.Add($leanout)
$readout.Size = New-Object System.Drawing.Size(280, 80)

$hint = New-Object System.Windows.Forms.Label
$hint.Text = "Up/Down: speed  -  Left/Right: lean 5 deg  -  Space: upright"
$hint.ForeColor = $dust
$hint.Location = New-Object System.Drawing.Point(20, 208)
$hint.AutoSize = $true
$form.Controls.Add($hint)

function New-Button($text, $x, $color, $fore) {
    $b = New-Object System.Windows.Forms.Button
    $b.Text = $text
    $b.Location = New-Object System.Drawing.Point($x, 248)
    $b.Size = New-Object System.Drawing.Size(130, 52)
    $b.FlatStyle = "Flat"
    $b.FlatAppearance.BorderSize = 0
    $b.BackColor = $color
    $b.ForeColor = $fore
    $b.Font = New-Object System.Drawing.Font("Segoe UI", 11, [System.Drawing.FontStyle]::Bold)
    $form.Controls.Add($b)
    $b.Add_Click({ $slider.Focus() }) # hand the arrow keys back to riding
    $b
}
$form.Add_Shown({ $slider.Focus() })
$phones.Add_SelectedIndexChanged({ $slider.Focus() })
$stopBtn = New-Button "Stop (0)" 20 $card $chalk
$cityBtn = New-Button "City 40" 165 $card $chalk
$gpsBtn  = New-Button "Real GPS" 310 $sign ([System.Drawing.Color]::FromArgb(18, 20, 22))

# ---------- behaviour ----------
$script:lastSent = -1

$slider.Add_ValueChanged({ $readout.Text = "$($slider.Value) km/h" })

# Send at most ~5 times a second while dragging (and once more when it settles).
$timer = New-Object System.Windows.Forms.Timer
$timer.Interval = 200
$timer.Add_Tick({
    if ($slider.Value -ne $script:lastSent) {
        $script:lastSent = $slider.Value
        Send-Sim (Selected-Serial) "--ei kmh $($slider.Value)"
    }
})
$timer.Start()

# Keys go to the window first: Up/Down ride the speed, Left/Right lean, Space sits upright.
$script:lean = 0
function Set-Lean([int]$deg) {
    $script:lean = [Math]::Max(-60, [Math]::Min(60, $deg))
    $leanout.Text = if ($script:lean -eq 0) { "upright" } elseif ($script:lean -lt 0) { "< $(-$script:lean) deg" } else { "$($script:lean) deg >" }
    Send-Sim (Selected-Serial) "--ei lean $($script:lean)"
}
$form.KeyPreview = $true
$form.Add_KeyDown({
    $k = $_.KeyCode
    switch ($k) {
        "Up"    { $slider.Value = [Math]::Min($slider.Maximum, $slider.Value + 1) }
        "Down"  { $slider.Value = [Math]::Max($slider.Minimum, $slider.Value - 1) }
        "Left"  { Set-Lean ($script:lean - 5) }
        "Right" { Set-Lean ($script:lean + 5) }
        "Space" { Set-Lean 0 }
        default { return }
    }
    $_.SuppressKeyPress = $true # don't let the slider also move on Left/Right
    $_.Handled = $true
})

$stopBtn.Add_Click({ $slider.Value = 0 })
$cityBtn.Add_Click({ $slider.Value = 40 })
$gpsBtn.Add_Click({
    Send-Sim (Selected-Serial) "--ez gps true --ez leanoff true"
    $script:lean = 0; $leanout.Text = "auto"
    $script:lastSent = $slider.Value   # don't immediately re-send the slider value
    $readout.Text = "Real GPS"
})

if ($phones.Items.Count -eq 0) {
    [System.Windows.Forms.MessageBox]::Show("No phone found over USB. Plug in the main phone with USB debugging on, then start this again.", "BikeScreen speed") | Out-Null
}

[void]$form.ShowDialog()
$timer.Stop()
