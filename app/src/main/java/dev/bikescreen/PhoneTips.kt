package dev.bikescreen

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings

/**
 * What each phone brand needs so BikeScreen keeps running in the background and the bike phone can
 * host its Wi-Fi. Most brands kill background apps unless told not to; stock-like Android needs nothing.
 */
object PhoneTips {
    class Guide(val brands: String, val system: String, val makers: Set<String>, val steps: List<String>, val bikeSteps: List<String>)

    private const val LOCATION = "Turn on Location and Wi-Fi (no network needed): the bike Wi-Fi won't start without them"

    val guides = listOf(
        Guide("OnePlus, Oppo, Realme", "ColorOS / OxygenOS / realme UI", setOf("oneplus", "oppo", "realme"), listOf(
            "App info → Battery → Allow background activity on, and Optimise off",
            "App info → Allow auto-launch (Auto startup) on",
            "Recents: long-press BikeScreen's card → Lock",
        ), listOf(LOCATION, "On the charger: Games → Game Assistant → Bypass charging (on models that have it), or Battery → Smart charging limit 80%")),
        Guide("Samsung", "One UI", setOf("samsung"), listOf(
            "App info → Battery → Unrestricted",
            "Settings → Battery → Background usage limits → Never sleeping apps → add BikeScreen",
            "Turn off Put unused apps to sleep",
        ), listOf(LOCATION, "On the charger: Game Booster → Pause USB power delivery (runs from the charger), or Battery → Protect battery (85%)")),
        Guide("Xiaomi, Redmi, Poco", "HyperOS / MIUI", setOf("xiaomi", "redmi", "poco"), listOf(
            "App info → Battery saver → No restrictions",
            "App info → Autostart on",
            "App info → Other permissions → Start in background, and Display pop-up windows while running in background → Allow",
            "Recents: pull BikeScreen's card down → Lock",
        ), listOf(LOCATION, "On the charger: Game Turbo → Bypass charging (newer models); rooted phones get it automatically")),
        Guide("Vivo, iQOO", "Funtouch OS / OriginOS", setOf("vivo", "iqoo"), listOf(
            "Settings → Battery → Background power consumption management → BikeScreen → Allow",
            "i Manager → App manager → Autostart manager → BikeScreen on",
            "Recents: pull BikeScreen's card down → Lock",
        ), listOf(LOCATION)),
        Guide("Huawei, Honor", "EMUI / MagicOS", setOf("huawei", "honor"), listOf(
            "Settings → Battery → App launch → BikeScreen → Manage manually: Auto-launch, Secondary launch and Run in background all on",
            "Recents: pull BikeScreen's card down → Lock",
        ), listOf(LOCATION)),
        Guide("Tecno, Infinix, Itel", "HiOS / XOS", setOf("tecno", "infinix", "itel", "transsion"), listOf(
            "Phone Master → App management → Auto-start → BikeScreen on",
            "App info → Battery → Don't restrict / No restrictions",
            "Recents: lock BikeScreen's card",
        ), listOf(LOCATION)),
        Guide("Asus", "ZenUI / ROG UI", setOf("asus"), listOf(
            "App info → Battery → Unrestricted",
            "Mobile Manager → Auto-start manager → BikeScreen allowed",
        ), listOf(LOCATION, "On the charger: Armoury Crate / Game Genie → Bypass charging, or Battery → Charging limit 80%")),
        Guide("Motorola, Lenovo", "My UX", setOf("motorola", "lenovo"), listOf(
            "App info → Battery → Unrestricted",
        ), listOf(LOCATION)),
        Guide("Sony", "Xperia", setOf("sony"), listOf(
            "App info → Battery → Unrestricted",
            "Settings → Battery → turn off STAMINA mode while riding",
        ), listOf(LOCATION, "On the charger: Game Enhancer → HS power control (runs from the charger)")),
        Guide("Nothing, Google Pixel, Nokia, others", "Android", emptySet(), listOf(
            "App info → Battery → Unrestricted (BikeScreen asks for this itself)",
        ), listOf("On the charger: Battery → Charging optimisation / limit to 80% (Pixel, Nothing). Rooted phones get full bypass automatically")),
    )

    /** The guide for this phone (falls back to plain Android). */
    val mine: Guide get() {
        val maker = (Build.MANUFACTURER + " " + Build.BRAND).lowercase()
        return guides.firstOrNull { g -> g.makers.any { it in maker } } ?: guides.last()
    }

    /** This phone's steps; [bike] adds what the bike phone needs to host its Wi-Fi. */
    fun steps(bike: Boolean): List<String> = mine.steps + if (bike) mine.bikeSteps else emptyList()

    /** BikeScreen's App info page: every brand's battery and auto-start switches start from here. */
    fun openAppInfo(ctx: Context) = runCatching {
        ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
