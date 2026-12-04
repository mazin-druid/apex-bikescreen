# Next round: findings from testing 0.52.0 (2026-12-05)

Goal for this round: a finished production app. Tested on OnePlus 13 (main), K20 Pro (bike) and
Samsung S26 Ultra (main).

## What works (0.52.0)
- Scanning the bike's QR links the phones with no Bluetooth pairing prompts (Apex's own encrypted link).
- "Set up everything (once)": saving the bike Wi-Fi, then Wireless debugging → Pair device with QR
  code pointed at the bike screen, grants all of Setup. Worked on the OnePlus 13 and on a second phone.
- On the road the main phone auto-joins the saved bike Wi-Fi and keeps internet on mobile data.

## Findings to fix
1. **Split screen: media player not responsive.** Taps on the music card in split screen don't
   work (or work badly).
2. **Split screen: Map panel too big.** Most of the map's content is hidden; the Map panel should
   get smaller / fit its content.
3. **S26 Ultra: no "Save network" prompt.** The OnePlus showed "Save this network?", the S26 Ultra
   didn't, so Wireless debugging had no usable Wi-Fi (same "no Wi-Fi connected" problem as before).
   Needs a Samsung path: check the ADD_NETWORKS result code on One UI, then fall back (for example,
   open Wi-Fi settings with the bike network name and password shown to join it by hand).
4. **Saved-network colour unreadable.** The colour used for the saved bike Wi-Fi state / Save
   network text is hard to read. Fix the contrast.
5. **Assistive ball: add media player.** When the rider leaves to check another app, the floating
   ball (dock) should also give the media controls.
6. **Standalone mode.** One phone alone uses all the ride features (turns, map, music, calls),
   connected to Google Maps, with no bike phone.
7. **Two casting modes.**
   - Without Developer options: works for everyone, with what plain Android allows.
   - With Developer options (Wireless debugging): full features via the helper.
   Make the choice clear in Setup.

## Process
Use the installed skills: superpowers brainstorming → writing-plans → TDD/subagents, Android skills
(android-cli for screenshots, anr-audit, permissions-security), frontend-design for the UI and
ponytail to keep the code small. Test on both phones with screenshots before reporting.
