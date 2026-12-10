package io.github.shaonialife.cardeck.launcher

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri

object DefaultMapPrefs {
    private const val KEY = "selectedCarMapV64"
    private val names = linkedMapOf(
        BaiduCruise.PACKAGE to "百度地图汽车版",
        "com.autonavi.amapauto" to "高德地图车机版",
        "com.autonavi.minimap" to "高德地图",
        "com.tencent.map" to "腾讯地图",
        "com.google.android.apps.maps" to "Google 地图",
    )

    data class Choice(val packageName: String, val label: String, val installed: Boolean)

    fun selectedPackage(context: Context): String =
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).getString(KEY, null)
            ?.takeUnless { it.isBlank() || it == BaiduCruise.PHONE_PACKAGE } ?: BaiduCruise.PACKAGE

    fun resolve(context: Context): ComponentName? = resolve(context, selectedPackage(context))

    private fun resolve(context: Context, pkg: String): ComponentName? {
        val manager = context.packageManager
        val launch = manager.getLaunchIntentForPackage(pkg) ?: return null
        val activity = manager.resolveActivity(launch, 0)?.activityInfo ?: return null
        return if (activity.packageName == pkg) ComponentName(pkg, activity.name) else null
    }

    /** Some maps declare their Android category, others only publish a geo link handler. */
    fun choices(context: Context): List<Choice> {
        val pm = context.packageManager
        val selected = selectedPackage(context)
        val geo = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=map"))
        val mapCategory = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MAPS)
        val declared = (pm.queryIntentActivities(geo, 0) + pm.queryIntentActivities(mapCategory, 0))
            .mapTo(mutableSetOf()) { it.activityInfo.packageName }
        val launchers = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        val options = linkedMapOf<String, Choice>()
        for (entry in launchers) {
            val info = entry.activityInfo
            val pkg = info.packageName
            if (pkg == BaiduCruise.PHONE_PACKAGE || pkg == context.packageName || pkg in options) continue
            if (pkg !in names && pkg !in declared && info.applicationInfo.category != ApplicationInfo.CATEGORY_MAPS && pkg != selected) continue
            if (resolve(context, pkg) != null) options[pkg] = Choice(pkg, names[pkg] ?: entry.loadLabel(pm).toString(), true)
        }
        // Keep the saved choice visible after uninstall; installing it again restores the map.
        for (pkg in listOf(BaiduCruise.PACKAGE, "com.autonavi.amapauto", selected)) {
            options.putIfAbsent(pkg, Choice(pkg, names[pkg] ?: pkg, false))
        }
        val priority = names.keys.withIndex().associate { (i, pkg) -> pkg to i }
        return options.values.sortedWith(
            compareBy<Choice> { !it.installed }
                .thenBy { priority[it.packageName] ?: Int.MAX_VALUE }
                .thenBy { it.label },
        )
    }

    fun select(context: Context, choice: Choice) {
        val old = selectedPackage(context)
        if (old == choice.packageName || choice.packageName == BaiduCruise.PHONE_PACKAGE) {
            return
        }
        val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        val edit = prefs.edit().putString(KEY, choice.packageName)
        val desktop = prefs.getStringSet("desktopApps", null)
        if (desktop != null && desktop.any { it.substringBefore('/') == old }) {
            val migrated = desktop.filterNotTo(mutableSetOf()) { it.substringBefore('/') == old }
            migrated.add(resolve(context, choice.packageName)?.flattenToString() ?: "${choice.packageName}/.Map")
            edit.putStringSet("desktopApps", migrated)
        }
        edit.apply()
        VirtualLauncher.invalidateAppsCache()
        VirtualLauncher.refreshCarMapAvailability(context)
    }

    internal fun clearLegacySelection(context: Context) {
        val preferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        if (preferences.contains("defaultMapPackage") || preferences.contains("pause_center_navigation")) {
            preferences.edit().remove("defaultMapPackage").remove("pause_center_navigation").apply()
        }
    }
}
