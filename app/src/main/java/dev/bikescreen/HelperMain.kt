package dev.bikescreen

import android.os.Looper
import android.util.Log
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.system.exitProcess

/*
 * The helper WITHOUT Shizuku. BikeScreen starts this itself over its own adb connection:
 *   CLASSPATH=<BikeScreen apk> app_process /system/bin dev.bikescreen.HelperMain <secret> <versionCode>
 * so it runs as the shell user, like Shizuku's process did, and serves the same ProjectionServer.
 *
 * The app talks to it on 127.0.0.1:[CONTROL_PORT] (loopback only). Every request starts with the
 * secret, so no other app on the phone can drive it:
 *   app -> helper: UTF "<secret> PING"      helper -> app: UTF "ok <versionCode>"
 *                  UTF "<secret> SCREEN 0|1"                UTF "ok"
 *                  UTF "<secret> EXIT"                      UTF "ok", then the helper quits
 *                  UTF "<secret> HEAL [touch]"              UTF "ok"  (see [heal])
 */
object HelperMain {
    const val CONTROL_PORT = 27185 // 27183 = projection, 27184 = Mirror
    private const val TAG = "BikeScreenHelper"

    @JvmStatic
    fun main(args: Array<String>) {
        val secret = args.getOrNull(0)?.takeIf { it.length >= 16 } ?: run {
            System.err.println("usage: HelperMain <secret> <versionCode>"); exitProcess(2)
        }
        val version = args.getOrNull(1) ?: "0"
        Looper.prepareMainLooper() // system context + display APIs expect a main looper

        // an older helper may still be exiting: give it a few seconds to free the port
        var control: ServerSocket? = null
        for (i in 0 until 50) {
            control = runCatching { ServerSocket(CONTROL_PORT, 4, InetAddress.getLoopbackAddress()) }.getOrNull()
            if (control != null) break
            Thread.sleep(100)
        }
        val server = control ?: run { System.err.println("control port busy"); exitProcess(3) }
        // The system context must be made here, on the thread with the main looper; sessions run on
        // their own threads, where ActivityThread.systemMain() fails ("Can't create handler").
        val system = runCatching {
            val at = Class.forName("android.app.ActivityThread")
            val thread = at.getMethod("systemMain").invoke(null)
            at.getMethod("getSystemContext").invoke(thread) as android.content.Context
        }.onFailure { Log.e(TAG, "no system context", it) }.getOrNull()
        ProjectionServer.ensure(secret, system)
        Log.i(TAG, "helper up, version $version")
        println("ok") // the launcher waits for this line

        Thread({
            while (true) {
                val s = runCatching { server.accept() }.getOrNull() ?: break
                runCatching {
                    s.soTimeout = 5000
                    s.use {
                        val p = DataInputStream(it.getInputStream()).readUTF().split(' ')
                        val out = DataOutputStream(it.getOutputStream())
                        if (p.getOrNull(0) != secret) { out.writeUTF("denied"); return@use }
                        when (p.getOrNull(1)) {
                            "PING" -> out.writeUTF("ok $version")
                            "SCREEN" -> { ProjectionServer.dark(p.getOrNull(2) == "0"); out.writeUTF("ok") }
                            "HEAL" -> { heal(p.getOrNull(2) == "touch"); out.writeUTF("ok") }
                            "EXIT" -> {
                                out.writeUTF("ok"); out.flush()
                                if (ProjectionServer.keepDark) ProjectionServer.dark(false) // never leave the panel off
                                exitProcess(0)
                            }
                            else -> out.writeUTF("unknown")
                        }
                        out.flush()
                    }
                }.onFailure { Log.w(TAG, "control request failed", it) }
            }
        }, "bikescreen-control").start()

        Looper.loop()
    }

    private const val PKG = "dev.bikescreen"
    private const val TOUCH = "$PKG/$PKG.TouchService"

    /**
     * Give BikeScreen the switches a rider would otherwise flip by hand (or with a PC), using the
     * shell rights this process has. Safe to repeat. [restartTouch]: Touch control is switched on
     * but not running (Android stops it on every reinstall) - turn it off and on again.
     */
    private fun heal(restartTouch: Boolean) {
        val sh = ProjectionServer::sh
        runCatching { sh(arrayOf("pm", "grant", PKG, "android.permission.WRITE_SECURE_SETTINGS")) }
        runCatching { sh(arrayOf("appops", "set", PKG, "WRITE_SETTINGS", "allow")) }
        runCatching { sh(arrayOf("appops", "set", PKG, "ACCESS_RESTRICTED_SETTINGS", "allow")) }
        // the rest of Setup, so pairing once is the only step: music/Maps/callers, and battery unrestricted
        runCatching { sh(arrayOf("cmd", "notification", "allow_listener", "$PKG/$PKG.PhoneListener")) }
        runCatching { sh(arrayOf("cmd", "deviceidle", "whitelist", "+$PKG")) }
        if (!restartTouch) return
        runCatching {
            val now = sh(arrayOf("settings", "get", "secure", "enabled_accessibility_services")).trim()
            val others = now.split(':').filter { it.isNotBlank() && it != "null" && it != TOUCH }
            if (others.isEmpty()) sh(arrayOf("settings", "delete", "secure", "enabled_accessibility_services"))
            else sh(arrayOf("settings", "put", "secure", "enabled_accessibility_services", others.joinToString(":")))
            Thread.sleep(500)
            sh(arrayOf("settings", "put", "secure", "enabled_accessibility_services", (others + TOUCH).joinToString(":")))
            sh(arrayOf("settings", "put", "secure", "accessibility_enabled", "1"))
            Log.i(TAG, "touch control restarted")
        }.onFailure { Log.w(TAG, "heal touch failed", it) }
    }
}
