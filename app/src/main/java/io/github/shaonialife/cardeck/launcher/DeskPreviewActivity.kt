package io.github.shaonialife.cardeck.launcher

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import io.github.shaonialife.cardeck.R
import io.github.shaonialife.cardeck.SessionController
import io.github.shaonialife.cardeck.render.CarPictures
import java.time.LocalTime
import kotlin.math.roundToInt

/** A local layout editor. It never owns a session, virtual display, or app launch. */
class DeskPreviewActivity : AppCompatActivity() {
    private lateinit var draft: PreviewDraft
    private lateinit var original: PreviewDraft
    private lateinit var screens: List<PreviewScreen>
    private var index = 0
    private var tab = 0
    private var appPage = 0
    private var apps: List<VirtualLauncher.AppEntry>? = null
    private var loading = false
    private var widgets: WidgetPageView? = null
    private val backdrop = PreviewBackdrop()
    private lateinit var body: FrameLayout
    private lateinit var footer: LinearLayout
    private lateinit var split: TextView
    private lateinit var screen: TextView
    private lateinit var save: TextView
    private lateinit var themeChoice: TextView
    private lateinit var tabs: List<TextView>
    private val row = LinearLayout.LayoutParams.WRAP_CONTENT
    private val match = ViewGroup.LayoutParams.MATCH_PARENT
    private val muted = 0xffa6b8ce.toInt()
    private val accent = 0xffb4d5ff.toInt()
    private val surface = 0xff1c2b40.toInt()
    private val sheet = 0xff0c1420.toInt()
    private val modes = listOf("跟随车机", "定时", "白天", "夜间")

    private fun dp(n: Int) = (n * resources.displayMetrics.density).roundToInt()
    private fun pill(fill: Int) = GradientDrawable().apply { setColor(fill); cornerRadius = dp(12).toFloat() }
    private fun strip() = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; orientation = LinearLayout.HORIZONTAL }

    private fun LinearLayout.action(key: Int, name: String, size: Float = 13f, onTap: () -> Unit) =
        TextView(this@DeskPreviewActivity).also {
            it.id = key
            it.text = name
            it.textSize = size
            it.typeface = Typeface.DEFAULT_BOLD
            it.isSingleLine = true
            it.gravity = Gravity.CENTER
            it.minWidth = dp(43)
            it.setPadding(dp(10), 0, dp(10), 0)
            it.setTextColor(muted)
            it.background = pill(Color.TRANSPARENT)
            it.setOnClickListener { onTap() }
            it.isFocusable = true
            addView(it, LinearLayout.LayoutParams(row, dp(36)))
        }

    private fun LinearLayout.space(weight: Float = 1f) {
        addView(View(this@DeskPreviewActivity), LinearLayout.LayoutParams(0, 1, weight))
    }

    private fun loadDraft(): PreviewDraft {
        val saved = getSharedPreferences("settings", MODE_PRIVATE)
            .getFloat(VirtualLauncher.PREF_KEY_DASH_SPLIT, VirtualLauncher.DASH_SPLIT_DEFAULT_FRACTION)
        return PreviewDraft(
            VirtualLauncher.clampDashSplitFraction(if (saved.isFinite()) saved else 0.5f),
            CarAppearance.schedule(this).mode,
            WidgetAlbum.preferences(this).getBoolean(WidgetAlbum.DIGITAL, false),
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Rotate only this phone editor. Large screens and multi-window keep their current posture.
        if (!isInMultiWindowMode && resources.configuration.smallestScreenWidthDp < 600) {
            requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        val known = CarPictures.view(this)?.screen
        screens = PreviewScreen.choices(known?.width, known?.height)
        original = loadDraft()
        draft = original
        if (savedInstanceState != null) {
            tab = savedInstanceState.getInt("tab").coerceIn(0, 2)
            index = savedInstanceState.getInt("size").coerceIn(screens.indices)
            appPage = savedInstanceState.getInt("apps").coerceAtLeast(0)
            fun read(key: String) = PreviewDraft(
                savedInstanceState.getFloat(key, original.fraction),
                AppearanceMode.entries.getOrNull(savedInstanceState.getInt(key + "mode")) ?: original.mode,
                savedInstanceState.getBoolean(key + "clock", original.digital),
            )
            original = read("base")
            draft = read("edit")
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(sheet)
            setOnApplyWindowInsetsListener { view, insets ->
                val safe = insets.displayCutout
                view.setPadding(dp(10) + (safe?.safeInsetLeft ?: 0), safe?.safeInsetTop ?: 0,
                    dp(10) + (safe?.safeInsetRight ?: 0), safe?.safeInsetBottom ?: 0)
                insets
            }
        }
        val bar = strip()
        bar.action(R.id.previewExit, "×", 23f) { finish() }.apply {
            contentDescription = "退出预览"
            setTextColor(Color.WHITE)
        }
        screen = bar.action(R.id.previewScreen, "") {
            val labels = screens.map {
                if (known?.width == it.width && known.height == it.height) "本车  " + it.caption else it.caption
            }
            choose("预览尺寸 · 仅影响手机", labels, index) { index = it; render() }
        }
        val compact = resources.configuration.screenWidthDp < 540
        bar.space()
        val nav = strip().apply { background = pill(surface) }
        tabs = listOf("首页", "小组件", "应用").mapIndexed { i, name ->
            nav.action(listOf(R.id.previewHome, R.id.previewWidgets, R.id.previewApps)[i], name) {
                if (tab != i) { tab = i; render() }
            }
        }
        if (!compact) {
            bar.addView(nav)
            bar.space()
        }
        themeChoice = bar.action(R.id.previewTheme, "") {
            choose("桌面主题", modes, draft.mode.ordinal) {
                draft = draft.copy(mode = AppearanceMode.entries[it])
                render()
            }
        }
        save = bar.action(R.id.previewSave, "保存") { confirm() }
        root.addView(bar, match, dp(50))
        if (compact) {
            root.addView(nav, LinearLayout.LayoutParams(row, dp(38)).apply { gravity = Gravity.CENTER_HORIZONTAL })
        }
        body = FrameLayout(this).apply { setBackgroundColor(0xff060c15.toInt()) }
        root.addView(body, LinearLayout.LayoutParams(match, 0, 1f))
        footer = strip()
        root.addView(footer, match, dp(46))
        setContentView(root)
        render()
    }

    private fun choose(title: String, values: List<String>, current: Int, changed: (Int) -> Unit) {
        AlertDialog.Builder(this, R.style.PhoneDiagnosticDialog).setTitle(title)
            .setSingleChoiceItems(values.toTypedArray(), current) { dialog, which ->
                dialog.dismiss()
                changed(which)
            }.setNegativeButton("取消", null).show()
    }

    private fun controlState() {
        if (tab == 0) split.text = getString(R.string.preview_percent, (draft.fraction * 100).roundToInt())
        save.isEnabled = draft != original
        save.setTextColor(if (save.isEnabled) sheet else muted)
        save.background = pill(if (save.isEnabled) accent else surface)
    }

    private fun hint(text: String) {
        val note = TextView(this)
        note.text = text
        note.setTextColor(muted)
        note.textSize = 12f
        note.gravity = Gravity.CENTER
        note.maxLines = 2
        footer.addView(note, LinearLayout.LayoutParams(0, match, 1f))
    }

    private fun render() {
        widgets?.setPageVisible(false)
        widgets = null
        body.removeAllViews()
        footer.removeAllViews()
        val size = screens[index]
        screen.text = getString(R.string.preview_dimensions, size.caption)
        themeChoice.text = getString(R.string.preview_mode, modes[draft.mode.ordinal])
        themeChoice.setTextColor(accent)
        tabs.forEachIndexed { i, view ->
            view.setTextColor(if (i == tab) Color.WHITE else muted)
            view.background = pill(if (i == tab) 0xff34547b.toInt() else Color.TRANSPARENT)
        }
        val day = CarAppearance.schedule(this).copy(mode = draft.mode).isDay(
            LocalTime.now().toSecondOfDay() / 60, SessionController.currentClient?.takeUnless { it.cancelled }?.receiverNightMode(),
        )
        val canvas = ContextThemeWrapper(createConfigurationContext(Configuration(resources.configuration).apply {
            densityDpi = size.dpi
            fontScale = 1f
            screenWidthDp = size.width * 160 / size.dpi
            screenHeightDp = size.height * 160 / size.dpi
            orientation = Configuration.ORIENTATION_LANDSCAPE
        }), R.style.Theme_CarPlaySender)
        val palette = ProjectedPalette(canvas, day)
        val frame = PreviewStage(this, size)
        body.addView(frame, match, match)
        val scene = FrameLayout(canvas)
        scene.setBackgroundColor(if (day) 0xffdbe6f3.toInt() else 0xff0a1221.toInt())
        frame.addView(scene, size.width, size.height)
        val dock = if (tab == 2) PreviewDock(scene, size, day) else null
        backdrop.show(scene, size, day, dock)
        when (tab) {
            0 -> {
                val home = PreviewDashboard(canvas, size, palette, draft.fraction) {
                    draft = draft.copy(fraction = it)
                    controlState()
                }
                scene.addView(home, match, match)
                split = TextView(this).apply {
                    id = R.id.previewPercent
                    textSize = 13f
                    gravity = Gravity.CENTER
                    typeface = Typeface.DEFAULT_BOLD
                    setPadding(dp(8), 0, dp(8), 0)
                }
                footer.addView(split, row, match)
                split.setTextColor(accent)
                hint("拖动中线调整分屏  ·  地图与音乐为示例")
                footer.action(R.id.previewHalf, "均分") { home.setRatio(0.5f) }.setTextColor(accent)
            }
            1 -> {
                val change = {
                    draft = draft.copy(digital = !draft.digital)
                    render()
                }
                val cards = WidgetPageView(canvas, PreviewWidgetStyle(day, draft.digital, change))
                widgets = cards
                scene.addView(cards, match, match)
                cards.setPageVisible(true)
                hint("时钟、日历与相册使用本机设置  ·  天气只读缓存")
                footer.action(R.id.previewClock, if (draft.digital) "换指针表盘" else "换数字时钟", onTap = change)
                    .apply { setTextColor(accent); background = pill(surface) }
            }
            else -> {
                val entries = apps
                if (entries == null) {
                    hint("正在读取桌面应用…")
                    if (!loading) {
                        loading = true
                        VirtualLauncher.loadApps(applicationContext) { result ->
                            loading = false
                            if (!isFinishing && !isDestroyed) {
                                apps = result.orEmpty()
                                if (tab == 2) render()
                            }
                        }
                    }
                } else {
                    val selected = DesktopApps.selected(this, entries)
                    val shown = entries.filter { it.component.flattenToString() in selected }
                    val pages = (shown.size + 12) / 12
                    appPage = appPage.coerceIn(0, pages - 1)
                    val rail = requireNotNull(dock)
                    rail.showIcons(shown)
                    val grid = previewGrid(canvas, rail.layout.grid, palette, shown, appPage)
                    scene.addView(grid, FrameLayout.LayoutParams(rail.layout.grid.width, match).apply {
                        leftMargin = rail.layout.width
                    })
                    if (pages > 1) footer.action(R.id.previewPrev, "上一页") {
                        appPage = (appPage + pages - 1) % pages; render()
                    }
                    if (shown.isEmpty()) hint("请先在手机的车机设置里选择桌面应用")
                    else hint("第 ${appPage + 1} / $pages 页  ·  侧栏用已选应用示例，预览时不启动")
                    if (pages > 1) footer.action(R.id.previewNext, "下一页") {
                        appPage = (appPage + 1) % pages; render()
                    }
                }
            }
        }
        controlState()
    }

    private fun confirm() {
        val changes = buildList {
            if (draft.fraction != original.fraction) add(getString(R.string.preview_percent, (draft.fraction * 100).roundToInt()))
            if (draft.mode != original.mode) add("主题  " + modes[draft.mode.ordinal])
            if (draft.digital != original.digital) add(if (draft.digital) "数字时钟" else "指针表盘")
        }
        if (changes.isEmpty()) return
        AlertDialog.Builder(this, R.style.PhoneDiagnosticDialog)
            .setTitle("保存到中控桌面？")
            .setMessage(changes.joinToString("    ") + "\n\n同时用于所有车辆，下次连接生效。预览尺寸不会改变车机分辨率。")
            .setPositiveButton("保存") { _, _ -> persist() }.setNegativeButton("取消", null).show()
    }

    private fun persist() {
        if (SessionController.sessionStarting.get() || SessionController.videoSender != null ||
            SessionController.currentClient?.cancelled == false || SessionController.connectionProgress != null
        ) {
            Toast.makeText(this, "连接期间仅可预览，请在断开后保存", Toast.LENGTH_LONG).show()
            return
        }
        if (draft.conflict(original, loadDraft())) {
            Toast.makeText(this, "桌面配置已变化，请重新进入预览", Toast.LENGTH_LONG).show()
            return
        }
        if (draft.fraction != original.fraction) getSharedPreferences("settings", MODE_PRIVATE).edit()
            .putFloat(VirtualLauncher.PREF_KEY_DASH_SPLIT, draft.fraction).apply()
        if (draft.mode != original.mode) CarAppearance.save(this, CarAppearance.schedule(this).copy(mode = draft.mode))
        if (draft.digital != original.digital) WidgetAlbum.preferences(this).edit()
            .putBoolean(WidgetAlbum.DIGITAL, draft.digital).apply()
        original = loadDraft()
        draft = original
        render()
        Toast.makeText(this, "桌面已保存，下次连接生效", Toast.LENGTH_SHORT).show()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("tab", tab)
        outState.putInt("size", index)
        outState.putInt("apps", appPage)
        fun write(key: String, value: PreviewDraft) {
            outState.putFloat(key, value.fraction)
            outState.putInt(key + "mode", value.mode.ordinal)
            outState.putBoolean(key + "clock", value.digital)
        }
        write("base", original)
        write("edit", draft)
    }

    override fun onStart() { super.onStart(); widgets?.setPageVisible(true) }
    override fun onStop() { widgets?.setPageVisible(false); super.onStop() }
}
