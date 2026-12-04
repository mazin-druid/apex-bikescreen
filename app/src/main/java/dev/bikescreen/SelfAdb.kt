package dev.bikescreen

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.sun.security.x509.AlgorithmId
import android.sun.security.x509.CertificateAlgorithmId
import android.sun.security.x509.CertificateExtensions
import android.sun.security.x509.CertificateIssuerName
import android.sun.security.x509.CertificateSerialNumber
import android.sun.security.x509.CertificateSubjectName
import android.sun.security.x509.CertificateValidity
import android.sun.security.x509.CertificateVersion
import android.sun.security.x509.CertificateX509Key
import android.sun.security.x509.KeyIdentifier
import android.sun.security.x509.PrivateKeyUsageExtension
import android.sun.security.x509.SubjectKeyIdentifierExtension
import android.sun.security.x509.X500Name
import android.sun.security.x509.X509CertImpl
import android.sun.security.x509.X509CertInfo
import android.util.Log
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import io.github.muntashirakon.adb.android.AdbMdns
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/*
 * BikeScreen's own adb, so it needs no Shizuku app:
 *  1. once: pair with this phone's Wireless debugging (6-digit code typed into a notification)
 *  2. every start: switch Wireless debugging on (WRITE_SECURE_SETTINGS, granted once from a PC),
 *     connect to this phone's own adbd, and launch [HelperMain] as the shell user.
 * The helper then outlives the adb connection; the app talks to it on loopback ([control]).
 */
object SelfAdb {
    private const val TAG = "BikeScreenAdb"
    private const val PAIRED = "adbPaired"

    fun isPaired(ctx: Context) = prefs(ctx).getBoolean(PAIRED, false)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("bikescreen", Context.MODE_PRIVATE)

    /** One request to the running helper; null when no helper answers. Never call on the main thread. */
    fun control(secret: String, cmd: String): String? = runCatching {
        Socket().use { s ->
            s.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), HelperMain.CONTROL_PORT), 1000)
            s.soTimeout = 5000
            DataOutputStream(s.getOutputStream()).apply { writeUTF("$secret $cmd"); flush() }
            DataInputStream(s.getInputStream()).readUTF()
        }
    }.getOrNull()

    /** Wireless debugging on; it only runs while this phone is on Wi-Fi (the bike's network). */
    private fun wirelessDebugging(ctx: Context): Boolean = runCatching {
        Settings.Global.putInt(ctx.contentResolver, "adb_wifi_enabled", 1)
    }.onFailure { Log.w(TAG, "can't switch Wireless debugging on", it) }.getOrDefault(false)

    /** Port of an adb mDNS service on this phone, or -1. */
    private fun discover(ctx: Context, type: String, timeoutMs: Long): Int {
        val port = AtomicInteger(-1)
        val found = CountDownLatch(1)
        val mdns = AdbMdns(ctx, type) { host, p -> if (host != null) port.set(p); found.countDown() }
        mdns.start()
        try { found.await(timeoutMs, TimeUnit.MILLISECONDS) } finally { mdns.stop() }
        return port.get()
    }

    /**
     * Make sure our helper is running with this app's current code. Returns null when ready,
     * otherwise a short reason for the rider. Blocking: run on a background thread.
     */
    @Synchronized
    fun startHelper(ctx: Context, secret: String): String? {
        // install time, not versionCode: any reinstall/update restarts the helper with the new code
        val version = ctx.packageManager.getPackageInfo(ctx.packageName, 0).lastUpdateTime.toString()
        if (control(secret, "PING") == "ok $version") return null
        if (!isPaired(ctx)) return "Pair once: Setup → Phone screen off"
        wirelessDebugging(ctx)
        val adb = Manager.get(ctx)
        try {
            var port = discover(ctx, AdbMdns.SERVICE_TYPE_TLS_CONNECT, 4000)
            if (port < 0) {
                // After a Wi-Fi drop Android stops Wireless debugging but leaves the switch "on";
                // only flipping it off and on starts it again.
                runCatching { Settings.Global.putInt(ctx.contentResolver, "adb_wifi_enabled", 0) }
                Thread.sleep(700)
                wirelessDebugging(ctx)
                port = discover(ctx, AdbMdns.SERVICE_TYPE_TLS_CONNECT, 8000)
            }
            if (port < 0) {
                // can't replace it right now, but a helper from the previous install still works
                if (control(secret, "PING")?.startsWith("ok ") == true) return null
                return "Wireless debugging isn't on. Is the phone on the bike's Wi-Fi?"
            }
            if (!adb.connect("127.0.0.1", port)) return "This phone refused the connection. Pair again."
            // Stop any older helper first (other version, or one from before an app update). The
            // pattern's [n] keeps pkill from matching this very shell command.
            control(secret, "EXIT") // a clean exit lights the panel if it was off
            shell(adb, "pkill -f 'dev.bikescreen.HelperMai[n]'") // anything left (wrong secret, stuck)
            // wait until the old one has really gone, or the new one finds its ports still taken
            for (i in 0 until 30) { if (control(secret, "PING") == null) break; Thread.sleep(100) }
            val apk = ctx.applicationInfo.sourceDir
            // When this command ends adbd signals its process group, so the command waits 2 s after
            // starting the helper: by then setsid has moved the helper into its own session.
            val log = "/data/local/tmp/bikescreen-helper.log"
            shell(adb, "echo launch \$(date) > $log; CLASSPATH=$apk setsid app_process /system/bin " +
                "dev.bikescreen.HelperMain $secret $version >>$log 2>&1 < /dev/null & sleep 2")
            // Keep this adb connection open until the helper answers: closing it straight away
            // lets adbd kill the new process before it has detached (seen on the CPH2649).
            for (i in 0 until 40) {
                if (control(secret, "PING") == "ok $version") return null
                Thread.sleep(200)
            }
        } catch (e: io.github.muntashirakon.adb.AdbPairingRequiredException) {
            prefs(ctx).edit().putBoolean(PAIRED, false).apply() // pairing was revoked on the phone
            return "Pairing was removed. Pair again: Setup → Phone screen off"
        } catch (e: Exception) {
            Log.w(TAG, "launch failed", e)
            return "Couldn't start: ${e.message}"
        } finally {
            runCatching { adb.disconnect() }
        }
        Log.w(TAG, "helper didn't answer after launch; see /data/local/tmp/bikescreen-helper.log")
        return "Helper didn't start"
    }

    /** Run a command; returns its output. libadb throws "Stream closed." at normal end of output. */
    private fun shell(adb: AbsAdbConnectionManager, cmd: String): String {
        val out = StringBuilder()
        // "shell,raw:" = no pseudo-terminal. With a terminal ("shell:") the helper started in the
        // background is killed when the command's shell exits (tested on the CPH2649).
        val stream = adb.openStream("shell,raw:$cmd")
        val buf = ByteArray(4096)
        while (true) {
            val n = try { stream.read(buf, 0, buf.size) } catch (e: java.io.IOException) { break }
            if (n < 0) break
            out.append(String(buf, 0, n))
        }
        runCatching { stream.close() }
        return out.toString()
    }

    /** Pair with the code shown under Wireless debugging → Pair device with pairing code. */
    fun pair(ctx: Context, code: String): String? {
        runCatching { HiddenApiBypass.addHiddenApiExemptions("L") } // pairing uses the platform's Conscrypt
        wirelessDebugging(ctx)
        val port = discover(ctx, AdbMdns.SERVICE_TYPE_TLS_PAIRING, 10_000)
        if (port < 0) return "Keep the \"Pair with code\" box open while you type the code"
        return pairAt(ctx, port, code.trim())
    }

    private fun pairAt(ctx: Context, port: Int, code: String): String? {
        runCatching { HiddenApiBypass.addHiddenApiExemptions("L") } // pairing uses the platform's Conscrypt
        return runCatching {
            Manager.get(ctx).pair("127.0.0.1", port, code)
            prefs(ctx).edit().putBoolean(PAIRED, true).apply()
            null
        }.getOrElse { Log.w(TAG, "pairing failed", it); "Wrong code, or it expired. Try again." }
    }

    // ---- the pairing notification: the code box has to stay open, so the code is typed here ----

    private const val CHANNEL = "pair"
    private const val NOTE_ID = 7
    const val KEY_CODE = "code"

    @Volatile private var watching = false

    /**
     * Setup's Fix. Linked to the bike: the bike shows a Wireless-debugging QR (a one-time name and
     * password made here); the rider points this phone at it from "Pair device with QR code", and as
     * soon as that pairing service appears Apex pairs with the password. Nothing to type.
     * Not linked: the 6-digit code instead, asked for only once the code box is open.
     * (The pairing service only exists while one of those two boxes is open.)
     */
    fun startPairing(ctx: Context) {
        val app = ctx.applicationContext
        val password = if (MainState.connectedId != null) Link.hex(Link.random16()).take(16) else null
        if (password != null) {
            MainState.publish("Q|apex-${Link.hex(Link.random16()).take(8)}|$password")
            MainWifi.hold(true) // back on your normal Wi-Fi until paired (the Bluetooth link stays)
            askForCode(app, "Tap the words Wireless debugging, then Pair device with QR code, and point this phone at the bike screen. (Apex uses your normal Wi-Fi for this, then rejoins the bike's.)", box = false)
        } else {
            askForCode(app, "Tap the words Wireless debugging, then Pair device with pairing code. Apex asks for the 6 digits as soon as they show.", box = false)
        }
        openWirelessDebugging(ctx)
        if (watching) return
        watching = true
        Thread {
            val end = android.os.SystemClock.elapsedRealtime() + 5 * 60_000
            while (!isPaired(app) && android.os.SystemClock.elapsedRealtime() < end) {
                val port = discover(app, AdbMdns.SERVICE_TYPE_TLS_PAIRING, 10_000)
                if (port > 0) {
                    // QR scanned: pair now. Otherwise (or if the code box was used instead) ask for the code.
                    val err = password?.let { pairAt(app, port, it) }
                    if (password != null && err == null) paired(app)
                    else askForCode(app, if (password == null) "Type the 6-digit code you see on screen."
                        else "If a 6-digit code is on screen, type it here. Otherwise tap Fix in Apex and scan the bike again.")
                    break
                }
                Thread.sleep(1000)
            }
            watching = false
            if (password != null) android.os.Handler(android.os.Looper.getMainLooper()).post { MainWifi.hold(false) }
        }.start()
    }

    /** Pairing worked: the bike's QR goes away and the helper starts (it switches the rest of Setup on). */
    fun paired(app: Context) {
        done(app, "Done. Apex is switching everything else on.")
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            MainState.publish("q")
            MainWifi.hold(false) // back onto the bike Wi-Fi
            ProjectionHost.start(app)
        }
    }

    fun askForCode(ctx: Context, message: String = "Open Wireless debugging → Pair device with pairing code, then type the code here", box: Boolean = true) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Pairing", NotificationManager.IMPORTANCE_HIGH))
        val reply = PendingIntent.getBroadcast(ctx, 0, Intent(ctx, PairReceiver::class.java),
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT) // mutable: it carries the typed code
        val action = android.app.Notification.Action.Builder(null, "Enter code", reply)
            .addRemoteInput(RemoteInput.Builder(KEY_CODE).setLabel("6-digit code").build()).build()
        nm.notify(NOTE_ID, android.app.Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("Pair Apex with this phone")
            .setContentText(message)
            .setStyle(android.app.Notification.BigTextStyle().bigText(message))
            .apply { if (box) addAction(action) }
            .setOnlyAlertOnce(false)
            .build())
    }

    fun done(ctx: Context, message: String) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.notify(NOTE_ID, android.app.Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(message).setTimeoutAfter(8000).build())
    }

    /** Opens Developer options with Wireless debugging highlighted (the page itself can't be linked). */
    fun openWirelessDebugging(ctx: Context) {
        val i = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
            .putExtra(":settings:fragment_args_key", "toggle_adb_wireless")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { ctx.startActivity(i) }
    }

    // ---- this app's adb identity (key + self-signed certificate, made once) ----

    private class Manager private constructor(ctx: Context) : AbsAdbConnectionManager() {
        private val key: PrivateKey
        private val cert: Certificate

        init {
            api = Build.VERSION.SDK_INT
            val keyFile = File(ctx.filesDir, "adb.key")
            val certFile = File(ctx.filesDir, "adb.crt")
            if (keyFile.exists() && certFile.exists()) {
                key = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(keyFile.readBytes()))
                cert = certFile.inputStream().use { CertificateFactory.getInstance("X.509").generateCertificate(it) }
            } else {
                val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048, SecureRandom()) }.generateKeyPair()
                key = pair.private
                val name = X500Name("CN=BikeScreen")
                val from = Date()
                val to = Date(from.time + 3650L * 86_400_000L) // ten years: adbd stores the key, not the date
                val ext = CertificateExtensions().apply {
                    set("SubjectKeyIdentifier", SubjectKeyIdentifierExtension(KeyIdentifier(pair.public).identifier))
                    set("PrivateKeyUsage", PrivateKeyUsageExtension(from, to))
                }
                val info = X509CertInfo().apply {
                    set("version", CertificateVersion(2))
                    set("serialNumber", CertificateSerialNumber(SecureRandom().nextInt() and Int.MAX_VALUE))
                    set("algorithmID", CertificateAlgorithmId(AlgorithmId.get("SHA512withRSA")))
                    set("subject", CertificateSubjectName(name))
                    set("key", CertificateX509Key(pair.public))
                    set("validity", CertificateValidity(from, to))
                    set("issuer", CertificateIssuerName(name))
                    set("extensions", ext)
                }
                cert = X509CertImpl(info).apply { sign(key, "SHA512withRSA") }
                keyFile.writeBytes(key.encoded)
                certFile.writeBytes(cert.encoded) // DER; CertificateFactory reads DER and PEM
            }
        }

        override fun getPrivateKey() = key
        override fun getCertificate() = cert
        override fun getDeviceName() = "BikeScreen"

        companion object {
            @Volatile private var instance: Manager? = null
            fun get(ctx: Context) = instance ?: synchronized(this) {
                instance ?: Manager(ctx.applicationContext).also { instance = it }
            }
        }
    }
}

/** The code typed into the pairing notification arrives here. */
class PairReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val code = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(SelfAdb.KEY_CODE)?.toString()
            ?: return
        val app = ctx.applicationContext
        val pending = goAsync()
        Thread {
            val err = SelfAdb.pair(app, code)
            if (err == null) {
                SelfAdb.paired(app)
            } else {
                SelfAdb.askForCode(app, err)
            }
            pending.finish()
        }.start()
    }
}
