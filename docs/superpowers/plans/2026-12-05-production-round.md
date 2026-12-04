# Production Round Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Ship Apex 0.53.0: permissions asked on every open/resume, Simple casting by default with an optional Screen-off mode, a standalone "Just this phone" role, and the bike-screen and Wi-Fi fixes from `docs/next-round.md`.

**Architecture:** Plain Android views in Kotlin, no new libraries. Pure decisions (what to ask next, what a Wi-Fi save result means, ride recording) live in small classes with JVM unit tests. UI and services call them. The bike's ride logic moves out of `BikeActivity` into `RideRecorder`, so standalone mode reuses it.

**Tech Stack:** Kotlin, Android SDK (minSdk as in `app/build.gradle.kts`), JUnit 4 unit tests, Gradle with JDK 21.

**Spec:** `docs/superpowers/specs/2026-12-05-production-round-design.md`

## Global Constraints

- No new dependencies. Keep the code small (ponytail): reuse `Palette`, `pill`, `card`, `text`, `rounded`, `glass` from Ui.kt.
- User-facing copy: plain words, sentence case, no jargon.
- Repo files are LF. Windows Python must write with `newline=''`.
- Build and test: `export JAVA_HOME="/c/Program Files/Eclipse Adoptium/jdk-21.0.13.9-hotspot" && ./gradlew -q assembleDebug testDebugUnitTest` (Git Bash, repo root).
- Phones: OnePlus 13 `c4c97612` (main / standalone), K20 Pro `a0f0ca28` (bike). Check with screenshots, not uiautomator (it unbinds Touch control).
- Don't enable accessibility over adb. ColorOS install verification stays on.
- Commit after each task. Push to GitLab `origin main` at the end.

---

### Task 1: Debug pairing shortcut

**Files:** Modify `Ui.kt` (`scanBike`, `onCreate`)

**Interfaces:** Produces `MainActivity.onScanned(raw: String)` (the scanner's success path). In debug builds `adb shell am start -n dev.bikescreen/.MainActivity --es pair "bikescreen:<id>:<key>"` calls it.

- [ ] Move the body of `addOnSuccessListener` in `scanBike()` into `private fun onScanned(raw: String)`, and call it with `code.rawValue.orEmpty()`.
- [ ] In `onCreate`, after the role is handled: `if (BuildConfig.DEBUG) intent.getStringExtra("pair")?.let { onScanned(it) }`. Do the same in `onNewIntent`.
- [ ] Read the bike's id and key with `adb -s a0f0ca28 shell run-as dev.bikescreen cat shared_prefs/bikescreen.xml`. Use only `linkKey` and the screen id, and print nothing else from it. Start the main phone with `--es pair`. Expect "Connected" on both phones (screenshots).
- [ ] Commit.

### Task 2: Permission gate on open/resume

**Files:** Create `Gate.kt`, `app/src/test/java/dev/bikescreen/GateTest.kt`. Modify `Ui.kt` (MainActivity `onResume`/`onStop`), `Dock.kt` (BikeActivity `onResume`/`onStop`).

**Interfaces:**
```kotlin
/** One thing Apex needs. runtime = Android permission names asked with requestPermissions; otherwise open() shows Settings. */
data class Need(val title: String, val why: String, val runtime: List<String> = emptyList(), val optional: Boolean = false,
                val done: () -> Boolean, val open: () -> Unit = {})
object Gate {
    /** First required need not done, or null. */
    fun next(needs: List<Need>): Need?
    /** Ask once per return to the app: true the first time after reset(). */
    class Once { fun take(): Boolean; fun reset() }
}
```

- [ ] Write the failing test:
```kotlin
class GateTest {
    @Test fun firstMissingRequiredNeedWins() {
        val a = Need("A", "", done = { true })
        val b = Need("B", "", optional = true, done = { false })
        val c = Need("C", "", done = { false })
        assertEquals("C", Gate.next(listOf(a, b, c))?.title)
        assertNull(Gate.next(listOf(a, b)))
    }
    @Test fun asksOncePerReturn() {
        val o = Gate.Once()
        assertTrue(o.take()); assertFalse(o.take())
        o.reset(); assertTrue(o.take())
    }
}
```
- [ ] Run `./gradlew -q testDebugUnitTest`. Expect a compile failure.
- [ ] Implement `Gate.kt`: `next = needs.firstOrNull { !it.optional && !it.done() }`. `Once` is a boolean flag.
- [ ] MainActivity: build `needs(role)` from the existing Setup checks (runtime permissions, Notification access, Battery, Touch control, Dark while riding). For a runtime need, `open()` calls `requestPermissions`. In `onResume`, if `once.take()`, call `Gate.next(needs(role))` and show it: a runtime need gets the Android dialog directly, others get an `AlertDialog` (title, why, "Turn on" → `open()`, "Later"). `onStop` calls `once.reset()`. The dialog colours come from `Theme_DeviceDefault_Dialog_Alert` (readable).
- [ ] BikeActivity: the same gate with bike needs (Bluetooth/Wi-Fi/location permissions, battery unrestricted).
- [ ] Tests pass. On the OnePlus, turn off notification access, then switch away from and back to Apex. The dialog shows once (screenshot).
- [ ] Commit.

### Task 3: Simple casting by default, Screen-off as an option

**Files:** Modify `Ui.kt` (steps list), `SelfAdb.kt` (texts only if they say "required").

- [ ] Rename "Set up everything (once)" to "Screen-off mode (optional)", with `optional = true`, and move it to the end of `steps`. Hint: "Lets this phone's screen be fully off while riding, with no "Start recording?" each ride. Needs Developer options once."
- [ ] "Dark while riding": `optional = SelfAdb.isPaired(this)` (unchanged). Touch control stays required.
- [ ] `Step.refresh()`: an optional step that isn't done still shows (with a "Set up" button instead of "Fix"), and isn't counted in "steps left".
- [ ] Build, install on the OnePlus, and screenshot Setup.
- [ ] Commit.

### Task 4: RideRecorder (shared ride logic)

**Files:** Create `RideRecorder.kt`, `app/src/test/java/dev/bikescreen/RideRecorderTest.kt`. Modify `Dock.kt` (startRide/endRide/logRide/rideTick/leanSensors/gps).

**Interfaces:**
```kotlin
class RideRecorder(private val profile: () -> RideProfile) {
    var recording = false; private set
    var start = 0L; private set
    var stats = RideStats(); private set
    var track = RideTrack(); private set
    fun begin(now: Long = System.currentTimeMillis())
    fun tick(kmh: Int, elapsed: Long): RideStats.Event?          // once a second while recording
    fun lean(deg: Float)                                         // from LeanEstimator
    fun location(lat: Double, lon: Double, alt: Double?, acc: Float, kmh: Int)
    /** Stops; the ride to save, or null if it was under a minute of moving. */
    fun end(): Pair<RideLog.Ride, List<RideTrack.Pt>>?
}
```
- [ ] Write the failing test: `begin()`, then `tick(30, t)` every 1000 ms for 70 s, then `end()`. The result isn't null, its `top` is 30, and `recording` is false. A 10 s ride ends as null.
- [ ] Implement by moving the existing code (`logRide`'s Ride construction goes into `end()`).
- [ ] Dock uses it: `rideStats` → `recorder.stats`, and so on. `showStopCard` reads `recorder.stats`. Saving stays in Dock: `Thread { RideLog.save(...) }`.
- [ ] Tests pass. On the bike, Start ride, then End ride, then the stop card (screenshot, sim speed via the `dev.bikescreen.SIM` broadcast on the main phone).
- [ ] Commit.

### Task 5: Standalone "Just this phone"

**Files:** Create `Solo.kt` (`SoloRideService` + bubble). Modify `Ui.kt` (picker, `showSolo()`, permissions for role "solo"), `AndroidManifest.xml` (service with `foregroundServiceType="location"`, `SYSTEM_ALERT_WINDOW`).

**Interfaces:** Consumes `RideRecorder`, `LeanEstimator`, `RideLog`, `RideReport`. Produces role `"solo"` and `SoloRideService.running`.

- [ ] Picker: a third card, "Just this phone": "Ride with Google Maps on this phone. Apex adds speed, lean and your ride stats." Accent `Palette.TEXT`.
- [ ] Role "solo" permissions: fine/coarse location and notifications. Gate needs: those, plus "Display over other apps" (`Settings.canDrawOverlays`, opens `ACTION_MANAGE_OVERLAY_PERMISSION`) and battery.
- [ ] `showSolo()`: the Apex title, "Just this phone", a big "Start ride" pill (amber) or "Stop ride" while running, the Rides list (reuse `RideReport.fillList`), and a Change role footer.
- [ ] `SoloRideService`:
  - Foreground notification, GPS 1 s updates: speed = `l.speed*3.6`, plus `recorder.location`.
  - Accelerometer and gyro go to `LeanEstimator`, then `recorder.lean` once calibrated.
  - A 1 s tick goes to `recorder.tick`.
  - Bubble: `TYPE_APPLICATION_OVERLAY`, a glass circle showing speed big, with lean and time below. Drag to move (snaps to a side). Tap toggles a small menu: "Stop ride", "Open Apex".
  - Stop: `recorder.end()`. Save with `RideLog.save`, open MainActivity with extra `report=<start>`. Under a minute, show a toast "Ride under a minute: not saved".
- [ ] Start ride: start the service, then launch Google Maps (`packageManager.getLaunchIntentForPackage(PhoneListener.MAPS)`).
- [ ] Test on the OnePlus: choose Just this phone, Start ride → Maps with the bubble (screenshot) → tap the bubble, Stop ride. Set the role back to Main afterwards.
- [ ] Commit.

### Task 6: Music in the floating ball's menu

**Files:** Modify `Dock.kt` (`buildRail`).

- [ ] Wrap the rail in a horizontal glass container: the existing 6-key column, plus a column with `prev`, `play` (an `Icon` kept in a field and updated in `render()` from `BikeState.media?.getOrNull(3) == "1"`), and `next` sending PREV/PLAY/NEXT.
- [ ] Bike: open an app, tap the ball (screenshot). Both columns show, and play toggles.
- [ ] Commit.

### Task 7: Split screen: music card and Map panel

**Files:** Modify `Dock.kt` (dashboard build / `render`), `ProjectionScreen.kt` if needed.

- [ ] Reproduce on the K20 with Map mode on and the phones linked. Screenshot, then tap the music keys (`input tap`) and check the main phone's media changes. Find what eats the taps: an overlapping view's bounds or a touch listener.
- [ ] Fix the cause found (systematic-debugging: one hypothesis, smallest change).
- [ ] Map panel: screenshot it. If Maps' controls cover the map, make the panel's picture smaller (helper route: create the panel display at a lower density so Maps' UI shrinks; mirror route: fit, not crop). Pick from the evidence.
- [ ] Screenshots before and after. Commit.

### Task 8: Bike Wi-Fi saving: colours, QR fallback, same address

**Files:** Modify `Ui.kt` (`saveBikeWifi`, `onActivityResult`, the credentials text), `Protocol.kt` (message `J|name|pass` / `j`), `Dock.kt` (QR overlay text), `Wireless.kt` (`enablePersistentMode`, mark saved on system join). Create the test in `app/src/test/java/dev/bikescreen/WifiSaveTest.kt`.

**Interfaces:**
```kotlin
object WifiSave {
    /** true = saved for sure; false = show the camera QR on the bike. */
    fun saved(resultCode: Int, results: List<Int>?): Boolean =
        resultCode == Activity.RESULT_OK && results?.size == 1 && results[0] == Settings.ADD_WIFI_RESULT_SUCCESS
}
```
- [ ] Failing test: OK+[SUCCESS] gives true. OK+[ALREADY_EXISTS], CANCELED+null and OK+[] give false. Use the literal ints (`ADD_WIFI_RESULT_SUCCESS = 0`, `ALREADY_EXISTS = 2`, `RESULT_OK = -1`) so the test doesn't need Android.
- [ ] Implement. In `onActivityResult`, when not saved: `MainState.publish(Protocol.encode("J", name, pass))` and a toast "Scan the code on the bike screen with this phone's camera, then tap Join."
- [ ] `BikeState.apply`: `"J"` → `wifiQr = "WIFI:S:${p[1]};T:WPA;P:${p[2]};;"`, `"j"` → null. Dock shows it in the same setup overlay with the title "Save the bike Wi-Fi" and the line "Scan this with your phone's camera and tap Join."
- [ ] `MainWifi.watchSystem`: when the system joins the bike SSID on its own, store `wifiSaved` and publish `j`.
- [ ] Colours: screenshot the Save network screen and the bike card's Wi-Fi line on the OnePlus. Fix whatever is low-contrast in Apex (for example DIM text on CARD becomes TEXT). If it's Android's own dialog, note that in the CHANGELOG.
- [ ] `Wireless.kt`: `WifiP2pConfig.Builder()...enablePersistentMode(true)`. Restart the bike Wi-Fi twice and compare the BSSID on the main phone (`dumpsys wifi | grep -i bssid`, MACs only).
- [ ] Tests pass. Commit.

### Task 9: Release

- [ ] Set `versionCode` 54 and `versionName` 0.53.0, and add a CHANGELOG entry. Update `docs/next-round.md` with what was done and what's left (S26 check).
- [ ] Full build and tests. Install on both phones, then a final screenshot pass.
- [ ] Commit, `git push origin main`.
