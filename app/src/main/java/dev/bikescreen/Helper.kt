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
 * Everything in this file runs on the MAIN phone inside Shizuku's shell-privileged process,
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
}

/**
 * Wire format (TCP, big-endian, java.io.Data streams):
 *   bike -> helper: UTF "HELLO <token> <width> <height> <dpi>", then UTF commands:
 *                   "OPEN <package>", "TOUCH <action> <x> <y>", "KEY <keycode>"
 *   helper -> bike: byte 0, int width, int height          (display ready)
 *                   byte 1, int flags, long ptsUs, int size, bytes   (one H.264 buffer)
 */
object ProjectionServer {
    const val PORT = 27183
    private var thread: Thread? = null

    @Synchronized
    fun ensure(token: String, ctx: Context?) {
        if (thread?.isAlive == true) return
        thread = Thread({ serve(token, ctx) }, "bikescreen-server").apply { start() }
    }

    private fun serve(token: String, ctx: Context?) {
        try {
            ServerSocket(PORT).use { server ->
                while (true) {
                    val socket = server.accept()
                    // one bike at a time; a new connection waits until the current one ends
                    runCatching { Session(socket, token, shellContext(ctx)).run() }
                        .onFailure { Log.w(TAG, "session ended", it) }
                    runCatching { socket.close() }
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
        (1 shl 8) or   // DESTROY_CONTENT_ON_REMOVAL
        (1 shl 10) or  // TRUSTED
        (1 shl 11) or  // OWN_DISPLAY_GROUP
        (1 shl 12) or  // ALWAYS_UNLOCKED
        (1 shl 13) or  // TOUCH_FEEDBACK_DISABLED
        (1 shl 14)     // OWN_FOCUS

    private var displayId = -1
    private var downTime = 0L
    @Volatile private var autoOff = false // keep the phone's own panel dark while riding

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

        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, 5_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, 30)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, 30f) // caps work (and heat) on fast-changing screens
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

            out.writeByte(0); out.writeInt(width); out.writeInt(height); out.flush()

            Thread({ controls(input) }, "bikescreen-controls").apply { isDaemon = true; start() }
            // Android re-lights the panel on notifications, calls, etc.; quietly switch it back off
            Thread({
                while (!socket.isClosed) {
                    if (autoOff) setMainDisplay(false)
                    runCatching { Thread.sleep(3000) }
                }
            }, "bikescreen-keep-dark").apply { isDaemon = true; start() }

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
                    out.writeByte(1)
                    out.writeInt(info.flags)
                    out.writeLong(info.presentationTimeUs)
                    out.writeInt(info.size)
                    out.write(bytes, 0, info.size)
                    out.flush()
                }
                codec.releaseOutputBuffer(index, false)
            }
        } catch (e: IOException) {
            // bike went away
        } finally {
            autoOff = false
            setMainDisplay(true) // bike gone: give the rider their phone screen back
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
                    "SCREEN" -> {
                        val on = p.getOrNull(1) != "0"
                        autoOff = !on
                        setMainDisplay(on)
                    }
                }
            }
        } catch (e: Exception) {
            runCatching { socket.close() } // stops the video loop too
        }
    }

    /**
     * Turn the phone's real screen off/on without sleeping the device, so the hidden display and
     * your taps keep working (the scrcpy trick): power the panel off at SurfaceFlinger level while
     * PowerManager still thinks the display is on. Hidden API, available to the shell uid.
     */
    private fun setMainDisplay(on: Boolean) {
        runCatching {
            val sc = Class.forName("android.view.SurfaceControl")
            val token = sc.getMethod("getInternalDisplayToken").invoke(null) as? android.os.IBinder ?: return
            val mode = if (on) 2 else 0 // POWER_MODE_NORMAL / POWER_MODE_OFF
            sc.getMethod("setDisplayPowerMode", android.os.IBinder::class.java, Int::class.javaPrimitiveType)
                .invoke(null, token, mode)
        }.onFailure { Log.w(TAG, "setDisplayPowerMode failed", it) }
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
        autoOff = true // riding: the phone's own screen goes dark as soon as an app is on the bike
        setMainDisplay(false)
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

    /** Run a shell command (we ARE the shell uid) and return its output. */
    private fun run(vararg cmd: String): String {
        val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor()
        return out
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
