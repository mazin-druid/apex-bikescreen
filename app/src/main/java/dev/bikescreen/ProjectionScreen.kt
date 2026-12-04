package dev.bikescreen

import android.content.Context
import android.media.MediaCodec
import android.media.MediaFormat
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.widget.FrameLayout
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors
import kotlin.math.min

/** Where the main phone's video can be reached (from the W message). */
data class ProjectionInfo(val hosts: List<String>, val port: Int, val secret: String)

/**
 * BIKE phone: shows the main phone's apps and sends touches back.
 * Works with both routes on the main phone: the Shizuku helper (picture made at exactly this size)
 * and mirror mode (the phone's own screen, kept in its shape and centred).
 */
class ProjectionScreen(context: Context, private val onChange: () -> Unit) {
    /** Called when the app on the phone closed (e.g. Back past its first screen). */
    var onAppClosed: (() -> Unit)? = null
    private val surfaceView = SurfaceView(context)

    /** Container the dock places on the stage. */
    val view = FrameLayout(context).apply {
        addView(surfaceView, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
    }

    var note = "Connecting to your phone…"
        private set
    var streaming = false
        private set

    private val baseDpi = context.resources.displayMetrics.densityDpi
    private val dpi get() = (baseDpi * scale).toInt()
    /** Draw the phone's app smaller than the bike's own density (1 = same size). A change reconnects. */
    var scale = 1f
        set(v) { if (field != v) { field = v; stop(); view.removeCallbacks(settled); view.postDelayed(settled, 350) } }
    private var box: Pair<Int, Int>? = null   // stage size we ask the phone for
    private var video: Pair<Int, Int>? = null // size the phone actually sends
    private var surfaceReady = false
    private var session: Session? = null
    private var wantPkg: String? = null // the app the rider wants projected; survives drops so we can reconnect

    /** Keeps trying to (re)connect every 2 s while an app is meant to be showing. */
    private val retry = object : Runnable {
        override fun run() {
            if (wantPkg == null) return
            if (session == null) connectIfReady()
            view.postDelayed(this, 2000)
        }
    }

    private val settled = Runnable { connectIfReady() }

    init {
        surfaceView.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                surfaceReady = true
                connectIfReady()
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                surfaceReady = false
                stop()
            }
        })
        // a new stage size (rotation, the split bar) means a new picture size; while the bar is being
        // dragged the size changes every frame, so reconnect once it has settled
        view.addOnLayoutChangeListener { _, l, t, r, b, _, _, _, _ ->
            val size = (r - l) to (b - t)
            if (size.first > 0 && size.second > 0 && size != box) {
                stop()
                box = size
                surfaceView.layoutParams = FrameLayout.LayoutParams(-1, -1, Gravity.CENTER)
                view.removeCallbacks(settled)
                view.postDelayed(settled, 350)
            }
        }
        surfaceView.setOnTouchListener { _, e -> touch(e); true }
    }

    private var unreachable = 0

    /**
     * Is [host] on this bike phone's own Wi-Fi Direct network? Compared with the group's real address
     * (same /24) rather than assuming Android's usual 192.168.49.x, which not every brand uses.
     */
    private fun onMyWifiDirect(host: String): Boolean = runCatching {
        val prefix = host.substringBeforeLast('.') + "."
        java.net.NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && it.name.startsWith("p2p") } // p2p0, p2p-wlan0-0 (Samsung), …
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<java.net.Inet4Address>()
            .any { it.hostAddress?.startsWith(prefix) == true }
    }.getOrDefault(false)
    private var lastRestart = 0L

    fun open(pkg: String) {
        wantPkg = pkg
        val s = session
        if (s != null && streaming) s.send("OPEN $pkg") else connectIfReady()
        view.removeCallbacks(retry)
        view.post(retry) // start the keep-trying loop
    }

    fun back() = session?.send("KEY 4")

    /** Turn the main phone's screen off (true) or on (false) — Shizuku mode only. */
    fun mainScreenOff(off: Boolean) = session?.send("SCREEN " + if (off) "0" else "1")

    /** Rider went back to the dashboard: stop projecting and stop reconnecting. */
    fun leave() {
        wantPkg = null
        view.removeCallbacks(retry)
        stop()
    }

    /** Tear down the current connection but keep wanting the app (so retry reconnects). */
    fun stop() {
        session?.close()
        session = null
        streaming = false
        video = null
    }

    private fun connectIfReady() {
        if (session != null || !surfaceReady || wantPkg == null) return
        val info = BikeState.projection ?: run {
            say("Waiting for your phone to share its apps…")
            return
        }
        val (w, h) = box ?: return
        session = Session(info, w, h, surfaceView.holder.surface, wantPkg).also { it.start() }
        say("Connecting to your phone…")
    }

    private fun say(text: String) {
        note = text
        onChange()
    }

    /** Keep the phone's shape: centre the picture inside the stage. */
    private fun fit(vw: Int, vh: Int) {
        video = vw to vh
        val (bw, bh) = box ?: return
        val scale = min(bw.toFloat() / vw, bh.toFloat() / vh)
        surfaceView.layoutParams = FrameLayout.LayoutParams((vw * scale).toInt(), (vh * scale).toInt(), Gravity.CENTER)
    }

    private fun touch(e: MotionEvent) {
        val (vw, vh) = video ?: return
        val action = when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_CANCEL -> e.actionMasked
            else -> return // one finger for now
        }
        // view pixels -> picture pixels; the phone maps those to its own screen
        val x = e.x * vw / surfaceView.width.coerceAtLeast(1)
        val y = e.y * vh / surfaceView.height.coerceAtLeast(1)
        session?.send("TOUCH $action $x $y")
    }

    /** One TCP connection: video in, commands out. */
    private inner class Session(
        private val info: ProjectionInfo,
        private val width: Int,
        private val height: Int,
        private val surface: Surface,
        private val firstApp: String?,
    ) : Thread("projection") {
        @Volatile private var socket: Socket? = null
        @Volatile private var out: DataOutputStream? = null
        private val writer = Executors.newSingleThreadExecutor()

        fun send(cmd: String) {
            if (writer.isShutdown) return
            writer.execute { runCatching { out?.apply { writeUTF(cmd); flush() } } }
        }

        fun close() {
            runCatching { socket?.close() }
            writer.shutdown()
        }

        override fun run() {
            val s = info.hosts.firstNotNullOfOrNull { host ->
                runCatching { Socket().apply { connect(InetSocketAddress(host, info.port), 3000); tcpNoDelay = true } }
                    .onFailure { android.util.Log.w("BikeScreen", "video link to $host:${info.port} failed: $it") }.getOrNull()
            } ?: run {
                // three misses in a row with the phones linked: the bike's Wi-Fi group goes stale on some
                // phones (shell traffic passes, app sockets don't); restarting the group fixes it
                // only when the address really is on our network (else the main phone sent a wrong one and a
                // restart can't help), and at most once a minute (restarting knocks the phone off for a moment)
                val onOurNet = info.hosts.any { onMyWifiDirect(it) }
                val now = android.os.SystemClock.elapsedRealtime()
                if (++unreachable >= 3 && onOurNet && now - lastRestart > 60_000) {
                    unreachable = 0; lastRestart = now
                    surfaceView.post { BikeState.restartWifi?.invoke() }
                }
                return post(false, "Can't reach your phone over the bike Wi-Fi yet. Reconnecting… keep both phones close.")
            }
            unreachable = 0
            socket = s
            var codec: MediaCodec? = null
            try {
                val o = DataOutputStream(BufferedOutputStream(s.getOutputStream()))
                o.writeUTF("HELLO ${info.secret} $width $height $dpi ${PowerMode.streamFps}") // fps: battery mode
                o.flush()
                out = o
                firstApp?.let { send("OPEN $it") }

                val input = DataInputStream(BufferedInputStream(s.getInputStream(), 1 shl 16))
                val done = MediaCodec.BufferInfo()
                var buffer = ByteArray(0)
                while (true) {
                    when (input.readByte().toInt()) {
                        0 -> {
                            val vw = input.readInt()
                            val vh = input.readInt()
                            codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).apply {
                                configure(MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, vw, vh).apply {
                                    setInteger(MediaFormat.KEY_LOW_LATENCY, 1) // show each frame as soon as it's decoded
                                    setInteger(MediaFormat.KEY_PRIORITY, 0)    // realtime
                                }, surface, null, 0)
                                start()
                            }
                            surfaceView.post { if (session === this) fit(vw, vh) }
                            post(true, "")
                        }
                        1 -> {
                            val flags = input.readInt()
                            val pts = input.readLong()
                            val size = input.readInt()
                            if (buffer.size < size) buffer = ByteArray(size)
                            input.readFully(buffer, 0, size)
                            val c = codec ?: continue
                            val slot = c.dequeueInputBuffer(100_000)
                            if (slot >= 0) {
                                c.getInputBuffer(slot)?.apply { clear(); put(buffer, 0, size) }
                                c.queueInputBuffer(slot, 0, size, pts, flags)
                            }
                            while (true) { // show each decoded frame straight away
                                val ready = c.dequeueOutputBuffer(done, 0)
                                if (ready >= 0) c.releaseOutputBuffer(ready, true) else break
                            }
                        }
                        2 -> surfaceView.post { if (session === this) onAppClosed?.invoke() } // nothing left on the phone side
                        else -> break
                    }
                }
            } catch (e: Exception) {
                // connection closed or decoder error
            } finally {
                runCatching { codec?.stop() }
                runCatching { codec?.release() }
                runCatching { s.close() }
                post(false, "Reconnecting to your phone…")
            }
        }

        private fun post(live: Boolean, text: String) {
            surfaceView.post {
                if (session !== this) return@post // an old session finishing late
                streaming = live
                if (!live) session = null
                say(text)
            }
        }
    }
}
