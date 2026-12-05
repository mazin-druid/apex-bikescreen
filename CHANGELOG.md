# Changelog

All notable changes to BikeScreen. Versions are the app's `versionName`;
each debug APK is named `BikeScreen-v<version>-debug.apk`.

## v0.59.0
- **Older phones as the bike screen:** Apex now installs on Android 10 and 11. On those phones only
  "Bike screen" can be chosen (the main phone and "Just this phone" still need Android 12+). Menus
  use a solid background instead of the frosted-glass blur there. Not yet tested on a real Android
  10/11 phone.
- Android 10: the status and navigation bars hide again after a popup closes.
- If Bluetooth is on but the phone's chip can't be found by other phones, the bike screen says so
  instead of "Turn on Bluetooth".

## v0.58.1
- **Lock touch, for rain:** a Control Center tile on the bike screen. While locked the screen ignores
  every touch (turns, speed and music keep updating). Hold a volume button to unlock; a short
  press still changes the volume.
- Ride report chart: on portrait screens the height label shortens to "Height range 137 m" instead
  of running into the speed label.

## v0.58.0
- **Stats for commuters, everyday riders and enthusiasts.** The ride report is split into Trip,
  Riding and Records; empty sections hide.
  - **Trip:** "Same trip": a ride that starts and ends where earlier ones did (and is about as long)
    shows "21 min · 5 min faster than usual" against their usual time. **In traffic:** minutes
    under 15 km/h, stops included. Fuel, highest point, after dark.
  - **Riding:** lean, smoothness, harsh moments, **corners per km**, hardest corner and stop.
  - **Records:** **fastest km**, 0-60, 0-100. Fastest km is also a personal best.
- **Rides list totals:** this week and this month (km and rides), riding hours this month, fuel
  spent this month (once mileage is set), riding streak in days, longest ride.

## v0.57.0
- **Personal bests.** A ride that beats your earlier rides says so: top speed, lean, 0-60, 0-100,
  longest ride, most climbing. On the bike's end-of-ride card ("New best: ...") and at the top of
  the ride report.
- **Fuel and cost per ride.** Tap Fuel in any ride report, enter your bike's mileage (km per litre)
  and the fuel price once; every report then shows litres used and what it cost, in your currency.

## v0.56.0
- **Ride reports show stops:** how many times you stopped (3 s or more between moving) and for how
  long. Waiting before setting off or after arriving doesn't count.
- **Hard braking and hard acceleration are marked on the route map**, with a legend.
- **Speed and height chart** under the map, along the ride's distance.
- **Height you can trust:** height is now above sea level (raw GPS height is 60-100 m off in India),
  fixes with poor height accuracy are skipped, readings are smoothed, and climb counts only in
  8 m steps, so a flat road no longer adds up to a big climb. New: Descended. Highest point needs
  Android 14+.

## v0.55.0
- **No more black bands on the bike's map.** The status bar (blanked by ColorOS while sharing) and
  the camera cutout strip are cropped off; the map fills the width.
- **Much quicker touch on the mirrored map.** Your finger is followed live instead of replayed after
  you lift it; the bike shows each picture the moment it's decoded (the last frame of a drag used
  to wait up to 0.1 s); Snapdragon phones encode in low-latency mode. Phone-to-bike picture time is
  now about 21 ms (was about 40). A soft dot answers your finger on the bike straight away.
- **Resizing the split doesn't freeze the map any more.** A connection given up on mid-drag could
  hold the phone's screen forever; the newest connection now always takes over, and the picture
  keeps its shape while it reconnects.
- **Recovers by itself when the phone's Wi-Fi blips**: 4 s with no picture means reconnect.
- **Frosted glass, like ColorOS:** the main phone's tab bar (with a pill that glides to the tab you
  tap), the bike's Control Center, and every dialog blur what's behind them.
- **Apex asks for Auto-rotate** on the main phone when it's off, so the phone can turn to match the
  bike screen.

## v0.54.0
- **New look, like ColorOS.** Settings-style grouped rows with switches, large titles, a blue
  accent and a new logo, on the main phone, the bike screen and Just this phone. The phones follow
  their own light/dark setting.
- **The bike screen goes light by day and dark at night** (light 7:00 to 18:00), whatever the
  bike phone's own theme.
- **Smoother motion.** Pages glide in and out, rows sink a little when tapped, switches stretch as
  they flip, tab icons bounce.
- **Apex asks for Bluetooth, Wi-Fi and Location** when you open it, and again when you come back
  after turning one off, instead of trying to connect and failing.
- **Reconnects in 6 to 9 seconds after the bike app restarts** (was about 2 minutes). The main
  phone now notices the bike screen advertising again and drops the dead link.
- **Simple casting turns the main phone to match the bike screen**, so the map fills it in
  landscape; the phone's own rotation comes back when sharing stops.

## v0.53.0
- **Just this phone.** A third choice in "Which phone is this?": one phone on the handlebar. Start
  ride opens Google Maps with a small bubble over it showing speed, lean and ride time. Drag it
  anywhere; tap it for Stop ride and Open Apex. Stopping saves the ride and opens its report. Music
  and calls stay in Android's own notification shade. Needs "Display over other apps".
- **Simple casting is the default.** Apps on the bike work without Developer options (screen
  recording plus Touch control). **Screen-off mode** is now an optional last step in Setup; once
  it's set up Apex always uses it, and falls back to Simple when it can't start.
- **Apex asks for what's missing every time you open it** or come back to it: permissions,
  notification access, battery, Touch control, Location. One ask per visit; Later never loops.
- **Saving the bike Wi-Fi.** When Android won't save it from Apex (One UI, or the "Save this
  network?" sheet with unreadable colours on ColorOS, which is Android's own screen), the bike shows
  a Wi-Fi QR: scan it with the phone's camera and tap Join. Apex notices the phone joined by
  itself and carries on. The bike's Wi-Fi now keeps the same address across restarts, so
  "Always allow" for Wireless debugging is asked once.
- **Bike screen:** music controls in the floating ball's menu (prev, play, next, volume). In split
  screen the music card restacks when narrow, and the Map panel draws Maps smaller so its own
  buttons don't cover the map.
- A short ride's average speed no longer shows above its top speed.
- Switching away from Main phone stops the Screen-off helper (it kept Google Maps on an invisible
  screen).

## v0.52.0
- **No Bluetooth pairing prompts.** Apex has its own link: the bike's QR carries a secret key, the
  two phones prove they both have it, and every message is encrypted (AES-GCM, fresh keys each
  connection). Scanning the bike's code is the whole pairing. Bikes in Nearby say "Scan its code".
  Bikes saved by older versions need their code scanned once. The bike's QR changed format, so both
  phones need this version.
- **Set up everything (once).** One step on the main phone replaces four: pair Apex with the phone's
  own Wireless debugging, by pointing "Pair device with QR code" at the bike screen (nothing to
  type). Apex then turns on notification access, Touch control, battery unrestricted and dark mode
  itself. Without the bike linked it falls back to the 6-digit code, asked for only once the code is
  on screen. Wireless debugging needs a Wi-Fi the phone joined itself, so Setup first asks to
  **save the bike's Wi-Fi** as a normal network ("Save this network?"). On the road the phone then
  joins it by itself, keeps internet on mobile data, and Wireless debugging works without any home
  Wi-Fi. Apex steps off its own bike connection for a few seconds while saving and pairing.
- Forget no longer sends you to Bluetooth settings (there's no Bluetooth pairing to undo).
- Touch control is seen as on after Setup restarts it (it used to look off until Apex restarted).

## v0.51.0
- **Change phone role on the bike.** Control Center has a Change role tile, and Back on the bike's
  home screen asks "Leave bike screen?". Leave stops the link and opens "Which phone is this?".
- **Turns | Map on the main panel.** Map shows the live Google Maps inside the panel, beside music
  and apps, with a Full screen button. Without app sharing it says how to turn it on.
- **Drag to resize.** A bar between the main panel and music: drag it anywhere. Remembered per
  orientation. A tall music card switches to big cover with buttons along the bottom.
- Fresh bike install now shows its pairing QR straight away (it used to wait for Bluetooth and an
  app restart). The bike's checklist now says when Bluetooth is off.
- Pairing hint on the bike: Android shows the bike's pairing prompt only as a notification behind
  Apex, so the bike says to pull down and tap Pair.
- Screen sharing asks for the entire screen on Android 14+ (no more "Share one app" default).
- Notification access and Touch control Fix open Apex's own switch where the phone allows it.
- Main phone's home card button says Fix, matching the hints.
- Control Center fits landscape again with the new tile: 4 across, two rows, Volume visible.
- Bike setup: the battery prompt now shows on top of the bike screen (it used to open behind it).
- Mirror mode opens the app itself when Touch control is off, where Android allows it (right after
  Share screen). Touch control's text now says it's what lets the bike open Maps and apps.

## v0.49.0
- **No Shizuku needed.** BikeScreen has its own adb: pair once with Wireless debugging (6-digit
  code typed into a notification), then it starts its projection helper by itself as the shell user.
  Apps run on a hidden display and the main phone's panel is truly off while riding.
- Self-healing: when the helper starts it grants BikeScreen's own permissions (Modify system
  settings, Extra dim, restricted settings) and turns Touch control back on after an update.
  No PC step.
- Robust start: survives Wi-Fi drops (Wireless debugging is restarted and the start retried every
  10 s), app restarts (the shared secret is kept) and updates (the old helper exits cleanly, lighting
  the panel, and is replaced).
- The bike's moon stays in sync: opening an app no longer darkens the phone behind the main app's back.
- Mirror mode (screen recording) stays as the fallback; while mirroring, "dark" means minimum
  brightness plus Extra dim, since recording needs the panel on.
- Removed the Shizuku library.

## v0.8.0
- Setup steps now match the active mode: Touch control (Accessibility) shows only in Mirror mode.
- Shizuku mode: a black, keep-awake screen holds the phone awake with the OLED panel dark, so touch
  keeps working while the phone screen is effectively off. (Don't press power; long-press the black
  screen to wake the phone.)

## v0.7.0
- **Mirror mode** — works on every phone with no Developer options: screen-recording permission for the
  picture, an Accessibility service for touch, Back and opening apps.
- **Apps route** switch (Auto / Shizuku / Mirror). Auto uses Shizuku when the phone allows it, else Mirror.
- Shizuku no longer raises its "adb is limited" dialog on its own.

## v0.6.0
- **Projection**: tap an app on the bike dock and it runs on the main phone's hidden display, streamed
  live to the bike with touch and Back.
- Helper runs in Shizuku's shell process (virtual display, H.264, launch on display, injected input).
- **Private bike Wi-Fi** like wireless Android Auto: the bike phone hosts a Wi-Fi Direct group and sends
  its details over the encrypted Bluetooth link; the main phone joins it and keeps mobile data for internet.

## v0.5.0
- Original app icon (road-sign diamond) with a themed/monochrome variant.
- Road-sign turn arrows (left, right, straight, U-turn, roundabout, arrive) parsed from Google Maps,
  with big distance and street name; dashed lane-line markings.

## v0.4.0
- The bike phone becomes a riding dock showing the **main phone's** apps (sent over Bluetooth), with
  pins, recents, an All-apps sheet, a call banner and rotation. The bike phone never opens its own apps.

## v0.3.0
- Main phone lists nearby bike screens with Connect / Disconnect / Forget; the bike phone advertises
  itself; auto-reconnect to paired screens only.

## v0.1.0 – v0.2.0
- Bluetooth Low Energy link between two phones, pairing, auto-reconnect.
- Music title and controls, volume, Google Maps turn text, and answering/declining calls from the bike.
