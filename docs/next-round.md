# Next round: findings after 0.53.0 (2026-12-05)

Tested on OnePlus 13 (main and Just this phone) and K20 Pro (bike). The S26 Ultra wasn't available.

## Done in 0.53.0 (from the 0.52.0 findings)
1. Split screen music card: restacks when narrow (K20). Re-check taps on it in split screen.
2. Split screen Map panel: Maps draws smaller in the panel (K20).
3. S26 Ultra "Save network": fallback built (bike shows a Wi-Fi QR for the camera). **Not yet tried
   on the S26.** Check there first next round.
4. Unreadable "Save this network?" colours: that sheet is ColorOS's own; the camera QR avoids it.
5. Music in the floating ball's menu (K20).
6. Standalone: "Just this phone" with a bubble over Google Maps (OnePlus).
7. Two casting modes: Simple default, Screen-off optional (OnePlus).

## Seen while testing 0.53.0
- **Slow reconnect after the bike app restarts.** After reinstalling Apex on the bike, the main
  phone sat on "Connecting…" for about 2 minutes before linking (its 20 s connect attempts timed
  out until the bike app was restarted). Riders rarely reinstall, but a bike-app crash would do
  the same. Worth a look.
- **"Always allow" for Wireless debugging didn't stick once** on the OnePlus (asked again for the
  same bike Wi-Fi address). Ticked again and it held. Watch for it.
- **ColorOS opens the full "Display over other apps" list**, not Apex's page; Apex is easy to find
  in it.
- The solo bubble also floats over Apex itself (harmless; drag it aside).

## Next
- S26 Ultra: the Wi-Fi QR fallback, Screen-off setup and Just this phone.
- A real ride with Just this phone (GPS speed and lean on the road).
