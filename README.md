# BikeScreen

Turn a spare Android phone into a motorcycle dash screen, controlled by the phone in your pocket.
Free, open source (GPL-3.0), no account, no subscription.

## What v0.1 does
| On the bike screen | Comes from the main phone |
|---|---|
| Turn instruction + distance | Google Maps navigation notification |
| Song title / artist, ⏮ ⏯ ⏭ | Any music app (Spotify, YouTube Music, ReVanced…) |
| Volume 🔉 🔊 | Media volume (call volume during a call) |
| Incoming call: Answer / Decline, Hang up | Phone call |
| Battery of both phones | — |

The phones talk over **Bluetooth Low Energy** (lowest battery use). The bike screen needs no SIM and no internet.

## Requirements
- Two Android phones, **Android 12 or newer**
- Google Maps on the main phone for directions

## Setup
1. Install the APK (from Releases) on **both** phones.
2. **Main phone:** open BikeScreen → *Main phone* → allow permissions → *Notification access* → turn BikeScreen on.
   - Switch greyed out? *Settings → Apps → BikeScreen → ⋮ → Allow restricted settings*, then try again.
   - Tap *Battery: don't restrict* (OxygenOS/MIUI kill background apps otherwise).
   - Tap *Start / stop link*.
3. **Bike phone:** open BikeScreen → *Bike screen* → allow permissions.
4. First connection: both phones show a **Bluetooth pairing prompt** — accept on both. After that it reconnects automatically.

To leave the bike screen: **long-press ⚙**.

## Build it yourself
Open the folder in Android Studio, or run `./gradlew assembleDebug`. APK: `app/build/outputs/apk/debug/`.
No third-party libraries.

## Roadmap
- Access levels: plain app → Shizuku → root (auto-detected)
- Offline Google Maps on the bike phone with a control overlay
- Mirror / projection mode, Android Auto receiver
- Wake with bike power, OBD, tyre pressure, dashcam, crash detection

## License
GPL-3.0 — see [LICENSE](LICENSE).
