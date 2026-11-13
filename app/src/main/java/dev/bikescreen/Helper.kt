package dev.bikescreen

import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.hardware.input.InputManager
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyEvent
import android.view.MotionEvent
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import kotlin.system.exitProcess

/*
 * Everything in this file runs on the MAIN phone in the shell-privileged helper process ([HelperMain]),
 * not in the BikeScreen app. Shell rights let it create a hidden display, launch apps onto it
 * and inject touches into it. It must not touch MainState/BikeState (different process).
 */

private const val TAG = "BikeScreenHelper"

/** Entry point Shizuku instantiates (it prefers the Context constructor). */
class HelperService() : IHelper.Stub() {
    private var context: Context? = null

    constructor(context: Context) : this() {
        this.context = context
    }

    override fun destroy() {
        exitProcess(0)
    }

    override fun start(token: String): String {
        ProjectionServer.ensure(token, context)
        return "ok"
    }

    /** Phone screen on/off while riding (driven over Bluetooth, so it works from the bike's home screen too). */
    override fun screen(on: Boolean) = ProjectionServer.dark(!on)
}

/**
 * Wire format (TCP, big-endian, java.io.Data streams):
 *   bike -> helper: UTF "HELLO <token> <width> <height> <dpi>", then UTF commands:
 *                   "OPEN <package>", "TOUCH <action> <x> <y>", "KEY <keycode>"
 *   helper -> bike: byte 0, int width, int height          (display ready)
 *                   byte 1, int flags, long ptsUs, int size, bytes   (one H.264 buffer)
 *                   byte 2                                  (no app left: bike returns home)
 */
object ProjectionServer {
    const val PORT = 27183
    private var thread: Thread? = null

    /** Riding mode: keep the phone's own panel dark, across sessions, until told otherwise. */
    @Volatile var keepDark = false
        private set
    private var darkThread: Thread? = null

    /** Dark mode must be renewed (bike heartbeat or live video); without it the screen comes back. */
    private const val DARK_LEASE_MS = 30_000L
    @Volatile private var darkUntil = 0L

    @Synchronized
    fun dark(on: Boolean) {
        val wasDark = keepDark
        keepDark = on
        if (on) renewDark()
        if (on && !wasDark) {
            // Put a black touch-catcher on the phone's own screen: it blocks pocket touches and is
            // where the rider holds 5 s to take the phone back. (Shell may start activities.)
            runCatching {
                sh("am", "start", "--display", "0", "--ez", "fromHelper", "true",
                    "-n", "dev.bikescreen/.RideBlankActivity")
            }
        }
        panel(!on)
        if (on && darkThread?.isAlive != true) {
            // Android re-lights the panel on notifications, calls, etc.; quietly switch it back off —
            // but only while someone keeps renewing the lease. Phones disconnected, app killed,
            // anything unexpected → the lease runs out and the rider gets their screen back.
            darkThread = Thread({
                while (keepDark) {
                    runCatching { Thread.sleep(3000) }
                    if (!keepDark) break
                    if (System.currentTimeMillis() > darkUntil) {
                        keepDark = false
                        panel(true)
                        Log.i(TAG, "dark lease expired: screen back on")
                        break
                    }
                    panel(false)
                }
            }, "bikescreen-keep-dark").apply { isDaemon = true; start() }
        }
    }

    /** Called by the bike's heartbeat and by live video sessions. */
    fun renewDark() {
        darkUntil = System.currentTimeMillis() + DARK_LEASE_MS
    }

    /**
     * Phone's real screen (display 0) on/off without sleeping the device, so the hidden display and
     * the bike's taps keep working. Android 14+: `cmd display power-off/power-reset`.
     */
    private fun panel(on: Boolean) {
        val out = runCatching { sh("cmd", "display", if (on) "power-reset" else "power-off", "0") }.getOrDefault("error")
        if (!out.contains("Unknown", ignoreCase = true) && !out.contains("error", ignoreCase = true)) return
        // Older Android: the SurfaceFlinger route (getInternalDisplayToken was removed in newer releases).
        runCatching {
            val sc = Class.forName("android.view.SurfaceControl")
            val token = sc.getMethod("getInternalDisplayToken").invoke(null) as? android.os.IBinder ?: return
            sc.getMethod("setDisplayPowerMode", android.os.IBinder::class.java, Int::class.javaPrimitiveType)
                .invoke(null, token, if (on) 2 else 0)
        }.onFailure { Log.w(TAG, "screen ${if (on) "on" else "off"} failed: $out", it) }
    }

    /** Run a shell command (this process IS the shell uid) and return its output. */
    fun sh(vararg cmd: String): String {
        val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor()
        return out
    }

    @Synchronized
    fun ensure(token: String, ctx: Context?) {
        if (thread?.isAlive == true) return
        thread = Thread({ serve(token, ctx) }, "bikescreen-server").apply { start() }
    }

    private var current: Socket? = null

    private fun serve(token: String, ctx: Context?) {
        try {
            // an older helper may still be exiting and holding the port: retry for a few seconds
            var bound: ServerSocket? = null
            for (i in 0 until 50) {
                bound = runCatching { ServerSocket().apply { reuseAddress = true; bind(java.net.InetSocketAddress(PORT)) } }.getOrNull()
                if (bound != null) break
                Thread.sleep(100)
            }
            (bound ?: throw IOException("port $PORT busy")).use { server ->
                while (true) {
                    val socket = server.accept()
                    socket.keepAlive = true
                    // Newest connection wins. There is only one bike, so a new connection means the old
                    // one is dead (bike app restarted, Wi-Fi dropped). Closing it unblocks a session that
                    // was stuck writing video to a peer that no longer exists.
                    synchronized(this) {
                        current?.let { old -> runCatching { old.close() } }
                        current = socket
                    }
                    Thread({
                        runCatching { Session(socket, token, shellContext(ctx)).run() }
                            .onFailure { Log.w(TAG, "session ended", it) }
                        runCatching { socket.close() }
                        synchronized(this) { if (current === socket) current = null }
                    }, "bikescreen-session").start()
                }
            }
        } catch (e: IOException) {
            Log.e(TAG, "server stopped", e)
        }
    }

    /** A Context that identifies as the shell package, which owns this process's uid. */
    private fun shellContext(ctx: Context?): Context {
        val base = ctx ?: run {
            val at = Class.forName("android.app.ActivityThread")
            val thread = at.getMethod("systemMain").invoke(null)
            at.getMethod("getSystemContext").invoke(thread) as Context
        }
        return base.createPackageContext("com.android.shell", 0)
    }
}

private class Session(private val socket: Socket, private val token: String, private val shell: Context) {
    // public flags + hidden ones (values from android.hardware.display.DisplayManager)
    private val flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
        DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
        (1 shl 6) or   // SUPPORTS_TOUCH
        (1 shl 7) or   // ROTATES_WITH_CONTENT
        // no DESTROY_CONTENT_ON_REMOVAL (1 shl 8): rotating the bike makes a new display, and that
        // flag killed the app on the old one (navigation stopped). Now the app moves to the phone's
        // own screen for a moment and open() moves it back onto the new display.
        (1 shl 10) or  // TRUSTED
        (1 shl 11) or  // OWN_DISPLAY_GROUP
        (1 shl 12) or  // ALWAYS_UNLOCKED
        (1 shl 13) or  // TOUCH_FEEDBACK_DISABLED
        (1 shl 14)     // OWN_FOCUS

    private var displayId = -1
    private var downTime = 0L

    fun run() {
        socket.tcpNoDelay = true
        val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
        val out = DataOutputStream(BufferedOutputStream(socket.getOutputStream(), 1 shl 16))

        val hello = input.readUTF().split(' ')
        if (hello.size < 5 || hello[0] != "HELLO" || hello[1] != token) return
        // encoders want even sizes; multiples of 8 are safe on every chip
        val width = (hello[2].toIntOrNull() ?: return).coerceIn(320, 2560) and 7.inv()
        val height = (hello[3].toIntOrNull() ?: return).coerceIn(320, 2560) and 7.inv()
        val dpi = (hello[4].toIntOrNull() ?: 320).coerceIn(120, 640)
        val fps = (hello.getOrNull(5)?.toIntOrNull() ?: 60).coerceIn(15, 60) // the bike's battery mode

        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, 8_000_000) // the private Wi-Fi link has plenty of room
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, fps.toFloat()) // 60 = smooth panning; 30 saves the bike's battery
            // stream, don't batch: realtime priority and minimum encoder latency
            setInteger(MediaFormat.KEY_PRIORITY, 0)
            setInteger(MediaFormat.KEY_LATENCY, 1)
            // a still screen still sends a frame, so a tap on the bike never waits for the next change
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val surface = codec.createInputSurface()
        codec.start()

        var display: VirtualDisplay? = null
        try {
            val dm = shell.getSystemService(DisplayManager::class.java)
            display = dm.createVirtualDisplay("BikeScreen", width, height, dpi, surface, flags)
            displayId = display.display.displayId
            showKeyboardHere(displayId)

            out.writeByte(0); out.writeInt(width); out.writeInt(height); out.flush()

            Thread({ controls(input) }, "bikescreen-controls").apply { isDaemon = true; start() }
            // When the last app on our display is gone (Back past its first screen, closed, crashed),
            // tell the bike so it returns to its home screen instead of showing an empty black picture.
            Thread({
                var hadApp = false
                while (!socket.isClosed) {
                    runCatching { Thread.sleep(1200) }
                    if (ProjectionServer.keepDark) ProjectionServer.renewDark() // live video keeps it dark
                    val has = hasTasks()
                    if (has) hadApp = true
                    else if (hadApp) {
                        hadApp = false
                        runCatching { synchronized(out) { out.writeByte(2); out.flush() } }
                    }
                }
            }, "bikescreen-watch").apply { isDaemon = true; start() }

            val info = MediaCodec.BufferInfo()
            var bytes = ByteArray(0)
            while (!socket.isClosed) {
                val index = codec.dequeueOutputBuffer(info, 200_000)
                if (index < 0) continue
                val buf = codec.getOutputBuffer(index)
                if (buf != null && info.size > 0) {
                    if (bytes.size < info.size) bytes = ByteArray(info.size)
                    buf.position(info.offset)
                    buf.get(bytes, 0, info.size)
                    synchronized(out) { // the watcher thread writes to the same stream
                        out.writeByte(1)
                        out.writeInt(info.flags)
                        out.writeLong(info.presentationTimeUs)
                        out.writeInt(info.size)
                        out.write(bytes, 0, info.size)
                        out.flush()
                    }
                }
                codec.releaseOutputBuffer(index, false)
            }
        } catch (e: IOException) {
            // bike went away
        } finally {
            // The phone stays dark when the video ends (e.g. bike went to its home screen);
            // the main app lights it again when the bike disconnects or the rider asks.
            display?.release()
            runCatching { codec.stop() }
            codec.release()
            surface.release()
        }
    }

    private fun controls(input: DataInputStream) {
        try {
            while (true) {
                val p = input.readUTF().split(' ')
                when (p[0]) {
                    "OPEN" -> p.getOrNull(1)?.let { open(it) }
                    "TOUCH" -> if (p.size >= 4) touch(p[1].toInt(), p[2].toFloat(), p[3].toFloat())
                    "KEY" -> p.getOrNull(1)?.toIntOrNull()?.let { key(it) }
                    "SCREEN" -> ProjectionServer.dark(p.getOrNull(1) == "0")
                }
            }
        } catch (e: Exception) {
            runCatching { socket.close() } // stops the video loop too
        }
    }

    /**
     * Put an app on the hidden display. An app that's already running keeps its task wherever it
     * lives (usually the main screen) and `am start --display` alone just brings it forward THERE —
     * so first move its existing task to our display, then start/bring it forward on our display.
     */
    private fun open(pkg: String) {
        val component = shell.packageManager.getLaunchIntentForPackage(pkg)?.component ?: return
        findRootTask(pkg)?.let { (rootId, onDisplay) ->
            if (onDisplay != displayId) run("am", "display", "move-stack", rootId.toString(), displayId.toString())
        }
        run("am", "start", "--display", displayId.toString(), "-n", component.flattenToShortString())
        // No dark(true) here: the bike sends DARK through the main app when it opens an app, so the
        // main app knows and tells the bike's moon. Darkening here too left the moon out of sync.
        Log.i(TAG, "open $pkg -> display $displayId (task ${findRootTask(pkg)})")
    }

    /** (root task id, display id) of the app's task, from `am stack list`; null if it isn't running. */
    private fun findRootTask(pkg: String): Pair<Int, Int>? {
        val text = runCatching { run("am", "stack", "list") }.getOrDefault("")
        var root = -1
        var display = -1
        for (line in text.lineSequence()) {
            val t = line.trim()
            if (t.startsWith("RootTask id=")) {
                root = t.substringAfter("RootTask id=").substringBefore(' ').toIntOrNull() ?: -1
                display = t.substringAfter("displayId=", "-1").substringBefore(' ').toIntOrNull() ?: -1
            } else if (t.startsWith("taskId=") && t.substringAfter(": ").startsWith("$pkg/") && root >= 0) {
                return root to display
            }
        }
        return null
    }

    private fun run(vararg cmd: String) = ProjectionServer.sh(*cmd)

    /**
     * By default Android shows the keyboard on the phone's own screen, not on an extra display —
     * so typing in a projected app had no keyboard on the bike. Ask the window manager to show the
     * keyboard locally on our display (DISPLAY_IME_POLICY_LOCAL = 0). Hidden API, allowed for shell.
     */
    private fun showKeyboardHere(id: Int) {
        runCatching {
            val binder = Class.forName("android.os.ServiceManager")
                .getMethod("getService", String::class.java).invoke(null, "window") as android.os.IBinder
            val wm = Class.forName("android.view.IWindowManager\$Stub")
                .getMethod("asInterface", android.os.IBinder::class.java).invoke(null, binder)
            wm.javaClass.getMethod("setDisplayImePolicy", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                .invoke(wm, id, 0)
            Log.i(TAG, "keyboard policy LOCAL on display $id")
        }.onFailure { Log.w(TAG, "couldn't set keyboard policy on display $id", it) }
    }

    /** Is any real app task still on our hidden display? (from `am stack list`) */
    private fun hasTasks(): Boolean {
        val text = runCatching { run("am", "stack", "list") }.getOrDefault("")
        var onOurs = false
        for (line in text.lineSequence()) {
            val t = line.trim()
            if (t.startsWith("RootTask id=")) {
                onOurs = t.substringAfter("displayId=", "-1").substringBefore(' ').toIntOrNull() == displayId
            } else if (onOurs && t.startsWith("taskId=") && !t.contains(": unknown")) {
                return true
            }
        }
        return false
    }

    private fun touch(action: Int, x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) downTime = now
        val e = MotionEvent.obtain(downTime, now, action, x, y, 1f, 1f, 0, 1f, 1f, 0, 0)
        e.source = InputDevice.SOURCE_TOUCHSCREEN
        inject(e)
        e.recycle()
    }

    private fun key(code: Int) {
        val now = SystemClock.uptimeMillis()
        inject(KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0).apply { source = InputDevice.SOURCE_KEYBOARD })
        inject(KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0).apply { source = InputDevice.SOURCE_KEYBOARD })
    }

    // InputEvent.setDisplayId and InputManager.injectInputEvent are hidden APIs, allowed for shell.
    private val inputManager by lazy { shell.getSystemService(InputManager::class.java) }
    private val setDisplayId by lazy {
        InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType)
    }
    private val injectInputEvent by lazy {
        InputManager::class.java.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
    }

    private fun inject(e: InputEvent) {
        setDisplayId.invoke(e, displayId)
        injectInputEvent.invoke(inputManager, e, 0) // 0 = INJECT_INPUT_EVENT_MODE_ASYNC
    }
}
