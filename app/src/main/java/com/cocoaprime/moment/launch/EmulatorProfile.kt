package com.cocoaprime.moment.launch

import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import com.cocoaprime.moment.catalog.GamePlatform
import com.cocoaprime.moment.catalog.GamePlatform.*
import com.cocoaprime.moment.catalog.LocalGame

/** Explicit external components only. No file extension or user-supplied package selects an app. */
enum class EmulatorProfile(
    private val platform: GamePlatform?,
    val label: String,
    val packageName: String,
    private val activity: String,
    private val signer: String? = null,
) {
    CEMU(WIIU, "Cemu", "info.cemu.cemu", "info.cemu.cemu.emulation.EmulationActivity"),
    CIDEMU(WIIU, "Cidemu", "dev.cidix.cidemu", "info.cemu.cemu.emulation.EmulationActivity"),
    RETROARCH(null, "RetroArch", "com.retroarch", "com.retroarch.browser.retroactivity.RetroActivityFuture"),
    DOLPHIN(GamePlatform.GAMECUBE, "Dolphin", DolphinLaunchIntent.PACKAGE, DolphinLaunchIntent.ACTIVITY),
    WATERMELON_DS(GamePlatform.DS, "WatermelonDS", "me.magnum.melondualds",
        "me.magnum.melonds.ui.emulator.EmulatorActivity"),
    WATERMELON_PLAY(DS, "WatermelonDS (Play)", "me.magnum.melondualds.playstore",
        "me.magnum.melonds.ui.emulator.EmulatorActivity"),
    EDEN(SWITCH, "Eden", "dev.eden.eden_emulator", "org.yuzu.yuzu_emu.activities.EmulationActivity",
        "7fca26483b2d1b3dc3e6d9bb836e2fee18f09dc644353befd2fce8606bd2a40a"),
    ARMSX2(PS2, "ARMSX2", "com.armsx2", "com.armsx2.BootSplashActivity",
        "df91c9ce39d3f53c9bab5f2c1e0820e761800c93f1805305b87e87486d244d5a"),
    AZAHAR(THREE_DS, "Azahar", "org.azahar_emu.azahar", "org.citra.citra_emu.activities.EmulationActivity"),
    PPSSPP(PSP, "PPSSPP", "org.ppsspp.ppsspp", "org.ppsspp.ppsspp.PpssppActivity"),
    PPSSPP_GOLD(PSP, "PPSSPP Gold", "org.ppsspp.ppssppgold", "org.ppsspp.ppsspp.PpssppActivity");

    val component get() = ComponentName(packageName, activity)

    fun availabilityError(manager: PackageManager): String? {
        val installed = try {
            manager.getActivityInfo(component, 0)
        } catch (_: PackageManager.NameNotFoundException) {
            null
        } catch (_: SecurityException) {
            null
        }
        if (installed?.exported == true && installed.enabled && installed.applicationInfo.enabled) {
            if (signer != null) {
                val digest = signer.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
                val trusted = try {
                    manager.hasSigningCertificate(packageName, digest, PackageManager.CERT_INPUT_SHA256)
                } catch (_: SecurityException) {
                    false
                }
                if (!trusted) return "Cannot verify $label’s signer. Install the official build before sharing a game."
            }
            return null
        }
        return when (this) {
            CEMU, CIDEMU -> "Install or enable $label and complete Wii U setup first. Choose your build in Emulator settings."
            EDEN -> "Eden standard is unavailable. Install only after review and complete Eden setup."
            ARMSX2 -> "Install or enable ARMSX2 and configure your PS2 BIOS first."
            AZAHAR -> "Azahar is unavailable. Install or enable Azahar and complete setup first."
            PPSSPP, PPSSPP_GOLD -> "$label is unavailable. Install or enable it, or choose another PSP build in Emulator settings."
            RETROARCH -> "RetroArch is unavailable. Install or enable the ARM64 com.retroarch build and the selected core."
            DOLPHIN -> "Official Dolphin is unavailable. Install or enable it, then try Play again."
            WATERMELON_PLAY -> "$label is unavailable. Install or enable the Play Store build, then scan the game there."
            WATERMELON_DS -> "WatermelonDS is unavailable. Install or enable the GitHub build and scan your DS games there."
        }
    }

    /** Construct a fresh, explicit read-only request. Never forward a picker's intent. */
    fun request(
        context: Context, game: LocalGame, route: Route = Route.recommended(game.platform),
        companions: List<android.net.Uri> = emptyList(),
    ): Intent {
        require((this == RETROARCH || game.platform == platform) && game.platform.supports(game.name))
        require(game.uri.scheme == "content" && !game.uri.authority.isNullOrBlank())
        return when (this) {
            RETROARCH -> {
                val info = context.packageManager.getActivityInfo(component, 0)
                RetroLaunch.request(game, route, info.applicationInfo.dataDir, companions)
            }
            DOLPHIN -> DolphinLaunchIntent.create(context, game)
            WATERMELON_DS, WATERMELON_PLAY, PPSSPP, PPSSPP_GOLD, AZAHAR, ARMSX2, EDEN, CEMU, CIDEMU -> Intent(
                if (platform == DS) "$packageName.LAUNCH_ROM" else Intent.ACTION_VIEW
            ).apply {
                component = this@EmulatorProfile.component
                data = game.uri
                clipData = ClipData.newRawUri(game.name, game.uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
    }

    companion object {
        fun forPlatform(platform: GamePlatform) = requireNotNull(Route.recommended(platform).adapter)
    }
}

/** Stable, allow-listed choices. A recommendation alone never enables a launch. */
enum class Route(
    val label: String, val systems: Set<GamePlatform>, val adapter: EmulatorProfile? = null,
    val core: String? = null,
) {
    DOLPHIN("Dolphin", setOf(GAMECUBE), EmulatorProfile.DOLPHIN),
    WATERMELON("WatermelonDS", setOf(DS), EmulatorProfile.WATERMELON_DS),
    WATERMELON_PLAY("WatermelonDS (Play)", setOf(DS), EmulatorProfile.WATERMELON_PLAY),
    AZAHAR("Azahar", setOf(THREE_DS), EmulatorProfile.AZAHAR),
    PPSSPP("PPSSPP", setOf(PSP), EmulatorProfile.PPSSPP),
    PPSSPP_GOLD("PPSSPP Gold", setOf(PSP), EmulatorProfile.PPSSPP_GOLD),
    CEMU("Cemu", setOf(WIIU), EmulatorProfile.CEMU),
    CIDEMU("Cidemu", setOf(WIIU), EmulatorProfile.CIDEMU),
    SNES9X("RetroArch · Snes9x", setOf(SNES), EmulatorProfile.RETROARCH, "snes9x"),
    MUPEN("RetroArch · Mupen64Plus-Next GLES3", setOf(N64), EmulatorProfile.RETROARCH, "mupen64plus_next_gles3"),
    GENESIS_PLUS_GX("RetroArch · Genesis Plus GX", setOf(SMS, GENESIS, GG), EmulatorProfile.RETROARCH, "genesis_plus_gx"),
    MESEN("RetroArch · Mesen", setOf(NES), EmulatorProfile.RETROARCH, "mesen"),
    SWAN("RetroArch · SwanStation", setOf(PSX), EmulatorProfile.RETROARCH, "swanstation"),
    GAMBATTE("RetroArch · Gambatte", setOf(GB, GBC), EmulatorProfile.RETROARCH, "gambatte"),
    MGBA("RetroArch · mGBA", setOf(GBA), EmulatorProfile.RETROARCH, "mgba"),
    GPSP("RetroArch · gpSP", setOf(GBA), EmulatorProfile.RETROARCH, "gpsp"),
    ARMSX2("ARMSX2", setOf(PS2), EmulatorProfile.ARMSX2),
    EDEN("Eden", setOf(SWITCH), EmulatorProfile.EDEN);

    val coreFilename get() = core?.let { "${it}_libretro_android.so" }

    companion object {
        fun options(system: GamePlatform) = entries.filter { system in it.systems }
        fun recommended(system: GamePlatform) = options(system).first()
        fun resolve(system: GamePlatform, choices: Map<String, String>, key: String? = null): Route? {
            val selected = key?.let(choices::get) ?: choices[system.id] ?: return recommended(system)
            return options(system).find { it.name == selected }
        }
    }
}
