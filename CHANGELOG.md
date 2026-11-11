# Changelog

All notable changes to BikeScreen. Versions are the app's `versionName`;
each debug APK is named `BikeScreen-v<version>-debug.apk`.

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
