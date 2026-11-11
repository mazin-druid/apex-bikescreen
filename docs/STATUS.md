# BikeScreen — where things stand

A running index of the project so work can pick up where it left off. Newest first.

## Now (v0.46.x, 2026-11-12)

- **Home screen** is an animated road scene driven by Google Maps' next turn: the road bends into
  turns, day / sunset / night follow the clock, the scene draws at 24 fps.
- **Bike art** is hand-painted sprites (`res/drawable-nodpi/bike_<style>_<lean>_<cycle>.png`), 7 lean
  frames for the sport bike, blended between frames. Riding-cycle frames (fabric flaring, wheel
  spin) are supported but not drawn yet.
- **Chase camera**: wide when slow; closes in as speed builds with the whole bike always in frame
  and the road ahead visible; leaning puts the rider on the outside of the frame and opens the
  corner on the inside (over-the-shoulder).
- **Lean angle** from the bike phone's gyro + accelerometer + GPS speed (`LeanEstimator`), levels
  itself after 2 s still; "Level lean" button on the home screen when stopped.
- **Map mode** shows the live projected Google Maps; the road scene and gauge overlay are hidden
  and stop drawing while it's on.
- **Ride game**: smoothness score (never rewards speed), stop card with top speed, smooth,
  minutes and max lean; 125 cc / Street / Superbike profiles.
- **Media card** with prev / play / next and a volume rocker.

## Tools

| Tool | What it does |
|---|---|
| `tools/speed-slider.ps1` | PC window to fake speed (Up/Down) and lean (Left/Right) on the bench |
| `tools/cut-bike-sprites.ps1` | Green-screen sheet (columns = leans, rows = riding cycle) → aligned transparent frames |
| `tools/inbetween-leans.ps1` | RIFE AI in-betweens between painted lean frames (needs RIFE unzipped in `tools/rife/`, not in git) — written, first run pending |
| `tools/ride-sim.sh` | Scripted ride over adb |

Debug ride simulator (main phone): `adb shell am broadcast -a dev.bikescreen.SIM -p dev.bikescreen --ei kmh 60 --es nav "'200 m|Turn left onto X'" --ei lean -30` (`--ez navoff true`, `--ez leanoff true`, `--ez gps true`).
Force the scene's time of day (debug, bike phone): `am start -n dev.bikescreen/.MainActivity --es light DAY|DUSK|NIGHT`.

## Next

- Riding-cycle frames from an AI video (needs ffmpeg to split it) → true 24 fps fabric and wheel motion.
- Naked and adventure bike sprite sheets → a bike style choice.
- Painted sky backdrops (day / sunset / night).
- Publish: push to GitLab (private first), releases with a signed APK.
- Re-check landscape layout on the device.
