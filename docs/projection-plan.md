# Projection plan

Goal: the bike screen shows and controls apps running on the main phone (Google Maps, ReVanced, …),
with the main phone's own screen off in a pocket.

## Decisions
- Projection only (no arrows-only map mode).
- Mount: portrait and landscape, auto-rotating.
- App picker: 4–6 favourite tiles + "All apps".
- Touch: full touch on the projected app, plus a big rider rail (Back, Home, Volume ±, Apps).
- Main phone owns pairing: list of nearby bike screens, Connect / Disconnect / Forget.
- Helper starter built in (no separate app): root → Shizuku (if installed) → built-in Wireless Debugging pairing.

## How it works
| Step | Main phone | Bike phone |
|---|---|---|
| Handshake | BLE (paired screens only) exchanges Wi-Fi Direct details | same |
| Link | Creates Wi-Fi Direct group | Joins it |
| Hidden screen | Shell helper creates a VirtualDisplay at the bike's size/DPI | Reports size + rotation |
| Video | Hardware H.264, 30 fps cap, frames only on change | Hardware decode |
| Touch | Helper injects input into the hidden display only | Sends touches |
| Fallback | BLE dash keeps calls/volume working if Wi-Fi drops | Shows "Reconnecting…" |

## Phases
0. Device list + pairing on the main phone ← current
1. Helper starter (root / Shizuku / built-in pairing)
2. Wi-Fi Direct link triggered over BLE
3. Hidden screen + video to the bike phone (riskiest — prototype first)
4. Touch + rider rail
5. Rotation, favourites, call banner over projection, reconnect

## Known limits
- One-time setup: Developer options → Wireless Debugging → pairing code. Helper must be (re)started on Wi-Fi after a reboot unless rooted.
- Apps with FLAG_SECURE (banking, Netflix) show black.
- ~10–15 %/h main-phone battery while projecting; heat in a pocket → adaptive quality.
