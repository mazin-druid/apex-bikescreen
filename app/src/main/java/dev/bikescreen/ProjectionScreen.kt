package dev.bikescreen

import android.content.Context
import android.media.MediaCodec
import android.media.MediaFormat
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors

/** Where the main phone's helper can be reached (from the W message). */
data class ProjectionInfo(val hosts: List<String>, val port: Int, val secret: String)

/**
 * BIKE phone: a SurfaceView that shows the main phone's hidden display and sends touches back.
 * The hidden display is created at exactly this view's pixel size, so touches map 1:1.
 */
class ProjectionScreen(context: Context, private val onChange: () -> Unit) {
    val view = SurfaceView(context)

    /** Human-readable state for the stage when there is no picture yet. */
    var note = "Connecting to your phone…"
        private set
    var streaming = false
        private set

    private val dpi = context.resources.displayMetrics.densityDpi
    private var size: Pair<Int, Int>? = null
    private var session: Session? = null
    private var pendingApp: String? = null

    init {
        view.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {}

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                if (size != width to height) {
                    stop()
                    size = width to height
                }
                connectIfReady()
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                stop()
                size = null
            }
        })
        view.setOnTouchListener { _, e -> touch(e); true }
    }

    /** Open a main-phone app on the hidden display (connects first if needed). */
    fun open(pkg: String) {
        val s = session
        if (s != null && streaming) s.send("OPEN $pkg") else {
            pendingApp = pkg
            connectIfReady()
        }
    }

    fun back() = session?.send("KEY 4")

    fun stop() {
        session?.close()
        session = null
        streaming = false
    }

    private fun connectIfReady() {
        if (session != null) return
        val info = BikeState.projection ?: return say("Projection isn't running on your phone. On the main phone: BikeScreen → Setup → Projection.")
        val (w, h) = size ?: return
        val first = pendingApp
        pendingApp = null
        session = Session(info, w, h, view.holder.surface, first).also { it.start() }
        say("Connecting to your phone…")
    }

    private fun say(text: String) {
        note = text
        onChange()
    }

    private fun touch(e: MotionEvent) {
        val action = when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_CANCEL -> e.actionMasked
            else -> return // single finger for now
        }
        session?.send("TOUCH $action ${e.x} ${e.y}")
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
            writer.execute {
                runCatching { out?.apply { writeUTF(cmd); flush() } }
            }
        }

        fun close() {
            runCatching { socket?.close() }
            writer.shutdown()
        }

        override fun run() {
            val s = info.hosts.firstNotNullOfOrNull { host ->
                runCatching { Socket().apply { connect(InetSocketAddress(host, info.port), 3000); tcpNoDelay = true } }.getOrNull()
            }
            if (s == null) {
                return post(false, "Can't reach your phone over the bike Wi-Fi yet. Keep both phones close; the first time, tap Connect on your phone's prompt.")
            }
            socket = s
            var codec: MediaCodec? = null
            try {
                val o = DataOutputStream(BufferedOutputStream(s.getOutputStream()))
                o.writeUTF("HELLO ${info.secret} $width $height $dpi")
                o.flush()
                out = o
                firstApp?.let { send("OPEN $it") }

                val input = DataInputStream(BufferedInputStream(s.getInputStream(), 1 shl 16))
                val info = MediaCodec.BufferInfo()
                var buffer = ByteArray(0)
                while (true) {
                    when (input.readByte().toInt()) {
                        0 -> {
                            val vw = input.readInt()
                            val vh = input.readInt()
                            codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).apply {
                                configure(MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, vw, vh), surface, null, 0)
                                start()
                            }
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
                            while (true) { // show every decoded frame straight away
                                val done = c.dequeueOutputBuffer(info, 0)
                                if (done >= 0) c.releaseOutputBuffer(done, true) else break
                            }
                        }
                        else -> break
                    }
                }
            } catch (e: Exception) {
                // connection closed or decoder error; handled below
            } finally {
                runCatching { codec?.stop() }
                runCatching { codec?.release() }
                runCatching { s.close() }
                post(false, "Lost the picture from your phone. Tap the app again to reconnect.")
            }
        }

        private fun post(live: Boolean, text: String) {
            view.post {
                if (session !== this) return@post // an old session finishing late
                streaming = live
                if (!live) session = null
                say(text)
            }
        }
    }
}
