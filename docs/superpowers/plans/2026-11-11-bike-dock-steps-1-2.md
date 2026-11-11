# Bike Dock (steps 1–2) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Turn the bike role into a riding dock (status strip, stage, fixed dock) whose apps come from the main phone over Bluetooth, and remove every way of opening the bike phone's own apps.

**Architecture:** Pure-Kotlin units (`AppMessages`, `IconChunks`, `AppCatalog`) carry the logic and are unit-tested on the PC. The main phone answers an `APPS` command by streaming app entries + chunked 48 px PNG icons through a FIFO "bulk" queue on the existing BLE link. The bike phone caches them (`AppStore`) and renders a new `BikeActivity` (Dock.kt). Opening an app sends `O|package`; projection arrives in a later plan, so the stage shows a clear "arrives with projection" panel.

**Tech Stack:** Kotlin, Android SDK 36 / minSdk 31, plain Android views, BLE GATT, JUnit 4 (tests only).

**Spec:** `docs/superpowers/specs/2026-11-11-bike-dock-design.md`

## Global Constraints
- minSdk 31, targetSdk/compileSdk 36. No runtime dependencies; only `testImplementation("junit:junit:4.13.2")`.
- Build with `JAVA_HOME` = a JDK 21 (Android Studio's `jbr`, or the portable JDK in the scratchpad). JDK 25+ is too new for Gradle 8.14.3.
- APK name comes from `versionName`: `BikeScreen-v<version>-debug.apk`. This plan ships **0.4.0** (versionCode 4).
- UI palette/type: `Palette` in `Ui.kt` (asphalt greys, chalk text, road-sign yellow `#FFC629` used only for the turn sign / primary actions), condensed bold type, sentence-case copy, no all-caps labels.
- The bike phone must never launch its own apps.
- All BLE/state code runs on the main thread (existing pattern: post callbacks to `handler`).

## File map
| File | Status | Responsibility |
|---|---|---|
| `app/src/main/java/dev/bikescreen/AppMessages.kt` | create | Encode/parse `L`, `I`, `O` messages (pure) |
| `app/src/main/java/dev/bikescreen/IconChunks.kt` | create | Split PNG → base64 chunks; reassemble (pure) |
| `app/src/main/java/dev/bikescreen/AppCatalog.kt` | create | App list, pins, recents, dock order (pure) |
| `app/src/main/java/dev/bikescreen/AppSource.kt` | create | Main: list launchable apps, render icons, queue messages |
| `app/src/main/java/dev/bikescreen/AppStore.kt` | create | Bike: persist list/icons/pins, apply incoming `L`/`I` |
| `app/src/main/java/dev/bikescreen/Dock.kt` | create | Bike: new `BikeActivity` (dock UI) |
| `app/src/main/java/dev/bikescreen/Protocol.kt` | modify | `APPS` command, `MainState.bulk/kick/payload`, `BikeState.catalog/icons` |
| `app/src/main/java/dev/bikescreen/MainSide.kt` | modify | Bulk queue in `pump()`, parameter commands, media package |
| `app/src/main/java/dev/bikescreen/BikeSide.kt` | modify | Route `L`/`I` to `AppStore`, request `APPS` on connect |
| `app/src/main/java/dev/bikescreen/Ui.kt` | modify | Helpers → `internal`, new icon kinds, remove old `BikeActivity` |
| `app/src/test/java/dev/bikescreen/*Test.kt` | create | Unit tests |

---

### Task 1: Git, test setup and app-list messages

**Files:**
- Modify: `app/build.gradle.kts`
- Create: `app/src/main/java/dev/bikescreen/AppMessages.kt`
- Test: `app/src/test/java/dev/bikescreen/AppMessagesTest.kt`

**Interfaces:**
- Consumes: `Protocol.encode(vararg Any): String`, `Protocol.decode(String): List<String>` (Protocol.kt)
- Produces:
  - `AppMessages.Entry(index: Int, total: Int, pkg: String, label: String)`
  - `AppMessages.IconPart(pkg: String, part: Int, parts: Int, data: String)`
  - `AppMessages.entry(index, total, pkg, label): String`
  - `AppMessages.iconPart(pkg, part, parts, data): String`
  - `AppMessages.open(pkg): String`
  - `AppMessages.parseEntry(List<String>): Entry?`, `parseIconPart(List<String>): IconPart?`, `parseOpen(String): String?`

- [ ] **Step 1: Initialise git (once)**

```bash
cd C:/Users/mazin/bikescreen && git init && git add -A && git commit -m "chore: BikeScreen v0.3.0 baseline"
```

- [ ] **Step 2: Add JUnit for tests**

Append to `app/build.gradle.kts`:

```kotlin
dependencies {
    testImplementation("junit:junit:4.13.2")
}
```

- [ ] **Step 3: Write the failing test**

`app/src/test/java/dev/bikescreen/AppMessagesTest.kt`:

```kotlin
package dev.bikescreen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppMessagesTest {
    @Test fun entryRoundTrip() {
        val msg = AppMessages.entry(3, 10, "app.revanced.android.youtube", "YouTube ReVanced")
        assertEquals(
            AppMessages.Entry(3, 10, "app.revanced.android.youtube", "YouTube ReVanced"),
            AppMessages.parseEntry(Protocol.decode(msg))
        )
    }

    @Test fun pipeInLabelIsReplaced() {
        val msg = AppMessages.entry(0, 1, "a.b", "Rock|Roll")
        assertEquals("Rock/Roll", AppMessages.parseEntry(Protocol.decode(msg))!!.label)
    }

    @Test fun badEntryIsNull() {
        assertNull(AppMessages.parseEntry(listOf("L", "x", "1", "a", "b")))
        assertNull(AppMessages.parseEntry(listOf("M", "1", "1", "a", "b")))
    }

    @Test fun iconPartRoundTrip() {
        val msg = AppMessages.iconPart("com.x", 2, 5, "QUJD")
        assertEquals(AppMessages.IconPart("com.x", 2, 5, "QUJD"), AppMessages.parseIconPart(Protocol.decode(msg)))
    }

    @Test fun openParse() {
        assertEquals("com.x", AppMessages.parseOpen(AppMessages.open("com.x")))
        assertNull(AppMessages.parseOpen("PLAY"))
        assertNull(AppMessages.parseOpen("O|"))
    }
}
```

- [ ] **Step 4: Run test to verify it fails**

Run: `./gradlew testDebugUnitTest --tests dev.bikescreen.AppMessagesTest`
Expected: FAIL — `Unresolved reference: AppMessages`

- [ ] **Step 5: Write minimal implementation**

`app/src/main/java/dev/bikescreen/AppMessages.kt`:

```kotlin
package dev.bikescreen

/**
 * Messages that move the main phone's app list to the bike phone. Pure Kotlin (unit-tested).
 *   L|index|total|package|label     one app (index 0 starts a fresh list)
 *   I|package|part|parts|base64     one slice of a 48 px PNG icon
 *   O|package                       bike asks the main phone to open an app
 */
object AppMessages {
    data class Entry(val index: Int, val total: Int, val pkg: String, val label: String)
    data class IconPart(val pkg: String, val part: Int, val parts: Int, val data: String)

    fun entry(index: Int, total: Int, pkg: String, label: String) = Protocol.encode("L", index, total, pkg, label)

    // base64 never contains '|', and can be longer than encode()'s 80-char field limit
    fun iconPart(pkg: String, part: Int, parts: Int, data: String) = "I|$pkg|$part|$parts|$data"

    fun open(pkg: String) = "O|$pkg"

    fun parseEntry(p: List<String>): Entry? {
        if (p.size < 5 || p[0] != "L") return null
        val index = p[1].toIntOrNull() ?: return null
        val total = p[2].toIntOrNull() ?: return null
        return Entry(index, total, p[3], p[4])
    }

    fun parseIconPart(p: List<String>): IconPart? {
        if (p.size < 5 || p[0] != "I") return null
        val part = p[2].toIntOrNull() ?: return null
        val parts = p[3].toIntOrNull() ?: return null
        return IconPart(p[1], part, parts, p[4])
    }

    fun parseOpen(msg: String): String? =
        if (msg.startsWith("O|")) msg.substring(2).takeIf { it.isNotEmpty() } else null
}
```

- [ ] **Step 6: Run test to verify it passes**

Run: `./gradlew testDebugUnitTest --tests dev.bikescreen.AppMessagesTest`
Expected: PASS (5 tests)

- [ ] **Step 7: Commit**

```bash
git add app/build.gradle.kts app/src/main/java/dev/bikescreen/AppMessages.kt app/src/test/java/dev/bikescreen/AppMessagesTest.kt
git commit -m "feat: app-list message format"
```

---

### Task 2: Icon chunking

**Files:**
- Create: `app/src/main/java/dev/bikescreen/IconChunks.kt`
- Test: `app/src/test/java/dev/bikescreen/IconChunksTest.kt`

**Interfaces:**
- Consumes: `AppMessages.IconPart` (Task 1)
- Produces: `IconChunks.split(png: ByteArray, size: Int): List<String>`; `IconChunks.Assembler().add(part: AppMessages.IconPart): ByteArray?`

- [ ] **Step 1: Write the failing test**

`app/src/test/java/dev/bikescreen/IconChunksTest.kt`:

```kotlin
package dev.bikescreen

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class IconChunksTest {
    private val png = Random(7).nextBytes(3000)

    private fun parts(pkg: String) = IconChunks.split(png, 180).let { chunks ->
        chunks.mapIndexed { i, d -> AppMessages.IconPart(pkg, i, chunks.size, d) }
    }

    @Test fun chunksRespectSize() {
        assertTrue(IconChunks.split(png, 180).all { it.length <= 180 })
    }

    @Test fun reassemblesInOrder() {
        val a = IconChunks.Assembler()
        val result = parts("com.x").map { a.add(it) }
        assertTrue(result.dropLast(1).all { it == null })
        assertArrayEquals(png, result.last())
    }

    @Test fun reassemblesOutOfOrder() {
        val a = IconChunks.Assembler()
        val result = parts("com.x").reversed().map { a.add(it) }
        assertArrayEquals(png, result.last())
    }

    @Test fun ignoresBadPartIndex() {
        val a = IconChunks.Assembler()
        assertNull(a.add(AppMessages.IconPart("com.x", 9, 3, "QUJD")))
        assertNull(a.add(AppMessages.IconPart("com.x", 0, 0, "QUJD")))
    }

    @Test fun twoAppsDontMix() {
        val a = IconChunks.Assembler()
        val x = parts("com.x")
        val y = parts("com.y")
        x.dropLast(1).forEach { a.add(it) }
        y.forEach { a.add(it) }
        assertArrayEquals(png, a.add(x.last()))
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew testDebugUnitTest --tests dev.bikescreen.IconChunksTest`
Expected: FAIL — `Unresolved reference: IconChunks`

- [ ] **Step 3: Write minimal implementation**

`app/src/main/java/dev/bikescreen/IconChunks.kt`:

```kotlin
package dev.bikescreen

import java.util.Base64

/** Icons are too big for one Bluetooth packet, so they travel as base64 slices. Pure Kotlin. */
object IconChunks {
    fun split(png: ByteArray, size: Int): List<String> =
        Base64.getEncoder().encodeToString(png).chunked(size.coerceAtLeast(4))

    /** Collects slices per app and returns the PNG once every slice has arrived. */
    class Assembler {
        private val pending = HashMap<String, Array<String?>>()

        fun add(p: AppMessages.IconPart): ByteArray? {
            if (p.parts <= 0 || p.part !in 0 until p.parts) return null
            var slots = pending.getOrPut(p.pkg) { arrayOfNulls(p.parts) }
            if (slots.size != p.parts) slots = arrayOfNulls<String>(p.parts).also { pending[p.pkg] = it }
            slots[p.part] = p.data
            if (slots.any { it == null }) return null
            pending.remove(p.pkg)
            return runCatching { Base64.getDecoder().decode(slots.joinToString("")) }.getOrNull()
        }
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew testDebugUnitTest --tests dev.bikescreen.IconChunksTest`
Expected: PASS (5 tests)

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/dev/bikescreen/IconChunks.kt app/src/test/java/dev/bikescreen/IconChunksTest.kt
git commit -m "feat: chunked icon transfer"
```

---

### Task 3: App catalog (list, pins, recents, dock order)

**Files:**
- Create: `app/src/main/java/dev/bikescreen/AppCatalog.kt`
- Test: `app/src/test/java/dev/bikescreen/AppCatalogTest.kt`

**Interfaces:**
- Consumes: `AppMessages.Entry` (Task 1)
- Produces: `class AppCatalog(maxRecents: Int = 2)` with
  `data class App(pkg: String, label: String)`, `apps: Map<String, App>`, `pins: LinkedHashSet<String>`,
  `recents: ArrayDeque<String>`, `receive(e: AppMessages.Entry): Boolean`, `load(list: List<App>)`,
  `togglePin(pkg: String): Boolean` (true = now pinned), `opened(pkg: String)`, `dock(): List<App>`, `sorted(): List<App>`

- [ ] **Step 1: Write the failing test**

`app/src/test/java/dev/bikescreen/AppCatalogTest.kt`:

```kotlin
package dev.bikescreen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppCatalogTest {
    private fun feed(c: AppCatalog, vararg apps: Pair<String, String>): Boolean {
        var done = false
        apps.forEachIndexed { i, (pkg, label) -> done = c.receive(AppMessages.Entry(i, apps.size, pkg, label)) }
        return done
    }

    @Test fun fullListReplacesOld() {
        val c = AppCatalog()
        assertTrue(feed(c, "a" to "Maps", "b" to "Music"))
        assertEquals(setOf("a", "b"), c.apps.keys)
        assertTrue(feed(c, "c" to "Clock"))
        assertEquals(setOf("c"), c.apps.keys)
    }

    @Test fun partialListKeepsOld() {
        val c = AppCatalog()
        feed(c, "a" to "Maps")
        assertFalse(c.receive(AppMessages.Entry(0, 3, "x", "X")))
        assertEquals(setOf("a"), c.apps.keys)
    }

    @Test fun dockIsPinsThenTwoRecents() {
        val c = AppCatalog()
        feed(c, "a" to "A", "b" to "B", "c" to "C", "d" to "D")
        c.togglePin("a")
        c.opened("b"); c.opened("c"); c.opened("d"); c.opened("a")
        assertEquals(listOf("a", "d", "c"), c.dock().map { it.pkg })
    }

    @Test fun togglePinReportsState() {
        val c = AppCatalog()
        feed(c, "a" to "A")
        assertTrue(c.togglePin("a"))
        assertFalse(c.togglePin("a"))
        assertTrue(c.dock().isEmpty())
    }

    @Test fun uninstalledAppsLeaveDock() {
        val c = AppCatalog()
        feed(c, "a" to "A", "b" to "B")
        c.togglePin("a"); c.opened("b")
        feed(c, "c" to "C")
        assertTrue(c.dock().isEmpty())
        assertTrue(c.pins.isEmpty())
    }

    @Test fun sortedByLabelIgnoringCase() {
        val c = AppCatalog()
        feed(c, "1" to "youtube", "2" to "Maps", "3" to "clock")
        assertEquals(listOf("clock", "Maps", "youtube"), c.sorted().map { it.label })
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew testDebugUnitTest --tests dev.bikescreen.AppCatalogTest`
Expected: FAIL — `Unresolved reference: AppCatalog`

- [ ] **Step 3: Write minimal implementation**

`app/src/main/java/dev/bikescreen/AppCatalog.kt`:

```kotlin
package dev.bikescreen

/** The main phone's apps as the bike phone knows them, plus what goes in the dock. Pure Kotlin. */
class AppCatalog(private val maxRecents: Int = 2) {
    data class App(val pkg: String, val label: String)

    var apps: Map<String, App> = emptyMap()
        private set
    val pins = LinkedHashSet<String>()
    val recents = ArrayDeque<String>()

    private val staging = LinkedHashMap<String, App>()
    private var stagingTotal = -1

    /** Feed one list entry. Returns true when a complete new list has replaced the old one. */
    fun receive(e: AppMessages.Entry): Boolean {
        if (e.index == 0 || e.total != stagingTotal) {
            staging.clear()
            stagingTotal = e.total
        }
        staging[e.pkg] = App(e.pkg, e.label)
        if (staging.size < e.total) return false
        apps = LinkedHashMap(staging)
        staging.clear()
        stagingTotal = -1
        pins.retainAll(apps.keys)
        recents.retainAll { it in apps }
        return true
    }

    /** Restore a cached list. */
    fun load(list: List<App>) {
        apps = list.associateBy { it.pkg }
    }

    /** Returns true if the app is now pinned. */
    fun togglePin(pkg: String): Boolean {
        if (pins.remove(pkg)) return false
        pins.add(pkg)
        return true
    }

    fun opened(pkg: String) {
        recents.remove(pkg)
        recents.addFirst(pkg)
        while (recents.size > 10) recents.removeLast()
    }

    /** Pinned apps first, then the most recent unpinned ones. */
    fun dock(): List<App> =
        pins.mapNotNull { apps[it] } + recents.filter { it !in pins }.mapNotNull { apps[it] }.take(maxRecents)

    fun sorted(): List<App> = apps.values.sortedBy { it.label.lowercase() }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew testDebugUnitTest --tests dev.bikescreen.AppCatalogTest`
Expected: PASS (6 tests)

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/dev/bikescreen/AppCatalog.kt app/src/test/java/dev/bikescreen/AppCatalogTest.kt
git commit -m "feat: app catalog with pins and recents"
```

---

### Task 4: Main phone sends its app list

**Files:**
- Create: `app/src/main/java/dev/bikescreen/AppSource.kt`
- Modify: `app/src/main/java/dev/bikescreen/Protocol.kt` (`Protocol.COMMANDS`, `MainState`)
- Modify: `app/src/main/java/dev/bikescreen/MainSide.kt` (`command()`, `pump()`, `drop()`, `onMtuChanged`, `onCreate`, `Commands.run`, `PhoneListener.publishMedia`)

**Interfaces:**
- Consumes: `AppMessages.entry/iconPart` (Task 1), `IconChunks.split` (Task 2)
- Produces: `AppSource.send(ctx: Context)`; `MainState.bulk: ArrayDeque<String>`, `MainState.kick: (() -> Unit)?`, `MainState.payload: Int`; media message becomes `M|title|artist|playing|package`

- [ ] **Step 1: Protocol additions**

In `Protocol.kt`, change the command set:

```kotlin
    val COMMANDS = setOf("PLAY", "NEXT", "PREV", "VUP", "VDN", "ANS", "END", "APPS")
```

In `object MainState`, after `val latest = ...` add:

```kotlin
    /** Bulk messages (app list, icons) sent in order whenever no live update is waiting. */
    val bulk = ArrayDeque<String>()
    var kick: (() -> Unit)? = null
    var payload = 20
```

- [ ] **Step 2: Bulk queue in the main link**

In `MainSide.kt` `onCreate`, after `MainState.refreshScan = { updateScan() }` add:

```kotlin
        MainState.kick = { pump() }
```

In `onDestroy`, inside `MainState.apply { ... }` change `refreshScan = null` to `refreshScan = null; kick = null`.

In `onMtuChanged`, replace `if (status == BluetoothGatt.GATT_SUCCESS) payload = mtu - 3` with:

```kotlin
                if (status == BluetoothGatt.GATT_SUCCESS) { payload = mtu - 3; MainState.payload = payload }
```

In `drop()`, after `retries = 0` add:

```kotlin
        MainState.bulk.clear()
```

Replace the body of `pump()` from `val key = queue.firstOrNull() ?: return` to the end of the function with:

```kotlin
        // live updates (music, calls, turns) always go before bulk app-list traffic
        val key = queue.firstOrNull()
        val msg: String
        if (key != null) {
            queue.remove(key)
            msg = MainState.latest[key] ?: return pump()
        } else {
            msg = MainState.bulk.removeFirstOrNull() ?: return
        }
        val bytes = Protocol.fit(msg, payload)
        val type = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        writing = if (Build.VERSION.SDK_INT >= 33) {
            g.writeCharacteristic(c, bytes, type) == BluetoothStatusCodes.SUCCESS
        } else {
            c.writeType = type
            c.value = bytes
            g.writeCharacteristic(c)
        }
        if (writing) {
            handler.postDelayed(unstick, 3000)
        } else { // radio busy: put it back and retry shortly
            if (key != null) queue.add(key) else MainState.bulk.addFirst(msg)
            handler.postDelayed({ pump() }, 100)
        }
```

In `command(value)`, replace the `if (cmd in Protocol.COMMANDS)` line with:

```kotlin
        if (cmd in Protocol.COMMANDS || AppMessages.parseOpen(cmd) != null) handler.post { Commands.run(this, cmd) }
```

In `Commands.run`, add two branches to the `when (cmd)`:

```kotlin
            "APPS" -> AppSource.send(ctx)
            else -> AppMessages.parseOpen(cmd)?.let { /* projection (next plan) opens it on the hidden display */ }
```

In `PhoneListener.publishMedia()`, add the package as a 5th field:

```kotlin
        MainState.publish(
            Protocol.encode(
                "M",
                m?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: "",
                m?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: "",
                if (c.playbackState?.state == PlaybackState.STATE_PLAYING) 1 else 0,
                c.packageName
            )
        )
```

- [ ] **Step 3: AppSource**

`app/src/main/java/dev/bikescreen/AppSource.kt`:

```kotlin
package dev.bikescreen

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import java.io.ByteArrayOutputStream

/** MAIN phone: sends every launchable app (names first, icons after) to the bike screen. */
object AppSource {
    private const val ICON_PX = 48

    fun send(ctx: Context) {
        val pm = ctx.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(launcher, 0)
            .filter { it.activityInfo.packageName != ctx.packageName }
            .distinctBy { it.activityInfo.packageName }
            .map { Triple(it.activityInfo.packageName, it.loadLabel(pm).toString(), it) }
            .sortedBy { it.second.lowercase() }

        val msgs = ArrayList<String>()
        apps.forEachIndexed { i, (pkg, label, _) -> msgs += AppMessages.entry(i, apps.size, pkg, label) }
        apps.forEach { (pkg, _, info) ->
            // header "I|pkg|nn|nn|" must fit next to the slice in one packet
            val slice = (MainState.payload - pkg.length - 16).coerceAtLeast(16)
            val parts = IconChunks.split(png(info.loadIcon(pm)), slice)
            parts.forEachIndexed { n, d -> msgs += AppMessages.iconPart(pkg, n, parts.size, d) }
        }
        MainState.bulk.clear()
        MainState.bulk.addAll(msgs)
        MainState.kick?.invoke()
    }

    private fun png(d: Drawable): ByteArray {
        val bmp = Bitmap.createBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, ICON_PX, ICON_PX)
        d.draw(Canvas(bmp))
        return ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }
}
```

- [ ] **Step 4: Build and run unit tests**

Run: `./gradlew testDebugUnitTest assembleDebug`
Expected: BUILD SUCCESSFUL, all tests pass.

- [ ] **Step 5: Commit**

```bash
git add -A && git commit -m "feat: main phone streams its app list over BLE"
```

---

### Task 5: Bike phone stores the app list

**Files:**
- Create: `app/src/main/java/dev/bikescreen/AppStore.kt`
- Modify: `app/src/main/java/dev/bikescreen/Protocol.kt` (`BikeState`)
- Modify: `app/src/main/java/dev/bikescreen/BikeSide.kt` (`onCreate`, `onCharacteristicWriteRequest`, subscribe branch)

**Interfaces:**
- Consumes: `AppMessages.parseEntry/parseIconPart`, `IconChunks.Assembler`, `AppCatalog`
- Produces: `BikeState.catalog: AppCatalog`, `BikeState.icons: HashMap<String, Bitmap>`;
  `AppStore.init(ctx)`, `AppStore.handle(msg: String): Boolean`, `AppStore.savePrefs()`

- [ ] **Step 1: BikeState fields**

In `Protocol.kt` add `import android.graphics.Bitmap`, and in `object BikeState` after `var mainBattery` add:

```kotlin
    val catalog = AppCatalog()
    val icons = HashMap<String, Bitmap>()
```

- [ ] **Step 2: AppStore**

`app/src/main/java/dev/bikescreen/AppStore.kt`:

```kotlin
package dev.bikescreen

import android.content.Context
import android.content.SharedPreferences
import android.graphics.BitmapFactory
import java.io.File

/** BIKE phone: keeps the main phone's app list, icons, pins and recents across restarts. */
object AppStore {
    private lateinit var dir: File
    private lateinit var prefs: SharedPreferences
    private val assembler = IconChunks.Assembler()
    private var loaded = false

    fun init(ctx: Context) {
        if (loaded) return
        loaded = true
        dir = File(ctx.filesDir, "apps").apply { mkdirs() }
        prefs = ctx.getSharedPreferences("bikescreen", Context.MODE_PRIVATE)
        val list = File(dir, "apps.txt").takeIf { it.exists() }?.readLines().orEmpty().mapNotNull { line ->
            val tab = line.indexOf('\t')
            if (tab > 0) AppCatalog.App(line.substring(0, tab), line.substring(tab + 1)) else null
        }
        BikeState.catalog.load(list)
        prefs.getString("pins", "")!!.split(',').filter { it in BikeState.catalog.apps }
            .forEach { BikeState.catalog.pins.add(it) }
        prefs.getString("recents", "")!!.split(',').filter { it in BikeState.catalog.apps }
            .forEach { BikeState.catalog.recents.addLast(it) }
        list.forEach { app ->
            File(dir, "${app.pkg}.png").takeIf { it.exists() }
                ?.let { BitmapFactory.decodeFile(it.path) }
                ?.let { BikeState.icons[app.pkg] = it }
        }
    }

    /** Handles L/I messages. Returns false for anything else. */
    fun handle(msg: String): Boolean {
        val p = Protocol.decode(msg)
        when (p[0]) {
            "L" -> {
                val e = AppMessages.parseEntry(p) ?: return true
                if (BikeState.catalog.receive(e)) {
                    File(dir, "apps.txt").writeText(BikeState.catalog.sorted().joinToString("\n") { "${it.pkg}\t${it.label}" })
                    savePrefs()
                    BikeState.changed()
                }
            }
            "I" -> {
                val part = AppMessages.parseIconPart(p) ?: return true
                val png = assembler.add(part) ?: return true
                File(dir, "${part.pkg}.png").writeBytes(png)
                BitmapFactory.decodeByteArray(png, 0, png.size)?.let {
                    BikeState.icons[part.pkg] = it
                    BikeState.changed()
                }
            }
            else -> return false
        }
        return true
    }

    fun savePrefs() {
        prefs.edit()
            .putString("pins", BikeState.catalog.pins.joinToString(","))
            .putString("recents", BikeState.catalog.recents.joinToString(","))
            .apply()
    }
}
```

- [ ] **Step 3: Wire it into the bike link**

In `BikeSide.kt` `onCreate`, after `BikeState.name = screenName()` add:

```kotlin
        AppStore.init(this)
```

In `onCharacteristicWriteRequest`, replace `handler.post { BikeState.apply(msg) }` with:

```kotlin
handler.post { if (!AppStore.handle(msg)) BikeState.apply(msg) }
```

In `onDescriptorWriteRequest`, in the `if (on)` branch, after `status("Connected")` add:

```kotlin
                    BikeState.send?.invoke("APPS") // refresh the main phone's app list every connection
```

- [ ] **Step 4: Build**

Run: `./gradlew testDebugUnitTest assembleDebug`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 5: Commit**

```bash
git add -A && git commit -m "feat: bike phone caches the main phone's apps"
```

---

### Task 6: The riding dock UI

**Files:**
- Modify: `app/src/main/java/dev/bikescreen/Ui.kt` (helpers → `internal`, new `Icon` kinds, delete old `BikeActivity`)
- Create: `app/src/main/java/dev/bikescreen/Dock.kt`
- Modify: `app/build.gradle.kts` (version 0.4.0)

**Interfaces:**
- Consumes: `BikeState.catalog/icons/send/...`, `AppStore.init/savePrefs`, `AppMessages.open`, `Palette`, `text/pill/card/rounded/pressable/dp/fill/wrap/onTap/iconButton/caption`, `Icon`, `batteryOf`
- Produces: `class BikeActivity : Activity` (same name, manifest unchanged)

- [ ] **Step 1: Share the UI helpers and remove the old riding screen**

```bash
cd app/src/main/java/dev/bikescreen
sed -i 's/^private fun Context\./internal fun Context./; s/^private fun View\.onTap/internal fun View.onTap/; s/^private object Palette/internal object Palette/; s/^private class Icon/internal class Icon/' Ui.kt
sed -i '/^\/\/ ---------- the riding screen ----------$/,$d' Ui.kt
```

Then in `Ui.kt`, inside `Icon.onDraw`'s `when (kind)`, add two kinds before the closing brace:

```kotlin
            "home" -> {
                path.moveTo(x - s, y - s * 0.05f); path.lineTo(x, y - s); path.lineTo(x + s, y - s * 0.05f); path.close()
                c.drawRoundRect(x - s * 0.7f, y - s * 0.1f, x + s * 0.7f, y + s, s / 6, s / 6, paint)
            }
            "grid" -> for (i in 0..1) for (j in 0..1) {
                val l = x - s + i * s * 1.1f
                val t = y - s + j * s * 1.1f
                c.drawRoundRect(l, t, l + s * 0.9f, t + s * 0.9f, s / 5, s / 5, paint)
            }
```

Remove now-unused imports from `Ui.kt` only if the compiler flags them (warnings are fine).

- [ ] **Step 2: Write Dock.kt**

`app/src/main/java/dev/bikescreen/Dock.kt`:

```kotlin
package dev.bikescreen

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.os.Bundle
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextClock
import android.widget.TextView
import android.widget.Toast

/**
 * BIKE phone: the riding dock. Status strip on top, a stage (home or an app) in the middle,
 * and a dock that never moves (left rail in landscape, bottom bar in portrait).
 * Every app here belongs to the MAIN phone; the bike phone never opens its own apps.
 */
class BikeActivity : Activity() {
    private lateinit var linkView: TextView
    private lateinit var batteryView: TextView
    private lateinit var dockApps: LinearLayout
    private lateinit var home: View
    private lateinit var appStage: LinearLayout
    private lateinit var appStageIcon: FrameLayout
    private lateinit var appStageName: TextView
    private lateinit var navCard: LinearLayout
    private lateinit var navMain: TextView
    private lateinit var navSub: TextView
    private lateinit var song: TextView
    private lateinit var artist: TextView
    private lateinit var play: Icon
    private lateinit var callBanner: LinearLayout
    private lateinit var callKind: TextView
    private lateinit var caller: TextView
    private lateinit var accept: TextView
    private lateinit var decline: TextView
    private lateinit var sheet: ScrollView
    private lateinit var sheetBody: LinearLayout
    private var landscape = false
    private var openPkg: String? = null
    private var bikeBattery = "--"
    private val render = { render() }

    private val battery = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val (pct, charging) = batteryOf(i)
            bikeBattery = "$pct%" + if (charging) " ⚡" else ""
            render()
        }
    }

    private fun send(cmd: String) = BikeState.send?.invoke(cmd)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor = Palette.BG
        window.navigationBarColor = Palette.BG
        AppStore.init(this)
        build()
        startForegroundService(Intent(this, BikeLinkService::class.java))
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        build()
        render()
    }

    override fun onStart() {
        super.onStart()
        BikeState.listeners.add(render)
        registerReceiver(battery, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        window.insetsController?.hide(WindowInsets.Type.statusBars()) // nav bar stays: Back/Home always work
        render()
    }

    override fun onStop() {
        BikeState.listeners.remove(render)
        unregisterReceiver(battery)
        super.onStop()
    }

    /** Back closes the app sheet, then the open app, then leaves to the phone's home screen. */
    @Deprecated("Still called for apps without predictive back")
    override fun onBackPressed() {
        when {
            sheet.visibility == View.VISIBLE -> sheet.visibility = View.GONE
            openPkg != null -> goHome()
            else -> moveTaskToBack(true)
        }
    }

    // ---------- layout ----------

    private fun build() {
        landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

        val strip = buildStatusStrip()
        home = buildHome()
        appStage = buildAppStage()
        val stage = FrameLayout(this).apply {
            addView(home)
            addView(appStage)
        }
        val dock = buildDock()
        callBanner = buildCallBanner()
        sheet = buildSheet()

        val main = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        main.addView(strip, LinearLayout.LayoutParams(-1, -2))
        main.addView(stage, LinearLayout.LayoutParams(-1, 0, 1f))

        val shell = if (landscape) {
            LinearLayout(this).apply {
                addView(dock, LinearLayout.LayoutParams(dp(104), -1))
                addView(main, LinearLayout.LayoutParams(0, -1, 1f))
            }
        } else {
            main.apply { addView(dock, LinearLayout.LayoutParams(-1, dp(96))) }
        }

        setContentView(FrameLayout(this).apply {
            setBackgroundColor(Palette.BG)
            setPadding(dp(6), dp(6), dp(6), dp(6))
            addView(shell)
            addView(callBanner, FrameLayout.LayoutParams(-1, dp(120), Gravity.BOTTOM).apply {
                setMargins(if (landscape) dp(116) else dp(6), 0, dp(6), if (landscape) dp(6) else dp(108))
            })
            addView(sheet)
        })
    }

    private fun buildStatusStrip(): View {
        linkView = text(14f, Palette.DIM, bold = true)
        batteryView = text(14f, Palette.DIM, bold = true)
        val clock = TextClock(this).apply {
            textSize = 15f
            setTextColor(Palette.TEXT)
            typeface = android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.BOLD)
        }
        return LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(6), dp(12), dp(6))
            addView(clock, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(14) })
            addView(linkView, LinearLayout.LayoutParams(0, -2, 1f))
            addView(batteryView, LinearLayout.LayoutParams(-2, -2))
        }
    }

    private fun buildHome(): View {
        navMain = text(if (landscape) 42f else 48f, Palette.INK, bold = true, lines = 2)
        navSub = text(19f, 0xCC121416.toInt(), lines = 2)
        navCard = card().apply {
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(Palette.SIGN, 8)
            setPadding(dp(22), dp(18), dp(22), dp(18))
            addView(navMain.apply { setPadding(0, 0, 0, dp(4)) })
            addView(navSub)
            onTap { if (BikeState.connected) openApp(PhoneListener.MAPS) }
        }

        song = text(22f, bold = true)
        artist = text(16f, Palette.DIM)
        play = iconButton("play") { send("PLAY") }
        val music = card().apply {
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(song)
                addView(artist.apply { setPadding(0, 0, 0, dp(10)) })
                onTap { BikeState.media?.getOrNull(4)?.takeIf { it.isNotEmpty() }?.let { openApp(it) } }
            })
            addView(LinearLayout(context).apply {
                addView(iconButton("prev") { send("PREV") }, fill(1f, vertical = false, gap = 5))
                addView(play, fill(1.3f, vertical = false, gap = 5))
                addView(iconButton("next") { send("NEXT") }, fill(1f, vertical = false, gap = 5))
            }, LinearLayout.LayoutParams(-1, 0, 1f))
        }

        return LinearLayout(this).apply {
            orientation = if (landscape) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            addView(navCard, fill(1.2f, vertical = !landscape))
            addView(music, fill(1f, vertical = !landscape))
        }
    }

    private fun buildAppStage(): LinearLayout {
        appStageIcon = FrameLayout(this)
        appStageName = text(28f, bold = true).apply { gravity = Gravity.CENTER }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(dp(32), dp(24), dp(32), dp(24))
            addView(appStageIcon, LinearLayout.LayoutParams(dp(88), dp(88)))
            addView(appStageName, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })
            addView(text(16f, Palette.DIM, lines = 4).apply {
                gravity = Gravity.CENTER
                text = "Showing your phone's apps here arrives with projection in the next update."
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
            addView(pill("Back to home", Palette.RAISED, 17f) { goHome() },
                LinearLayout.LayoutParams(-2, dp(52)).apply { topMargin = dp(24) })
        }
    }

    private fun buildDock(): View {
        dockApps = LinearLayout(this).apply {
            orientation = if (landscape) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        fun slot(v: View) = if (landscape) LinearLayout.LayoutParams(-1, 0, 1f) else LinearLayout.LayoutParams(0, -1, 1f)
        return LinearLayout(this).apply {
            orientation = if (landscape) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            background = rounded(Palette.CARD, 26)
            setPadding(dp(6), dp(6), dp(6), dp(6))
            val homeBtn = iconButton("home", Palette.CARD) { goHome() }
            addView(homeBtn, slot(homeBtn).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
            addView(dockApps, if (landscape) LinearLayout.LayoutParams(-1, 0, 3f) else LinearLayout.LayoutParams(0, -1, 3f))
            val all = iconButton("grid", Palette.CARD) { showSheet() }
            addView(all, slot(all).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
            val down = iconButton("minus", Palette.CARD) { send("VDN") }
            addView(down, slot(down).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
            val up = iconButton("plus", Palette.CARD) { send("VUP") }
            addView(up, slot(up).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
        }
    }

    private fun buildCallBanner(): LinearLayout {
        callKind = text(14f, Palette.DIM)
        caller = text(26f, bold = true)
        decline = pill("Decline", Palette.RED, 20f) { send("END") }
        accept = pill("Answer", Palette.GREEN, 20f) { send("ANS") }
        return LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(Palette.RAISED, 26)
            setPadding(dp(18), dp(12), dp(12), dp(12))
            visibility = View.GONE
            isClickable = true
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(callKind)
                addView(caller)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(decline, LinearLayout.LayoutParams(dp(130), -1).apply { leftMargin = dp(8) })
            addView(accept, LinearLayout.LayoutParams(dp(130), -1).apply { leftMargin = dp(8) })
        }
    }

    private fun buildSheet(): ScrollView {
        sheetBody = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(24))
        }
        return ScrollView(this).apply {
            setBackgroundColor(Palette.BG)
            visibility = View.GONE
            isClickable = true
            addView(sheetBody)
        }
    }

    // ---------- behaviour ----------

    private fun appIcon(app: AppCatalog.App): View {
        val bmp = BikeState.icons[app.pkg]
        return if (bmp != null) {
            ImageView(this).apply { setImageBitmap(bmp); scaleType = ImageView.ScaleType.FIT_CENTER }
        } else {
            text(22f, bold = true).apply {
                text = app.label.take(1).uppercase()
                gravity = Gravity.CENTER
                background = rounded(Palette.RAISED, 14)
            }
        }
    }

    private fun openApp(pkg: String) {
        val app = BikeState.catalog.apps[pkg] ?: AppCatalog.App(pkg, if (pkg == PhoneListener.MAPS) "Maps" else pkg)
        openPkg = pkg
        BikeState.catalog.opened(pkg)
        AppStore.savePrefs()
        send(AppMessages.open(pkg))
        appStageIcon.removeAllViews()
        appStageIcon.addView(appIcon(app), FrameLayout.LayoutParams(-1, -1))
        appStageName.text = app.label
        sheet.visibility = View.GONE
        render()
    }

    private fun goHome() {
        openPkg = null
        render()
    }

    private fun showSheet() {
        sheetBody.removeAllViews()
        sheetBody.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(text(28f, bold = true).apply { text = "Your phone's apps" }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(pill("Close", Palette.RAISED, 16f) { sheet.visibility = View.GONE }, LinearLayout.LayoutParams(-2, dp(48)))
        })
        sheetBody.addView(text(14f, Palette.DIM, lines = 2).apply {
            text = "Tap to open. Hold to pin it to the dock."
            setPadding(0, dp(4), 0, dp(12))
        })

        val apps = BikeState.catalog.sorted()
        if (apps.isEmpty()) {
            sheetBody.addView(card().apply {
                addView(text(17f, lines = 3).apply {
                    text = if (BikeState.connected) "Loading your phone's apps…" else "Connect to your phone to see its apps."
                })
            }, wrap())
        }
        val perRow = if (landscape) 6 else 4
        apps.chunked(perRow).forEach { row ->
            sheetBody.addView(LinearLayout(this).apply {
                row.forEach { app ->
                    addView(LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER_HORIZONTAL
                        background = pressable(Palette.BG, 18)
                        setPadding(dp(4), dp(10), dp(4), dp(10))
                        addView(appIcon(app), LinearLayout.LayoutParams(dp(56), dp(56)))
                        addView(text(13f, if (app.pkg in BikeState.catalog.pins) Palette.SIGN else Palette.TEXT).apply {
                            text = app.label
                            gravity = Gravity.CENTER
                        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
                        onTap { openApp(app.pkg) }
                        setOnLongClickListener {
                            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                            val pinned = BikeState.catalog.togglePin(app.pkg)
                            AppStore.savePrefs()
                            Toast.makeText(context, if (pinned) "Pinned ${app.label} to the dock" else "Removed ${app.label} from the dock", Toast.LENGTH_SHORT).show()
                            showSheet()
                            render()
                            true
                        }
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                }
                repeat(perRow - row.size) { addView(View(context), LinearLayout.LayoutParams(0, 1, 1f)) }
            }, wrap(0))
        }

        sheetBody.addView(pill("Exit BikeScreen (hold)", Palette.RAISED, 16f, Palette.DIM) {
            Toast.makeText(this, "Hold to exit", Toast.LENGTH_SHORT).show()
        }.apply { setOnLongClickListener { exit(); true } }, wrap().apply { topMargin = dp(24) })
        sheet.visibility = View.VISIBLE
    }

    private fun exit() {
        stopService(Intent(this, BikeLinkService::class.java))
        getSharedPreferences("bikescreen", MODE_PRIVATE).edit().remove("role").apply()
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }

    private fun render() {
        val s = BikeState

        linkView.text = if (s.connected) "● Connected" else "○ ${s.status}"
        linkView.setTextColor(if (s.connected) Palette.GREEN else Palette.AMBER)
        val main = s.mainBattery?.let { it.getOrElse(1) { "?" } + "%" + if (it.getOrNull(2) == "1") " ⚡" else "" } ?: "--"
        batteryView.text = "Phone $main    Screen $bikeBattery"

        // stage
        home.visibility = if (openPkg == null) View.VISIBLE else View.GONE
        appStage.visibility = if (openPkg == null) View.GONE else View.VISIBLE

        if (!s.connected) {
            navCard.background = rounded(Palette.RAISED, 8)
            navMain.setTextColor(Palette.TEXT)
            navSub.setTextColor(Palette.DIM)
            navMain.text = "Waiting for your phone"
            navSub.text = "On your main phone, open BikeScreen and tap Connect next to “${s.name.ifEmpty { "this phone" }}”."
        } else {
            navCard.background = rounded(Palette.SIGN, 8)
            navMain.setTextColor(Palette.INK)
            navSub.setTextColor(0xCC121416.toInt())
            navMain.text = s.nav?.getOrNull(1)?.ifEmpty { null } ?: "No route"
            navSub.text = s.nav?.getOrNull(2)?.ifEmpty { null } ?: "Tap to open Maps from your phone"
        }

        song.text = s.media?.getOrNull(1)?.ifEmpty { null } ?: "Nothing playing"
        artist.text = s.media?.getOrNull(2)?.ifEmpty { null } ?: " "
        play.kind = if (s.media?.getOrNull(3) == "1") "pause" else "play"

        // dock: pinned + recent apps from the main phone (max 3)
        dockApps.removeAllViews()
        s.catalog.dock().take(3).forEach { app ->
            val tile = FrameLayout(this).apply {
                background = pressable(if (app.pkg == openPkg) Palette.RAISED else Palette.CARD, 18)
                setPadding(dp(10), dp(10), dp(10), dp(10))
                addView(appIcon(app), FrameLayout.LayoutParams(-1, -1))
                onTap { if (openPkg == app.pkg) goHome() else openApp(app.pkg) }
            }
            val lp = if (landscape) LinearLayout.LayoutParams(-1, 0, 1f) else LinearLayout.LayoutParams(0, -1, 1f)
            dockApps.addView(tile, lp.apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
        }

        // call banner over everything except the app sheet
        val call = s.call
        callBanner.visibility = if (call == null) View.GONE else View.VISIBLE
        if (call != null) {
            val ringing = call.getOrNull(2) == "r"
            callKind.text = if (ringing) "Incoming call" else "On call"
            caller.text = call.getOrNull(1) ?: "Call"
            accept.visibility = if (ringing) View.VISIBLE else View.GONE
            decline.text = if (ringing) "Decline" else "Hang up"
        }
    }
}
```

- [ ] **Step 3: Version bump**

In `app/build.gradle.kts`: `versionCode = 4`, `versionName = "0.4.0"`.

- [ ] **Step 4: Build and test**

Run: `./gradlew testDebugUnitTest assembleDebug`
Expected: BUILD SUCCESSFUL; `app/build/outputs/apk/debug/BikeScreen-v0.4.0-debug.apk` exists.

- [ ] **Step 5: Device checklist**

Install on both phones, then confirm:
1. Bike screen shows status strip (time, link, both batteries), home (turn sign + music) and the dock (Home, apps, All apps, −, +).
2. Within ~30 s of connecting, All apps lists the **main phone's** apps with icons (names first, icons fill in).
3. Hold an app → "Pinned … to the dock"; it appears in the dock and survives an app restart.
4. Tap an app → stage shows its icon + "arrives with projection" panel; dock tile highlighted; tap it again → home.
5. Nothing on the bike screen opens a bike-phone app. Exit is only via All apps → hold "Exit BikeScreen".
6. Incoming call → banner at the bottom with Answer/Decline; the home stays visible above it.
7. Rotate the bike phone → dock moves between left rail and bottom bar.

- [ ] **Step 6: Commit**

```bash
git add -A && git commit -m "feat: riding dock with the main phone's apps (v0.4.0)"
```
