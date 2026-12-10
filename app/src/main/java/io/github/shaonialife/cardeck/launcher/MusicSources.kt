package io.github.shaonialife.cardeck.launcher

import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.view.KeyEvent
import android.view.Gravity
import android.view.View
import android.widget.ArrayAdapter
import android.widget.ListView
import android.widget.Toast
import io.github.shaonialife.cardeck.media.MediaSessionsState
import io.github.shaonialife.cardeck.media.MediaTargetPolicy
import io.github.shaonialife.cardeck.media.NetEaseCarEdition
import io.github.shaonialife.cardeck.util.Bg

/** One explicit source for the dashboard, player and MEDIA shortcut. An empty choice follows playback. */
internal object MusicSources {
    private const val KEY = "selected_package"
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("music_source", Context.MODE_PRIVATE)
    fun preferred(ctx: Context): String? = prefs(ctx).getString(KEY, null)
    fun save(ctx: Context, pkg: String?) {
        if (preferred(ctx) == pkg) return
        prefs(ctx).edit().putString(KEY, pkg).apply()
        MediaSessionsState.requestResync()
    }

    fun launcher(ctx: Context, pkg: String): ComponentName? =
        if (pkg == NetEaseCarEdition.CAR) NetEaseCarEdition.launcher(ctx)
        else ctx.packageManager.getLaunchIntentForPackage(pkg)?.component?.takeIf { it.packageName == pkg }

    fun validate(ctx: Context): String? = preferred(ctx)?.takeIf { pkg ->
        (launcher(ctx, pkg) != null).also { if (!it) save(ctx, null) }
    }

    fun snapshot(ctx: Context): MediaSessionsState.NowPlaying? =
        MediaTargetPolicy.forSource(preferred(ctx), MediaSessionsState.nowPlaying, MediaSessionsState::forPackage)

    fun label(ctx: Context, pkg: String?): String = when (pkg) {
        null -> "跟随正在播放"
        NetEaseCarEdition.CAR -> "网易云音乐车机版"
        NetEaseCarEdition.MOBILE -> "网易云音乐"
        else -> runCatching {
            ctx.packageManager.getApplicationLabel(ctx.packageManager.getApplicationInfo(pkg, 0)).toString()
        }.getOrDefault(pkg)
    }

    private data class Choice(val pkg: String, val label: String, val music: Boolean)
    private fun installed(ctx: Context, pinned: String?): List<Choice> {
        val pm = ctx.packageManager
        val musicPackages = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MUSIC), 0)
            .mapTo(mutableSetOf()) { it.activityInfo.packageName }
        val launchers = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        return launchers.mapNotNull { entry ->
            val info = entry.activityInfo
            val pkg = info.packageName
            if (pkg == ctx.packageName || !info.exported || !info.enabled || !info.applicationInfo.enabled ||
                (pkg == NetEaseCarEdition.CAR && launcher(ctx, pkg) == null)) return@mapNotNull null
            val music = pkg == pinned || pkg in ShortcutMusic.known || pkg in musicPackages ||
                info.applicationInfo.category == ApplicationInfo.CATEGORY_AUDIO || MediaSessionsState.forPackage(pkg) != null
            Choice(pkg, label(ctx, pkg), music)
        }.distinctBy { it.pkg }.sortedWith(compareBy({ it.label.lowercase() }, { it.pkg }))
    }

    fun choose(activity: Activity, bounds: View? = null, current: () -> Boolean = { true }, onSelected: (String?) -> Unit): AlertDialog {
        val selected = validate(activity)
        val theme = if (CarAppearance.isDay(activity)) android.R.style.Theme_Material_Light_Dialog_Alert
            else android.R.style.Theme_Material_Dialog_Alert
        val builder = AlertDialog.Builder(activity, theme).setTitle("音乐来源")
        val list = ListView(builder.context).apply { choiceMode = ListView.CHOICE_MODE_SINGLE }
        val adapter = ArrayAdapter<String>(builder.context, android.R.layout.simple_list_item_single_choice)
        list.adapter = adapter
        val dialog = builder.setView(list).setNegativeButton("返回", null).create()
        var available: List<Choice> = emptyList()
        var visible: List<Choice> = emptyList()
        var all = false
        var ready = false
        var cursor = 0
        fun bind() {
            visible = available.filter { all || it.music }
            adapter.clear()
            adapter.add("跟随正在播放")
            if (all) adapter.add("只看音乐应用")
            visible.forEach { adapter.add(it.label) }
            if (!all && available.any { !it.music }) adapter.add("其他已安装应用…")
            val index = visible.indexOfFirst { it.pkg == selected }
            cursor = if (index < 0) 0 else index + if (all) 2 else 1
            list.setItemChecked(cursor, true)
            list.setSelection(cursor)
        }
        fun select(index: Int) {
            if (!ready || !dialog.isShowing || !current()) return
            if ((all && index == 1) || (!all && index > visible.size)) {
                all = !all
                bind()
                return
            }
            val pkg = if (index == 0) null else visible.getOrNull(index - if (all) 2 else 1)?.pkg ?: return
            if (pkg != null && launcher(activity, pkg) == null) {
                Toast.makeText(activity, "这个应用已无法打开，请重新选择", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
                return
            }
            save(activity, pkg)
            dialog.dismiss()
            onSelected(pkg)
        }
        list.setOnItemClickListener { _, _, index, _ -> select(index) }
        dialog.setOnKeyListener { _, key, event ->
            val step = when (key) {
                KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT -> 1
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_LEFT -> -1
                KeyEvent.KEYCODE_TAB -> if (event.isShiftPressed) -1 else 1
                else -> 0
            }
            when {
                step != 0 -> {
                    if (ready && event.action == KeyEvent.ACTION_DOWN) {
                        cursor = (cursor + step).coerceIn(0, adapter.count - 1)
                        list.requestFocusFromTouch()
                        list.setSelection(cursor)
                    }
                    true
                }
                key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER || key == KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) select(cursor)
                    true
                }
                else -> false
            }
        }
        adapter.add("正在读取已安装应用…")
        dialog.show()
        if (bounds != null && bounds.width > 0 && bounds.height > 0) {
            // The dashboard's map is composed over another part of this display.
            val pos = IntArray(2)
            bounds.getLocationOnScreen(pos)
            dialog.window?.let { window ->
                window.attributes = window.attributes.apply {
                    gravity = Gravity.TOP or Gravity.LEFT
                    x = pos[0]
                    y = pos[1]
                    width = bounds.width
                    height = bounds.height
                }
            }
        }
        Bg.run("music-apps") {
            val entries = installed(activity.applicationContext, selected)
            activity.runOnUiThread {
                if (!activity.isDestroyed && !activity.isFinishing && dialog.isShowing) {
                    available = entries
                    ready = true
                    bind()
                }
            }
        }
        return dialog
    }
}
