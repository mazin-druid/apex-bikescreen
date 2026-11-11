# Bike Dock — design

Date: 2026-11-11 · Status: approved in chat, awaiting spec review

## Goal
When BikeScreen runs in **Bike** role, the bike phone becomes a dedicated riding dock (Android-Auto-like
experience, original design) for the **main phone**. The bike phone never opens its own apps; every app in
the dock runs on the main phone and is projected. Leaving the dock (Exit) returns to the normal bike phone.

Out of scope: replacing the bike phone's launcher, kiosk/lock mode, voice control, OBD, tyre pressure,
dashcam, crash detection.

## Roles
- **Main phone (OnePlus 13):** runs all apps, internet, accounts, music, calls. Hosts a shell-privileged
  helper that owns a hidden virtual display sized to the bike screen.
- **Bike phone (K20 Pro):** screen + touch + dock UI. No app list of its own; Maps/Apps buttons that open
  bike-phone apps are removed.

## 1. Shell
Three layers, always present:
1. **Dock** — Home, pinned + 2 most recent main-phone apps, All apps, Volume. Glove-sized, fixed position.
   Landscape: left rail. Portrait: bottom bar.
2. **Stage** — the dock's Home screen, or one projected main-phone app at full size.
3. **Overlays** — call banner, reconnecting strip, volume feedback; the stage stays visible beneath.

**Home** panels: next turn (from Google Maps on main), now playing with large controls, time + both batteries.
Tapping a panel opens that app in projection (turn panel → Maps; music panel → the active music app).

**Switching:** tap a dock app to open it; tap it again (or Home) to return. Apps stay alive on the main phone's
hidden display, so switching is instant.

Status strip (time, link, main battery, bike battery, heat) is always visible.

## 2. App delivery
1. On connect, bike requests the app list over BLE: package, label, 48 px icon (PNG).
2. Bike caches the list; dock renders from cache immediately, refreshes changes in background.
3. Long-press in All apps pins/unpins (stored on bike). Dock = pinned apps + 2 most recent.
4. Open app → main's helper launches it on the hidden display (target: first frame < 1 s).
5. Apps that block capture (FLAG_SECURE) are listed with a lock and "Can't show on bike"; tapping offers
   to open them on the main phone instead.

## 3. Riding features (v1)
| Feature | Rule |
|---|---|
| Any app | Every launchable main-phone app is available |
| Glove mode | Optional; while moving (> 10 km/h by bike GPS) the stage ignores taps shorter than 80 ms; dock always works |
| Ride-aware home | Moving: turn panel enlarged. Stopped: favourites and music get more space |
| Call banner | Wide strip with Answer / Decline over the stage; projection continues |
| Two batteries | Both always shown; warning when main < 20 % or hot |
| Heat guard | Main lowers fps, then resolution, as temperature rises; restores when cool |
| Instant switching | Apps kept alive on hidden display |
| Sun mode | High-contrast theme + larger type, toggled from the dock |

## 4. Failure handling
Principles: Bluetooth is the lifeline (calls, volume, turns never need Wi-Fi); never a blank screen;
recovery needs no taps.

| Situation | Rider sees | System does |
|---|---|---|
| Wi-Fi lost, BLE ok | Last frame dimmed + "Reconnecting…" strip; dock works | Re-establish Wi-Fi Direct; apps keep running |
| Wi-Fi lost > 10 s | Stage switches to Home (BLE data) | Keep retrying; return to the app when back |
| BLE lost | Home: "Phone out of range", last turn greyed | Fast scan 20 s, then balanced; auto-reconnect to paired main |
| Helper not running | Opening an app: "Start projection on your phone (needs Wi-Fi once)" | Main posts a notification with one-tap Start |
| Secure app | Lock + "Can't show on bike" | Don't project; offer open on main |
| Main hot | Heat icon | Step quality down/up |
| Main battery < 15 % | Amber battery + "Projection paused to save battery" | Stop video, keep BLE Home |
| Call during projection | Call banner on top | Call control over BLE |

## Architecture (units)
| Unit | Side | Responsibility |
|---|---|---|
| `BleLink` (exists: MainLinkService / BikeLinkService) | both | Pairing, state, commands, app list, Wi-Fi Direct handshake |
| `Helper` | main | Shell-privileged process: virtual display, app launch, input injection, encoder |
| `HelperStarter` | main | Start helper via root → Shizuku → built-in Wireless Debugging pairing |
| `VideoLink` | both | Wi-Fi Direct group; H.264 stream main → bike; touch events bike → main |
| `Dock` | bike | Shell UI: dock, stage, overlays, home panels |
| `AppCatalog` | bike | Cached app list, pins, recents |
| `RideState` | bike | Speed (GPS), glove mode, sun mode, link state → UI decisions |

Protocol additions over BLE: `A?` (request app list), app list chunks, `O|package` (open), `X|package`
(app is secure), Wi-Fi Direct credentials. Video/touch use a separate TCP socket over Wi-Fi Direct.

## Testing
- Unit (JVM): protocol encode/decode, AppCatalog (pins/recents), RideState transitions
  (e.g. Wi-Fi lost 10 s → Home).
- Device checklist per phase (e.g. disable main Wi-Fi mid-projection → dock still works).
- Ride test: 30 min with Maps + ReVanced; record battery, heat, drops.

## Build order
1. Remove bike-phone app list / Maps launcher; dock shell UI with BLE Home (no projection yet).
2. App list over BLE + AppCatalog (pins, recents) — tiles visible, opening shows "projection not ready".
3. HelperStarter + Helper (virtual display + launch).
4. VideoLink (Wi-Fi Direct + H.264) → first projected app.
5. Touch injection, switching, overlays over projection.
6. Failure handling, heat guard, glove/sun modes, ride test.
