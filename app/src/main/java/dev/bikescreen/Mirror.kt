package dev.bikescreen

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.Activity
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Path
import android.graphics.PointF
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import kotlin.math.hypot
import kotlin.math.ceil
import kotlin.math.min

/*
 * MIRROR MODE — works on every phone, no Developer options:
 *   picture = Android's screen-recording permission (one "Start recording?" tap per ride)
 *   touch   = BikeScreen's Accessibility service (switched on once)
 * Same wire format as the Shizuku helper, so the bike side doesn't care which one runs.
 */

/** Invisible screen that shows Android's "Start recording?" prompt, then hands the answer on. */
class MirrorActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val mpm = getSystemService(MediaProjectionManager::class.java)
        @Suppress("DEPRECATION")
        // Android 14+: whole screen only, so the prompt doesn't default to "Share one app"
        startActivityForResult(
            if (android.os.Build.VERSION.SDK_INT >= 34)
                mpm.createScreenCaptureIntent(android.media.projection.MediaProjectionConfig.createConfigForDefaultDisplay())
            else mpm.createScreenCaptureIntent(), 1)
    }

    @Deprecated("Activity result API needs AndroidX; this is the platform way")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (resultCode == RESULT_OK && data != null) {
            startForegroundService(
                Intent(this, MirrorService::class.java).putExtra("code", resultCode).putExtra("data", data)
            )
        }
        finish()
    }

    companion object {
        /** A notification the rider can tap when the bike asks for an app and mirroring isn't on yet. */
        fun ask(ctx: Context) {
            val tap = PendingIntent.getActivity(
                ctx, 3, Intent(ctx, MirrorActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE
            )
            val n = android.app.Notification.Builder(ctx, "link")
                .setSmallIcon(android.R.drawable.ic_menu_slideshow)
                .setContentTitle("Show your apps on the bike screen")
                .setContentText("Tap, then Share screen")
                .setContentIntent(tap)
                .setAutoCancel(true)
                .build()
            ctx.serviceNotification("") // makes sure the channel exists
            ctx.getSystemService(NotificationManager::class.java).notify(3, n)
        }
    }
}

/** Holds the screen recording and serves it to the bike over the private Wi-Fi. */
@android.annotation.SuppressLint("NewApi") // main phone only, and the main role needs Android 12+ (see showPicker)
class MirrorService : Service() {
    companion object {
        const val PORT = 27184
        @Volatile var running = false
            private set
    }

    private val main = Handler(Looper.getMainLooper())
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null // Android allows only one per recording, so it is reused
    private var server: ServerSocket? = null
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(4, serviceNotification("Showing your apps on the bike screen"), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        val code = intent?.getIntExtra("code", 0) ?: 0
        @Suppress("DEPRECATION")
        val data = intent?.getParcelableExtra<Intent>("data")
        if (projection != null || data == null) return START_NOT_STICKY
        val p = getSystemService(MediaProjectionManager::class.java).getMediaProjection(code, data) ?: run {
            stopSelf(); return START_NOT_STICKY
        }
        p.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() = main.post { stopSelf() }.let { }
        }, main)
        projection = p
        running = true
        if (ProjectionHost.isDark) ProjectionHost.screen(true) // the cover would be what the bike sees
        // a dim screen keeps apps drawing while the phone rides in a pocket or tank bag
        @Suppress("DEPRECATION")
        wake = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.SCREEN_DIM_WAKE_LOCK, "BikeScreen:mirror").apply { acquire(4 * 60 * 60 * 1000L) }
        Thread({ serve() }, "bikescreen-mirror").start()
        main.post { ProjectionHost.advertise() }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = false
        PhoneRotation.restore(this)
        runCatching { server?.close() }
        display?.release()
        projection?.stop()
        wake?.let { if (it.isHeld) it.release() }
        main.post { ProjectionHost.advertise() }
        // mirroring ended while dimmed: swap the dim for the black cover, so the phone stays dark
        if (ProjectionHost.isDark) main.post { ProjectionHost.screen(true); ProjectionHost.screen(false) }
        super.onDestroy()
    }

    private fun serve() {
        try {
            ServerSocket(PORT).use { ss ->
                server = ss
                var last: Pair<Socket, Thread>? = null
                while (running) {
                    val s = ss.accept()
                    // the bike only wants its newest connection: one it gave up on may still be open and
                    // would hold the screen forever, so a new one always takes over
                    last?.let { (old, t) -> runCatching { old.close() }; t.join(3000) }
                    last = s to Thread({ runCatching { session(s) }; runCatching { s.close() } }, "bikescreen-mirror-session").apply { start() }
                }
            }
        } catch (e: IOException) {
            // closed by onDestroy
        }
    }

    private fun session(socket: Socket) {
        socket.tcpNoDelay = true
        val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
        val out = DataOutputStream(BufferedOutputStream(socket.getOutputStream(), 1 shl 16))
        val hello = input.readUTF().split(' ')
        if (hello.size < 5 || hello[0] != "HELLO" || hello[1] != ProjectionHost.secret) return
        val boxW = hello[2].toIntOrNull() ?: return
        val boxH = hello[3].toIntOrNull() ?: return
        val fps = (hello.getOrNull(5)?.toIntOrNull() ?: 60).coerceIn(15, 60) // the bike's battery mode

        // turn the phone to the bike's shape (a mirror can only be as wide as the phone is turned),
        // then fit the phone's screen into the bike's stage, keeping its shape
        val landscape = boxW > boxH
        PhoneRotation.match(this, landscape)
        val wm = getSystemService(WindowManager::class.java)
        // the turn lands a moment later: measure once it has, or the picture gets the old shape
        val turnBy = System.currentTimeMillis() + 2000
        while ((wm.maximumWindowMetrics.bounds.let { it.width() > it.height() }) != landscape &&
            System.currentTimeMillis() < turnBy) Thread.sleep(50)
        val metrics = wm.maximumWindowMetrics
        val bounds = metrics.bounds
        val phoneW = bounds.width()
        val phoneH = bounds.height()
        val scale = min(boxW.toFloat() / phoneW, boxH.toFloat() / phoneH).coerceAtMost(1f)
        val w = (phoneW * scale).toInt().coerceAtLeast(320) and 7.inv()
        val h = (phoneH * scale).toInt().coerceAtLeast(320) and 7.inv()
        val dpi = resources.displayMetrics.densityDpi

        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        codec.configure(MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, 8_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, fps.toFloat())
            setInteger(MediaFormat.KEY_PRIORITY, 0) // realtime, low latency: same as the helper's stream
            setInteger(MediaFormat.KEY_LATENCY, 1)
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000)
            setInteger("vendor.qti-ext-enc-low-latency.enable", 1) // Snapdragon: encode each frame at once (others ignore it)
        }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val surface = codec.createInputSurface()
        codec.start()
        val d = display
        if (d == null) {
            display = projection?.createVirtualDisplay(
                "BikeScreenMirror", w, h, dpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, null
            ) ?: return
        } else {
            d.resize(w, h, dpi)
            d.surface = surface
        }

        try {
            out.writeByte(0); out.writeInt(w); out.writeInt(h)
            // the picture is the screen scaled by [fit] and centred: rounding w and h to the encoder's
            // multiple of 8 leaves a thin black bar at two edges
            val fit = min(w.toFloat() / phoneW, h.toFloat() / phoneH)
            val ox = (w - phoneW * fit) / 2
            val oy = (h - phoneH * fit) / 2
            // the status bar (blanked in recordings on ColorOS) and the camera cutout are black in the
            // picture: tell the bike so it can hide them. Only bikes that ask understand this message.
            if (hello.getOrNull(6) == "crop") {
                val i = metrics.windowInsets.getInsetsIgnoringVisibility(
                    android.view.WindowInsets.Type.statusBars() or android.view.WindowInsets.Type.displayCutout())
                out.writeByte(3)
                out.writeInt(ceil(ox + i.left * fit).toInt()); out.writeInt(ceil(oy + i.top * fit).toInt())
                out.writeInt(ceil(ox + i.right * fit).toInt()); out.writeInt(ceil(oy + i.bottom * fit).toInt())
            }
            out.flush()
            Thread({ controls(input, out, socket, fit, ox, oy) }, "bikescreen-mirror-controls").apply { isDaemon = true; start() }
            val info = MediaCodec.BufferInfo()
            var bytes = ByteArray(0)
            var encodeSum = 0L; var encoded = 0; var noteAt = System.nanoTime() // timing notes (debug)
            while (!socket.isClosed && running) {
                val i = codec.dequeueOutputBuffer(info, 200_000)
                if (i < 0) continue
                val buf = codec.getOutputBuffer(i)
                if (buf != null && info.size > 0) {
                    if (bytes.size < info.size) bytes = ByteArray(info.size)
                    buf.position(info.offset)
                    buf.get(bytes, 0, info.size)
                    synchronized(out) { // the controls thread answers pings on the same stream
                        out.writeByte(1); out.writeInt(info.flags); out.writeLong(info.presentationTimeUs)
                        out.writeInt(info.size); out.write(bytes, 0, info.size); out.flush()
                    }
                    if (BuildConfig.DEBUG && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        val now = System.nanoTime()
                        encodeSum += now / 1000 - info.presentationTimeUs; encoded++ // captured -> encoded and sent
                        if (now - noteAt > 2_000_000_000L) {
                            lagLog("phone: ${encoded * 1_000_000_000L / (now - noteAt)} fps sent, ${w}x$h, capture to sent ${encodeSum / encoded / 1000} ms")
                            encodeSum = 0; encoded = 0; noteAt = now
                        }
                    }
                }
                codec.releaseOutputBuffer(i, false)
            }
        } catch (e: IOException) {
            // bike went away
        } finally {
            display?.surface = null
            runCatching { codec.stop() }
            codec.release()
            surface.release()
        }
    }

    /**
     * Touch control opens apps from the background; without it, try ourselves (Android allows it while
     * "Display over other apps" is on, and some phones allow it while recording the screen).
     */
    private fun open(pkg: String) {
        TouchService.instance?.let { return it.open(pkg) }
        val launch = packageManager.getLaunchIntentForPackage(pkg) ?: return
        runCatching { startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { android.util.Log.w("BikeScreen", "can't open $pkg without Touch control: $it") }
    }

    /** Bike commands, mapped from video pixels to real screen pixels. */
    private fun controls(input: DataInputStream, out: DataOutputStream, socket: Socket, fit: Float, ox: Float, oy: Float) {
        try {
            while (true) {
                val p = input.readUTF().split(' ')
                val touch = TouchService.instance
                when (p[0]) {
                    "OPEN" -> p.getOrNull(1)?.let { pkg -> main.post { open(pkg) } }
                    "KEY" -> if (p.getOrNull(1) == "4") main.post { touch?.back() }
                    "PING" -> p.getOrNull(1)?.toLongOrNull()?.let { t -> synchronized(out) { out.writeByte(4); out.writeLong(t); out.flush() } }
                    "TOUCH" -> if (p.size >= 4) {
                        val x = (p[2].toFloat() - ox) / fit
                        val y = (p[3].toFloat() - oy) / fit
                        val action = p[1].toInt()
                        main.post { touch?.touch(action, x, y) }
                    }
                }
            }
        } catch (e: Exception) {
            runCatching { socket.close() }
        }
    }
}

/**
 * Simple casting mirrors the phone's own screen, so the phone turns to match the bike: a landscape
 * bike gets landscape Maps. Uses "Modify system settings" (granted for Dark while riding). The rider's
 * own rotation setting is kept in prefs and put back when casting ends, even after a crash.
 */
object PhoneRotation {
    private const val KEY = "rotationBefore" // "auto,user" from before casting turned the phone

    fun match(ctx: Context, landscape: Boolean) {
        if (!android.provider.Settings.System.canWrite(ctx)) return
        val cr = ctx.contentResolver
        val prefs = ctx.getSharedPreferences("bikescreen", Context.MODE_PRIVATE)
        if (prefs.getString(KEY, null) == null) prefs.edit().putString(KEY,
            "${android.provider.Settings.System.getInt(cr, android.provider.Settings.System.ACCELEROMETER_ROTATION, 1)}," +
                "${android.provider.Settings.System.getInt(cr, android.provider.Settings.System.USER_ROTATION, 0)}").commit()
        val want = if (landscape) android.view.Surface.ROTATION_90 else android.view.Surface.ROTATION_0
        runCatching {
            android.provider.Settings.System.putInt(cr, android.provider.Settings.System.ACCELEROMETER_ROTATION, 0)
            android.provider.Settings.System.putInt(cr, android.provider.Settings.System.USER_ROTATION, want)
        }
        // wait (up to 1.5 s) for the turn, so the stream's size is measured after it
        val d = ctx.getSystemService(DisplayManager::class.java).getDisplay(android.view.Display.DEFAULT_DISPLAY)
        for (i in 0 until 15) { if (d?.rotation == want) break; Thread.sleep(100) }
    }

    fun restore(ctx: Context) {
        val prefs = ctx.getSharedPreferences("bikescreen", Context.MODE_PRIVATE)
        val before = prefs.getString(KEY, null)?.split(',')?.mapNotNull { it.toIntOrNull() }?.takeIf { it.size == 2 } ?: return
        if (android.provider.Settings.System.canWrite(ctx)) runCatching {
            val cr = ctx.contentResolver
            android.provider.Settings.System.putInt(cr, android.provider.Settings.System.USER_ROTATION, before[1])
            android.provider.Settings.System.putInt(cr, android.provider.Settings.System.ACCELEROMETER_ROTATION, before[0])
        }
        prefs.edit().remove(KEY).apply()
    }
}

/**
 * Touch, Back and opening apps on the main phone, driven from the bike screen.
 * Android only lets an Accessibility service do this; it reads nothing on screen.
 */
class TouchService : AccessibilityService() {
    companion object {
        @Volatile var instance: TouchService? = null
            private set
    }

    private val points = ArrayList<PointF>()
    private var downAt = 0L

    override fun onServiceConnected() {
        android.util.Log.i("BikeScreen", "touch control connected ${hashCode()}")
        instance = this; MainState.changed()
    }
    override fun onUnbind(intent: android.content.Intent?): Boolean {
        android.util.Log.i("BikeScreen", "touch control unbound ${hashCode()}")
        return super.onUnbind(intent)
    }
    // a restart (Setup's helper switches it off and on) connects the new copy before the old one is gone
    override fun onDestroy() {
        android.util.Log.i("BikeScreen", "touch control destroyed ${hashCode()}")
        if (instance === this) instance = null
        super.onDestroy()
    }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    private var wokeOnThisHold = false

    /**
     * Riding-dark exit: hold a volume button for 3 s. We see the button before Android routes it
     * to whichever display has focus (often the hidden one), so this works with the panel off.
     * Short presses pass through untouched and change the volume as usual.
     */
    override fun onKeyEvent(event: android.view.KeyEvent): Boolean {
        val k = event.keyCode
        if (k != android.view.KeyEvent.KEYCODE_VOLUME_DOWN && k != android.view.KeyEvent.KEYCODE_VOLUME_UP) return false
        if (event.action == android.view.KeyEvent.ACTION_UP) {
            val swallow = wokeOnThisHold
            wokeOnThisHold = false
            return swallow
        }
        if (!ProjectionHost.isDark) return false
        if (event.eventTime - event.downTime >= 3_000) {
            if (!wokeOnThisHold) {
                wokeOnThisHold = true
                ProjectionHost.screen(true) // phone back, riding-dark off, bike told
            }
            return true
        }
        return event.repeatCount > 0 // swallow held repeats so the volume doesn't run to zero
    }

    fun back() = performGlobalAction(GLOBAL_ACTION_BACK)

    fun open(pkg: String) {
        val launch = packageManager.getLaunchIntentForPackage(pkg) ?: return
        startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    // the finger as it moves: each piece continues the last, so Maps pans while you drag, not after
    private var live: GestureDescription.StrokeDescription? = null
    private var liveFailed = false
    private var last = PointF()
    private var lastAt = 0L

    /** Follows a finger live (tap, hold, swipe, drag); if this phone refuses the live pieces, replays it on lift. */
    fun touch(action: Int, x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        when (action) {
            0 -> {
                points.clear(); points += PointF(x, y); downAt = now
                liveFailed = false; last = PointF(x, y); lastAt = now
                live = send(GestureDescription.StrokeDescription(Path().apply { moveTo(x, y) }, 0, 1, true))
            }
            2 -> points.lastOrNull()?.let {
                if (hypot(x - it.x, y - it.y) > 6f) {
                    points += PointF(x, y)
                    if (now - lastAt >= 16) step(x, y, now, more = true) // ~60 pieces a second is plenty
                }
            }
            1 -> if (points.isNotEmpty()) {
                points += PointF(x, y)
                if (live != null && !liveFailed) step(x, y, now, more = false) else replay()
                live = null
            }
            else -> { points.clear(); if (live != null && !liveFailed) step(last.x, last.y, now, more = false); live = null }
        }
    }

    /** The next piece, from where the finger was to where it is now, at the finger's own speed. */
    private fun step(x: Float, y: Float, now: Long, more: Boolean) {
        val prev = live ?: return
        val moved = x != last.x || y != last.y
        val path = Path().apply { moveTo(last.x, last.y); if (moved) lineTo(x, y) }
        // a still finger lifts at once (the hold already happened for real); a moving one keeps its pace
        val duration = if (moved) (now - lastAt).coerceIn(1L, 40L) else 1L
        live = send(prev.continueStroke(path, 0, duration, more))
        last = PointF(x, y); lastAt = now
    }

    private fun send(stroke: GestureDescription.StrokeDescription): GestureDescription.StrokeDescription {
        val ok = dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), object : GestureResultCallback() {
            // a piece is cancelled when the next one takes over: only the newest failing counts
            override fun onCancelled(g: GestureDescription?) { if (stroke === live) liveFailed = true }
        }, null)
        if (!ok) liveFailed = true
        return stroke
    }

    private fun replay() {
        val duration = (SystemClock.uptimeMillis() - downAt).coerceIn(1L, 5000L)
        val path = Path().apply {
            moveTo(points[0].x, points[0].y)
            val moved = points.any { hypot(it.x - points[0].x, it.y - points[0].y) > 12f }
            if (moved) points.drop(1).forEach { lineTo(it.x, it.y) }
        }
        points.clear()
        dispatchGesture(
            GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, duration)).build(),
            null, null
        )
    }
}
