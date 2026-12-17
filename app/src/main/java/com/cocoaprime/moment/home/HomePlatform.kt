package com.cocoaprime.moment.home

import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.provider.Settings
import java.text.Collator

internal enum class HomeRole { CURRENT, AVAILABLE, UNAVAILABLE }
internal data class DeviceApp(val component: ComponentName, val label: String)

/** No library or account dependencies. Only the current Android user's launcher entries. */
internal class HomePlatform(private val context: Context) {
    private val manager = context.packageManager
    private val roles get() = context.getSystemService(RoleManager::class.java)
    val entry = ComponentName(context, "com.cocoaprime.moment.home.HomeEntry")

    fun role(): HomeRole = try {
        when {
            !roles.isRoleAvailable(RoleManager.ROLE_HOME) -> HomeRole.UNAVAILABLE
            roles.isRoleHeld(RoleManager.ROLE_HOME) -> HomeRole.CURRENT
            else -> HomeRole.AVAILABLE
        }
    } catch (_: RuntimeException) {
        HomeRole.UNAVAILABLE
    }

    /** Only the explicit Set as Home action makes the alias eligible. Android owns
     * the actual choice. Keep the entry available in Settings after a dismissal. */
    fun requestHome(): Intent {
        check(role() == HomeRole.AVAILABLE)
        val prompt = roles.createRequestRoleIntent(RoleManager.ROLE_HOME)
        manager.setComponentEnabledSetting(entry, PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            PackageManager.DONT_KILL_APP)
        return prompt
    }

    fun settingsIntent(home: Boolean): Intent? {
        val intent = Intent(if (home) Settings.ACTION_HOME_SETTINGS else Settings.ACTION_SETTINGS)
        val flags = PackageManager.MATCH_DEFAULT_ONLY or PackageManager.MATCH_SYSTEM_ONLY
        val system = manager.queryIntentActivities(intent, flags).firstOrNull { allowed(it.activityInfo) }
            ?.activityInfo ?: return null
        return intent.setClassName(system.packageName, system.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    private fun allowed(info: ActivityInfo) = info.exported && info.enabled && info.applicationInfo.enabled &&
        info.applicationInfo.flags and ApplicationInfo.FLAG_SUSPENDED == 0 &&
        (info.permission.isNullOrEmpty() || context.checkSelfPermission(info.permission) == PackageManager.PERMISSION_GRANTED)

    private fun launcherEntries(packageName: String? = null) = manager.queryIntentActivities(
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(packageName), 0
    ).filter { it.activityInfo.packageName != context.packageName && allowed(it.activityInfo) }

    fun apps(): List<DeviceApp> {
        val collator = Collator.getInstance()
        return launcherEntries().map { match ->
            val info = match.activityInfo
            val label = runCatching { match.loadLabel(manager)?.toString() }.getOrNull()
            DeviceApp(ComponentName(info.packageName, info.name), label.orEmpty()
                .replace(unsafe, " ").trim().take(100).ifEmpty { info.packageName })
        }.distinctBy { it.component }
            .sortedWith(compareBy<DeviceApp, String>(collator) { it.label }.thenBy { it.component.flattenToString() })
    }

    /** Recheck membership on activation. Never launch an arbitrary component from
     * restored focus, chooser results, extras, app labels or an external intent. */
    fun appIntent(component: ComponentName): Intent? {
        val listed = launcherEntries(component.packageName).any {
            it.activityInfo.packageName == component.packageName && it.activityInfo.name == component.className
        }
        if (!listed) return null
        return Intent.makeMainActivity(component)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
    }

    private companion object {
        val unsafe = Regex("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]+")
    }
}
