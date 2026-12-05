# Apex (BikeScreen)

Turn a spare Android phone into a motorcycle dash screen, run by the phone in your pocket.
Free, open source (GPL-3.0), no account, no subscription, no ads.

## What it does
- **Turn-by-turn on the bike screen** from Google Maps on your phone: big arrow, distance, street.
- **The live Google Maps map** (and your other apps) on the bike screen, with touch.
- **Music and calls:** song, play/pause/skip, volume, answer or decline.
- **Ride reports:** route map, speed and height chart, stops and time in traffic, "same trip as
  usual", fuel and cost, lean angle and corners, fastest km, 0–60, personal bests, weekly and
  monthly totals.
- **Just this phone:** one phone on the handlebar? Start ride opens Google Maps with a small
  speed / lean / time bubble, and the ride is still recorded.
- **Lock touch for rain:** the bike screen ignores raindrops; hold a volume button to unlock.
- Light by day, dark at night; the phones talk over their own Bluetooth and Wi-Fi link (no internet,
  no SIM needed on the bike phone).

## Screenshots
Ride data in these is a demo.

![The bike screen: turns, live map, music and quick controls](docs/screenshots/bike_screen.png)
![Ride report: personal bests, route, speed and height, fuel, lean](docs/screenshots/ride_report.png)
![Commute stats: weekly totals, fuel, same trip as usual](docs/screenshots/commute_stats.png)
![Setup: pick a role on each phone and scan one QR code](docs/screenshots/setup.png)
![Lock touch for rain: hold a volume button to unlock](docs/screenshots/rain_lock.png)

## Install
1. Download `Apex-v….apk` from [Releases](../../releases) on **both** phones (Android 12 or newer).
2. Open it and install. If Android asks, allow installing from your browser or file manager.
3. **"App blocked" / "Unsafe app" by Google Play Protect?** Apex needs Accessibility (to touch the
   map from the bike screen) and notification access (for Maps turns and music). Google blocks
   sideloaded apps that ask for these, especially in India. To install:
   *Play Store → your profile picture → Play Protect → ⚙ → turn off "Scan apps with Play Protect"*,
   install Apex, then turn it back on.

Updates: install the newer APK over the old one; your rides and settings stay.

**Automatic updates:** install [Obtainium](https://github.com/ImranR98/Obtainium), tap Add App and
paste `https://github.com/mazin-druid/apex-bikescreen`
([or tap here on your phone](https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/mazin-druid/apex-bikescreen)).
It tells you when a new version is out and installs it.

## Set up
1. Open Apex on the spare phone, choose **Bike screen**. It shows a QR code.
2. Open Apex on your phone, choose **Main phone**, and scan that code. That's the whole pairing.
3. On the main phone, the **Setup** tab lists what's still needed (notification access, Touch
   control, battery). Each row opens the right Settings screen.
4. For the live map on the bike: **Setup → Apps on the bike → Fix**, then **Share screen** at the
   start of each ride.

**Map stuck on "Connecting"?** A VPN on the main phone (Proton VPN and others) can block the link
between the phones. Turn on the VPN's "Allow LAN connections" or exclude Apex from it, or turn the
VPN off while riding.

## What it asks for, and why
| Permission | Why |
|---|---|
| Notification access | Read Google Maps' turn and your music app's song |
| Accessibility ("Touch control") | Your taps on the bike screen reach the main phone |
| Screen sharing | Show the main phone's map on the bike screen |
| Location, Bluetooth, Nearby Wi-Fi | Find and connect to the bike phone; record the ride |

Nothing leaves your phones except the weather on a ride report (from Open-Meteo, with your position
rounded to about 1 km).

## FAQ
**Can the main phone be an iPhone?** No. iOS doesn't allow what Apex needs: reading Google Maps'
directions from its notification, seeing or controlling what Spotify and other apps are playing,
sending your taps from the bike screen into another app, and answering calls. iOS also stops apps
running in the background quickly, so the link would drop mid-ride. Both phones need to be Android.

**Can the bike phone be an Android Auto screen?** No. Google only lets certified car head units act as
an Android Auto screen. Apex shows your phone's real Google Maps on the bike screen instead, with touch.

## Build it yourself
`./gradlew assembleDebug` → `app/build/outputs/apk/debug/`. Only library: ZXing core (QR codes).

## License
GPL-3.0, see [LICENSE](LICENSE).
