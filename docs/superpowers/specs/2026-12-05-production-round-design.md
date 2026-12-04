# Production round: design (2026-12-05)

Turns the findings in `docs/next-round.md` into a finished app. Agreed with the user on 2026-12-05.

## 1. Permissions are checked every time Apex opens or comes back

Apex doesn't work with a permission missing, so it asks straight away instead of waiting for the
rider to find the Setup tab.

- When an Apex screen comes to the front (first open, or back from another app), it looks for the
  first missing **required** item for this phone's role.
- Runtime permissions (Bluetooth, location, phone, notifications) → Android's own permission dialog.
- Special access (notification access, Touch control, battery unrestricted, dark while riding,
  display over other apps) → one Apex dialog: what's missing, why, and **Turn on** (opens the exact
  Settings page) or **Later**.
- At most one ask per return to the app, so Later and "Don't allow" never loop.
- Optional items (Screen-off mode) are never asked for.
- Roles: Main phone (MainActivity), Bike screen (BikeActivity), Just this phone (standalone screen).

## 2. Two-phone casting: Simple by default, Screen-off as an upgrade

Wireless debugging is only needed to drive the main phone with its screen truly off. Nobody has to
turn on Developer options.

- **Simple** (default, no Developer options): screen recording ("Start recording?" once per ride),
  Touch control lets the bike drive the phone, brightness goes to minimum while riding.
- **Screen-off mode** (optional): the existing Wireless-debugging QR pairing. Once paired, Apex always
  uses it. If it can't start (Wireless debugging off, Wi-Fi changed), Apex falls back to Simple
  (already the behaviour in `MainSide`: helper failed → `MirrorActivity.ask`).
- Setup: "Set up everything (once)" becomes **Screen-off mode (optional)**, last in the list. It's not
  counted in "steps left" and is never on the Home next-step card. The required steps are the Bluetooth
  link, Bike Wi-Fi, Permissions, Notification access, Battery, Touch control, Dark while riding, and
  Apps on the bike.
- Saving the bike Wi-Fi (section 5) belongs to Screen-off mode only. Simple uses Apex's own Wi-Fi join.

## 3. Standalone: "Just this phone"

One phone on the handlebar running Google Maps. Apex runs alongside it and adds the ride features.
No dashboard copy of Maps, no music or call controls (Android's notification shade already has them),
no Developer options.

- Third choice in "Which phone is this?": **Just this phone**: "Ride with Google Maps on this phone.
  Apex adds speed, lean and your ride stats."
- Standalone screen (MainActivity): **Start ride**, the Rides list, and Change role.
- **Start ride** starts `SoloRideService` (foreground, location) and opens Google Maps.
- The service runs the same ride logic the bike phone uses: GPS speed, `LeanEstimator` from this
  phone's sensors, `RideStats`, `RideTrack`. When stopped, the ride is saved with `RideLog`.
- **Floating bubble** over Maps (display over other apps): speed, lean and ride time; drag it anywhere.
  Tap → small menu: **Stop ride**, **Open Apex**.
- Stop ride → the ride is saved and Apex opens its ride report.
- Permissions: location, notifications, display over other apps, battery unrestricted.
- The ride logic currently inside `BikeActivity` (Dock.kt) is moved into one shared class (`RideRecorder`), so the
  bike screen and standalone record rides the same way.

## 4. Bike screen fixes

- **Music in the floating ball's menu**: a prev / play-pause / next column beside the existing
  controls, so music works while an app is open.
- **Music card not responding in split screen**: find the cause on the K20 (touch stolen by the map /
  split bar, or the card's layout) and fix it.
- **Map panel too big in split screen**: Maps' own controls hide most of the map in a small panel.
  Show the map so its controls fit the panel. The exact fix is chosen after a screenshot on the K20.

## 5. Bike Wi-Fi saving (Screen-off mode)

- **Readable colours** on the saved-network screens and text.
- **S26 Ultra (no "Save network?" prompt)**: Android skips the prompt and says "already saved" when it
  thinks the network exists, and One UI may wrap the screen. When the result isn't a clean
  SUCCESS, the bike screen shows a standard Wi-Fi QR (`WIFI:S:<name>;T:WPA;P:<password>;;`) with
  "Scan with your phone's camera and tap Join". Any phone's camera or Wi-Fi settings saves it as a
  normal network.
- A saved network is confirmed (and the QR hidden) when the phone joins the bike Wi-Fi by itself, not
  through Apex's own request (`MainWifi.system`).
- **Same hotspot each ride**: Wireless debugging trusts a network by its hardware address. Make the
  bike's Wi-Fi Direct group persistent so the address stays the same and the "Allow?" prompt doesn't
  come back every ride. Verify across a group restart.

## Testing

- Unit tests: picking the role steps (required vs optional), the save-result decision (QR fallback),
  and RideRecorder (ride start/stop, stats).
- On the OnePlus 13 (main / standalone) and K20 Pro (bike) with screenshots: permission prompt on
  resume, Simple casting end to end, standalone ride with bubble and report, ball music, split screen,
  Wi-Fi QR fallback.
- Debug-only: MainActivity accepts `--es pair "bikescreen:<id>:<key>"` as if the code were scanned, so
  the phones can be linked over adb.
- The S26 Ultra can only be checked when the user has it.

## Out of scope

- Standalone auto-starting the ride when a Maps route starts (needs notification access; add if asked).
- Live map inside Apex in standalone (the user rejected it).
