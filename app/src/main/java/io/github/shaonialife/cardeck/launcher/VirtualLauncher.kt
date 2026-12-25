package io.github.shaonialife.cardeck.launcher

import io.github.shaonialife.cardeck.render.CarPictures
import io.github.shaonialife.cardeck.render.ProjectionArea
import io.github.shaonialife.cardeck.media.NetEaseCarEdition

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import io.github.shaonialife.cardeck.input.CarControllerAction
import io.github.shaonialife.cardeck.input.CarControllerInput
import io.github.shaonialife.cardeck.media.CarVideoSources
import io.github.shaonialife.cardeck.launcher.settings.AppOrientationCompat
import io.github.shaonialife.cardeck.launcher.settings.DisplayPrefs
import io.github.shaonialife.cardeck.launcher.settings.MapDisplayPrefs
import io.github.shaonialife.cardeck.launcher.settings.MapUiScale
import io.github.shaonialife.cardeck.media.MediaSessionsState
import io.github.shaonialife.cardeck.media.TargetedMediaControls
import io.github.shaonialife.cardeck.media.NotificationAccess
import io.github.shaonialife.cardeck.net.ProjectionAppMobileData
import io.github.shaonialife.cardeck.render.CARD_MARGIN_PX
import io.github.shaonialife.cardeck.render.DASH_GAP_PX
import io.github.shaonialife.cardeck.render.DASH_HANDLE_TOUCH_PX
import io.github.shaonialife.cardeck.render.AppRailFrame
import io.github.shaonialife.cardeck.render.DualDisplayComposer
import io.github.shaonialife.cardeck.render.VideoBarControls
import io.github.shaonialife.cardeck.render.OverlayCard
import io.github.shaonialife.cardeck.shizuku.CAR_DISPLAY_CONTENT_FLAGS
import io.github.shaonialife.cardeck.shizuku.CarInputClient
import io.github.shaonialife.cardeck.shizuku.Shell
import io.github.shaonialife.cardeck.shizuku.ShizukuGate
import io.github.shaonialife.cardeck.ui.ScreenDimmer
import io.github.shaonialife.cardeck.util.Bg
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * 虚拟屏启动器（双屏 + GL 合成架构）：
 *
 *   dock 屏（窄条，DockActivity 常驻）──┐
 *                                      ├─ DualDisplayComposer ─→ 编码器 Surface
 *   应用屏（GridActivity / 第三方应用）──┘
 *
 * - 应用启动到应用屏（shell am start --display 应用屏）；同一组件再次启动带回既有任务（续运行）。
 * - 回桌面 = 把 GridActivity 带回前台，后台应用任务不杀。
 * - 触摸由 TouchRouter 按主画面 x 坐标分流：x < dockWidth → dock 屏，否则 → 应用屏（平移）。
 */
object VirtualLauncher {
    private const val TAG = "VirtualLauncher"

    private class LaunchSession(
        val generation: Long,
        @Volatile var carMapAvailable: Boolean = false,
        val controllerShortcuts: Boolean = false,
        @Volatile var mapPackage: String = BaiduCruise.PACKAGE,
    ) {
        @Volatile var navigationRevision = 0L
        @Volatile var baiduAutoTile = false
        // A change of rail width may recreate GridActivity. Keep the chosen page for this car session.
        @Volatile var widgetPage = false
        // The default Baidu-only path starts with a new, empty display.
        var backdropForMap: String? = mapPackage.takeIf { it == BaiduCruise.PACKAGE }
        val dashboardMapRequests = DashboardMapRequests()
        val baiduKeyboardLayout = BaiduKeyboardLayout()
    }

    private val launchGenerations = java.util.concurrent.atomic.AtomicLong()
    private val presentationRequests = java.util.concurrent.atomic.AtomicLong()
    @Volatile private var launchSession = LaunchSession(launchGenerations.incrementAndGet())
    private val mapLaunchLock = ReentrantLock()
    private val navigationStateLock = Any()
    private val shortcutGate = CarShortcutGate()
    private data class ShortcutRequest(
        val ticket: CarShortcutGate.Ticket,
        val session: LaunchSession,
        val presentation: Long,
        val live: () -> Boolean,
    )
    @Volatile private var settingsShortcut: ShortcutRequest? = null
    @Volatile private var mediaShortcut: ShortcutRequest? = null
    @Volatile private var lastShortcutMusic: String? = null
    private class MediaLanding(
        val session: Long,
        val request: Long,
        val display: Int,
        val renderer: DualDisplayComposer,
        val current: () -> Boolean,
    ) {
        val handoff = MediaPageHandoff(android.os.SystemClock.uptimeMillis())
        var window: java.lang.ref.WeakReference<CarMediaActivity>? = null
    }
    @Volatile private var mediaLanding: MediaLanding? = null
    private val mediaUi by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }

    fun navigationRevision(): Long = launchSession.navigationRevision

    fun sessionGeneration(): Long = launchSession.generation

    internal fun presentationRevision(): Long = presentationRequests.get()

    fun isCurrentSession(generation: Long): Boolean = launchSession.generation == generation

    fun canRouteMapTouch(generation: Long = sessionGeneration()): Boolean {
        val session = launchSession
        return session.generation == generation && session.carMapAvailable && (mapFullscreen || dashboardMode)
    }

    /** 自有播放页只允许停留在本次车机会话的应用屏，断开后的迟到启动自行退出。 */
    fun ownsCarMedia(displayId: Int, sessionId: Long): Boolean =
        appContextRef != null && displayId >= 0 && displayId == appDisplayId &&
            launchSession.generation == sessionId

    fun ownsCarMediaLaunch(displayId: Int, sessionId: Long, requestId: Long): Boolean =
        ownsCarMedia(displayId, sessionId) && presentationRequests.get() == requestId &&
            mediaShortcut?.takeIf { it.presentation == requestId }?.let(::shortcutCurrent) != false

    /**
     * dock 宽度（dp；应用屏可用宽度 = 总宽 - 本值换算的像素）。CarPlay 化后含时钟/电量。
     * 密度基准 420dpi（↔ 奥迪设计画布 1160×540），由 SessionController 按画布短边
     * 等比下发——高分辨率车机下 dock 条与文字/图标同步放大，占画布短边恒定 23.3%
     * （= 设计 126/540；2026-10-17 修复「高分辨率下 dock 显小」）。
     */
    const val DOCK_WIDTH_DP = 48

    /**
     * 竖屏锁定应用的 letterbox 宽高比（宽/高，会话建立时经 Shizuku 写入系统）。
     * 默认（约 1.78）下窗口只有 ~303px≈188dp@240dpi；1.05 放宽到约 514px。
     */
    private const val LETTERBOX_ASPECT_RATIO = 1.05f

    /** letterbox 窗口的目标逻辑宽度（dp）：≈ 手机屏宽，触发电商类应用的紧凑手机布局。 */
    private const val LETTERBOX_TARGET_DP = 410f

    /**
     * 横屏应用屏超采样倍率（固定像素占位缩小的唯一杠杆，见 attach 注释）。
     * 2.0 时像素开销 4x（用户实测明显变卡）；1.5 时 2.25x，顶部固定区占比
     * 12%（原始 18%）——画质/流畅的折中点（2026-10-11 用户反馈调参）。
     */
    private const val APP_SUPERSAMPLE = 1.5f

    /** 超采样后的应用屏高度上限（px；控制 GPU/内存开销）。 */
    private const val SUPERSAMPLE_MAX_HEIGHT = 1620

    // ---- 仪表盘分屏（拖拽把手）----
    // 比例 = tile 主轴长占「可用长度」（应用区主轴 − 两端边距 − 把手宽）的比例。

    /** 默认比例：0.5 恰使把手中心落在应用区正中（见 dashSplitGeom 注释）。 */
    const val DASH_SPLIT_DEFAULT_FRACTION = 0.5f

    /** 比例钳制域：任一卡最小占 20%，防拖成一条线（按钮/圆角全挤没）。 */
    const val DASH_SPLIT_MIN_FRACTION = 0.2f

    const val DASH_SPLIT_MAX_FRACTION = 0.8f

    internal const val PREF_KEY_DASH_SPLIT = "dashSplitFraction"

    fun clampDashSplitFraction(fraction: Float): Float = fraction.coerceIn(DASH_SPLIT_MIN_FRACTION, DASH_SPLIT_MAX_FRACTION)

    /** 分屏几何（应用区坐标系：横屏原点=dock 右缘，竖屏原点=流顶缘）。 */
    data class DashSplitGeom(
        val fraction: Float,
        /** tile 主轴长（横=mapTileWidth、竖=mapTileHeight）。 */
        val tileLen: Int,
        /** tile 把手侧边缘（composer override 同语义）。 */
        val tileEdge: Float,
        /** 把手中心。 */
        val splitCenter: Float,
        /** 对侧卡（音乐卡）内容侧起始。 */
        val otherStart: Float,
    )

    /**
     * 分屏几何纯函数（单测钉死）：可用长度 = 主轴 − 边距×2 − 把手宽；
     * tileLen = 比例×可用；把手中心 = 边距 + tileLen + 半把手（0.5 时恰在
     * 应用区正中，与旧行为的中线分屏视觉一致）；音乐卡起始 = 边距 + tileLen + 把手宽。
     */
    fun dashSplitGeom(
        appMainLen: Int,
        fraction: Float,
    ): DashSplitGeom {
        val usable = (appMainLen - CARD_MARGIN_PX * 2 - DASH_GAP_PX.toInt()).coerceAtLeast(1)
        val clamped = clampDashSplitFraction(fraction)
        val tileLen = (clamped * usable).toInt()
        val edge = CARD_MARGIN_PX + tileLen
        return DashSplitGeom(
            fraction = clamped,
            tileLen = tileLen,
            tileEdge = edge.toFloat(),
            splitCenter = edge + DASH_GAP_PX / 2f,
            otherStart = edge + DASH_GAP_PX,
        )
    }

    /** 首页卡片占满画布；展开的栏覆盖卡片，不改变地图虚拟屏尺寸。 */
    private fun splitMainLen(): Int = if (dockAtBottom) streamHeightPx else streamWidthPx

    val runningApps = LinkedHashSet<ComponentName>()

    private val runningAppsListeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()

    /** dock 注册回调：运行列表变化时刷新（dock 独占一屏，永远 resumed，onResume 不再触发）。 */
    fun addRunningAppsListener(listener: () -> Unit) {
        runningAppsListeners.add(listener)
    }

    fun removeRunningAppsListener(listener: () -> Unit) {
        runningAppsListeners.remove(listener)
    }

    private fun notifyRunningAppsChanged() {
        runningAppsListeners.forEach { runCatching { it() } }
    }

    /**
     * 桌面图标缓存（DockActivity 显示运行中图标用）。桌面扫描线程整表换新、dock 的
     * 主线程并发读——volatile 引用替换，读方拿到的旧表也完整自洽（此前 clear+逐条
     * 写入同一个 HashMap，跨屏读写无同步，并发下可能损坏）。
     */
    @Volatile
    private var iconCacheRef: Map<ComponentName, Drawable> = emptyMap()

    val iconCache: Map<ComponentName, Drawable>
        get() = iconCacheRef

    /** 桌面扫描完成后整表替换图标缓存。 */
    fun replaceIconCache(fresh: Map<ComponentName, Drawable>) {
        iconCacheRef = fresh
    }

    @Volatile
    var dockDisplayId: Int = -1
        private set

    @Volatile
    var appDisplayId: Int = -1
        private set

    /** dock 在主合成画面中占据的像素宽度（TouchRouter 分流阈值；横屏=左侧竖条宽）。 */
    @Volatile
    var dockWidthPx: Int = 0
        private set

    /** 竖屏车机（屏幕高>宽）：dock 改为底部横条。 */
    @Volatile
    var dockAtBottom: Boolean = false
        private set

    /** dock 横条高度（竖屏；TouchRouter 按 y 分流）。 */
    @Volatile
    var dockHeightPx: Int = 0
        private set

    /** 应用区高度（竖屏；y < appHeightPx 属于应用屏）。 */
    @Volatile
    var appHeightPx: Int = 0
        private set

    /**
     * 应用屏超采样倍率（超采样应用屏的渲染倍率；1=未创建超采样屏）。
     * 触摸坐标按当前**活动应用屏**的倍率换算（见 [activeAppScale]）。
     */
    @Volatile
    var hiScale: Float = 1f
        private set

    /** 超采样应用屏（横屏车机时存在；竖屏车机为 -1，全部走原生）。 */
    @Volatile
    var appHiDisplayId: Int = -1
        private set

    /** 主区桌面（GridActivity）所在屏：横屏=超采样屏（保持既有观感），竖屏=原生屏。 */
    @Volatile
    var gridDisplayId: Int = -1
        private set

    /** 视频流画布尺寸（桌面壁纸切片的 aspectFill 映射基准）。 */
    @Volatile
    var streamWidthPx: Int = 0
        private set

    @Volatile
    var streamHeightPx: Int = 0
        private set

    // ---- 地图屏（仪表盘分屏）：地图应用专属屏，分屏=tile 尺寸，全屏=应用区尺寸 ----

    /** 地图屏 displayId（横屏车机且受信屏模式创建；-1 = 无）。 */
    @Volatile
    var mapDisplayId: Int = -1
        private set

    /** 组件页为 -1，分屏为 0，应用列表为 1。滑动期间抑制地图触摸。 */
    @Volatile
    var tileSlideFraction: Float = 0f
        private set

    /** 由 GridActivity 随 pager 滑动驱动 tile 视觉位移。 */
    fun setTileSlide(fraction: Float) {
        tileSlideFraction = fraction
        composer?.tileSlideFraction = fraction
    }

    /** 「显示」设置实时切换目标帧率（合成器未创建时静默——attach 时会从偏好读取）。 */
    fun setStreamFps(fps: Int) {
        composer?.targetFps = fps
    }

    /** 地图屏 tile 尺寸（分屏形态的实际显示尺寸；与 DualDisplayComposer 的 SPLIT 绘制矩形一致）。 */
    @Volatile
    var mapTileWidth: Int = 0
        private set

    @Volatile
    var mapTileHeight: Int = 0
        private set

    /**
     * 仪表盘分屏把手中心（流像素，顶部原点；横屏=x、竖屏=y）。<0 = 未 attach。
     * 拖动中由 [previewDashSplit] 连续预览，松手 [commitDashSplit] 落定并派生
     * [mapTileWidth]/[mapTileHeight]。几何推导全部经 [dashSplitGeom] 纯函数。
     */
    @Volatile
    var dashSplitPos: Float = -1f
        private set

    /** 当前生效的分屏比例（attach 从偏好恢复，commit 写回）。 */
    @Volatile
    private var dashSplitFraction = DASH_SPLIT_DEFAULT_FRACTION

    /** 应用区尺寸（全屏形态的地图屏目标尺寸）。 */
    @Volatile
    var appAreaWidth: Int = 0
        private set

    @Volatile
    var appAreaHeight: Int = 0
        private set

    @Volatile
    var mapFullscreen: Boolean = false
        private set

    /** 地图屏当前逻辑尺寸（resize 幂等基线；0 = 未创建/已释放）。 */
    @Volatile
    private var mapDisplayW = 0

    @Volatile
    private var mapDisplayH = 0

    /** 原生应用屏逻辑尺寸（letterbox 黑边换算的屏尺寸事实源；创建后不变）。 */
    @Volatile
    private var appDisplayW = 0

    @Volatile
    private var appDisplayH = 0

    /** 超采样应用屏逻辑尺寸（同上）。 */
    @Volatile
    private var appHiDisplayW = 0

    @Volatile
    private var appHiDisplayH = 0

    /** 每次连接冻结地图字号档位，避免在导航中途重建第三方地图页面。 */
    @Volatile private var mapDensityDpi = 200
    @Volatile private var appliedMapDpi = 200
    @Volatile private var wideBaiduCruise = true

    /** 仪表盘（分屏）模式是否激活。 */
    @Volatile
    var dashboardMode: Boolean = false
        private set

    internal val widgetMode: Boolean
        get() = launchSession.widgetPage && !dashboardMode && !mapFullscreen

    /** 仪表盘模式变化监听（GridActivity 切换布局）。 */
    private val dashboardListeners = java.util.concurrent.CopyOnWriteArrayList<(Boolean) -> Unit>()

    fun addDashboardListener(listener: (Boolean) -> Unit) {
        dashboardListeners.add(listener)
    }

    fun removeDashboardListener(listener: (Boolean) -> Unit) {
        dashboardListeners.remove(listener)
    }

    private fun notifyDashboard() {
        dashboardListeners.forEach { runCatching { it(dashboardMode) } }
    }

    /** 地图 tile 布局变化监听（隐藏/分屏/全屏）。 */
    private val mapLayoutListeners = java.util.concurrent.CopyOnWriteArrayList<(Boolean) -> Unit>()

    fun addMapLayoutListener(listener: (Boolean) -> Unit) {
        mapLayoutListeners.add(listener)
    }

    fun removeMapLayoutListener(listener: (Boolean) -> Unit) {
        mapLayoutListeners.remove(listener)
    }

    private fun notifyMapLayout() {
        mapLayoutListeners.forEach { runCatching { it(mapFullscreen) } }
    }

    fun isMapPackage(packageName: String): Boolean = packageName == launchSession.mapPackage

    fun defaultMapComponent(context: Context): ComponentName? = DefaultMapPrefs.resolve(context)

    /** Reconcile package changes with both the touch router and the drawn map tile. */
    fun refreshCarMapAvailability(context: Context): Boolean {
        val session = launchSession
        val map = DefaultMapPrefs.selectedPackage(context)
        val available = defaultMapComponent(context) != null
        synchronized(navigationStateLock) {
            if (launchSession !== session || appContextRef == null || (session.mapPackage == map && session.carMapAvailable == available)) return available
            session.mapPackage = map
            session.baiduAutoTile = map == BaiduCruise.PACKAGE
            session.carMapAvailable = available
            session.navigationRevision++
            if (dashboardMode || mapFullscreen) presentationRequests.incrementAndGet()
        }
        if (launchSession !== session || session.mapPackage != map || session.carMapAvailable != available) return available
        if (mapFullscreen) showDashboard()
        else {
            if (dashboardMode) syncDashboard(true)
            notifyDashboard()
        }
        return available
    }

    /**
     * 桌面所在屏相对视频流的渲染倍率（原生屏=1，超采样屏=hiScale）。
     * 桌面内绘制「全流画布壁纸切片」时的尺寸/偏移换算用。
     */
    fun gridScale(): Float = if (gridDisplayId >= 0 && gridDisplayId == appHiDisplayId) hiScale else 1f

    private var dockDisplay: VirtualDisplay? = null
    private var appDisplay: VirtualDisplay? = null
    private var appHiDisplay: VirtualDisplay? = null

    /** 回退形态的地图屏句柄（受信形态经 shell 创建，无本进程句柄）。 */
    private var mapDisplay: VirtualDisplay? = null
    private var composer: DualDisplayComposer? = null

    internal fun startRotaryBrightnessProbe(generation: Long): Boolean {
        if (!isCurrentSession(generation)) return false
        val probe = composer?.rotaryBrightnessProbe ?: return false
        probe.start()
        return true
    }

    internal fun noteRotaryTurn(steps: Int) { composer?.rotaryBrightnessProbe?.turn(steps) }

    /** 当前活动应用屏 ID（TouchRouter 注入目标）。 */
    fun activeAppDisplayId(): Int = if (composer?.isActiveAppHi() == true && appHiDisplayId >= 0) appHiDisplayId else appDisplayId

    /** 当前活动应用屏的坐标倍率（超采样屏=hiScale，原生屏=1）。 */
    fun activeAppScale(): Float = if (composer?.isActiveAppHi() == true && appHiDisplayId >= 0) hiScale else 1f

    private val appRailLock = Any()
    private val appRail = ProjectedAppRailState()
    private val widgetRailListeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()
    @Volatile internal var widgetRailExpanded = false
        private set

    internal fun addWidgetRailListener(listener: () -> Unit) { widgetRailListeners.addIfAbsent(listener) }
    internal fun removeWidgetRailListener(listener: () -> Unit) { widgetRailListeners.remove(listener) }

    // Only relayout the three cards. The grid display and the pager stay at their native size.
    private fun updateWidgetRail() {
        val open = appRail.expanded && appRail.scene?.key == GridPages.WIDGET_RAIL
        if (widgetRailExpanded == open) return
        widgetRailExpanded = open
        widgetRailListeners.forEach { it() }
    }
    private data class DrawnRailOwner(val generation: Long, val display: Int)
    @Volatile private var railOwner: DrawnRailOwner? = null
    private var nativeAppDpi = 0
    private var supersampledAppDpi = 0
    internal val appRailFrame: AppRailFrame? get() = composer?.drawnAppRail

    internal fun appRailFrameCurrent(generation: Long, display: Int): Boolean {
        val owner = railOwner ?: return false
        return owner.generation == generation && owner.display == display
    }

    internal fun appRailFrameCurrent(generation: Long): Boolean = synchronized(appRailLock) {
        appContextRef != null && appRail.scene != null && appRail.generation == generation
    }

    internal fun isAppRailCurrent(frame: AppRailFrame): Boolean = synchronized(appRailLock) {
        appContextRef != null && appRail.generation == frame.sceneGeneration && appRail.scene?.display == frame.displayId &&
            presentationRevision() == frame.revision
    }

    internal fun toggleAppRail(frame: AppRailFrame): Boolean = synchronized(appRailLock) {
        isAppRailCurrent(frame) && toggleAppRail()
    }

    fun toggleAppRail(): Boolean = synchronized(appRailLock) { setAppRailExpanded(!appRail.expanded) }

    @JvmOverloads
    fun setAppRailExpanded(expanded: Boolean, expectedGeneration: Long? = null): Boolean = synchronized(appRailLock) {
        if (expectedGeneration != null && expectedGeneration != appRail.generation) return false
        val renderer = composer ?: return false
        val scene = appRail.scene ?: return false
        if (appContextRef == null || scene.display <= 0) return false
        appRail.expanded = expanded
        updateWidgetRail()
        renderer.setAppRail(true, expanded, railBufferIsFull(scene.display), appRail.generation, GridPages.isCardPage(scene.key))
        true
    }

    private fun railBufferIsFull(display: Int): Boolean {
        val scale = if (display == appHiDisplayId) hiScale else 1f
        return hintDisplaySize(display) == ((streamWidthPx * scale).toInt() to (streamHeightPx * scale).toInt())
    }

    private fun selectGridRail(leavingMap: Boolean = false) {
        val key = GridPages.railKey(dashboardMode, launchSession.widgetPage, mapFullscreen && !leavingMap)
        selectAppRail(gridDisplayId, key)
    }

    private fun selectAppRail(display: Int = -1, key: String? = null): Unit = synchronized(appRailLock) {
        val renderer = composer ?: return
        if (appContextRef == null) return
        val next = if (display > 0 && key != null) ProjectedAppRailState.Scene(display, key) else null
        val previous = appRail.scene
        if (!appRail.select(next)) return
        updateWidgetRail()
        railOwner = next?.let { DrawnRailOwner(appRail.generation, it.display) }
        if (previous != null && previous.display != next?.display) {
            if (previous.display == mapDisplayId) resizeMapDisplay(false)
            else resizeAppDisplay(previous.display, false)
        }
        if (next != null) {
            if (display == mapDisplayId) resizeMapDisplay(true) else resizeAppDisplay(display, true)
        }
        renderer.setAppRail(next != null, appRail.expanded, next != null && railBufferIsFull(display), appRail.generation, GridPages.isCardPage(key))
    }

    /** Keep the application's density while supplying a larger real render target. */
    private fun resizeAppDisplay(display: Int, fullscreen: Boolean) {
        val hi = display == appHiDisplayId
        if (display <= 0 || (!hi && display != appDisplayId)) return
        val scale = if (hi) hiScale else 1f
        val w = ((if (fullscreen) streamWidthPx else appAreaWidth) * scale).toInt()
        val h = ((if (fullscreen) streamHeightPx else appAreaHeight) * scale).toInt()
        if (w <= 0 || h <= 0 || hintDisplaySize(display) == (w to h)) return
        val dpi = if (hi) supersampledAppDpi else nativeAppDpi
        val local = if (hi) appHiDisplay else appDisplay
        if (!resizeVirtualDisplay(display, local, w, h, dpi)) return
        if (hi) {
            appHiDisplayW = w
            appHiDisplayH = h
        } else {
            appDisplayW = w
            appDisplayH = h
        }
        composer?.resizeAppInput(hi, w, h)
        logSink?.invoke("LAUNCHER: 应用屏 resize display=$display → ${w}x$h")
    }

    private fun resizeVirtualDisplay(id: Int, local: VirtualDisplay?, w: Int, h: Int, dpi: Int): Boolean =
        runCatching {
            if (displaysViaService) CarInputClient.service?.resizeDisplay(id, w, h, dpi) == true
            else if (local != null) { local.resize(w, h, dpi); true } else false
        }.getOrDefault(false)

    /** 应用区在输出画面中的矩形（顶部原点）——叠加卡片定位用。 */
    fun appAreaRect(): RectF? {
        if (streamWidthPx <= 0 || streamHeightPx <= 0) return null
        appRailFrame?.let { return RectF(it.contentLeft.toFloat(), it.contentTop.toFloat(), it.contentRight.toFloat(), it.contentBottom.toFloat()) }
        return if (dockAtBottom) {
            RectF(0f, 0f, streamWidthPx.toFloat(), appHeightPx.toFloat())
        } else {
            RectF(dockWidthPx.toFloat(), 0f, streamWidthPx.toFloat(), streamHeightPx.toFloat())
        }
    }

    /** 画布 UI 密度**缩放**（dpi/160；与 dock 屏同一基准：420dpi @ 540 短边）。 */
    fun uiDensity(): Float = ((420f * minOf(streamWidthPx, streamHeightPx) / 540f).coerceIn(120f, 1680f)) / 160f

    /** 指定虚拟屏的逻辑像素尺寸（letterbox 探测缺 mMaxBounds 时的兜底事实源）。 */
    fun hintDisplaySize(displayId: Int): Pair<Int, Int>? =
        when (displayId) {
            appDisplayId -> if (appDisplayW > 0) appDisplayW to appDisplayH else null
            appHiDisplayId -> if (appHiDisplayW > 0) appHiDisplayW to appHiDisplayH else null
            mapDisplayId -> if (mapDisplayW > 0) mapDisplayW to mapDisplayH else null
            else -> null
        }

    /** Use the last successful map resize as a pair, even if a later tile resize failed. */
    internal fun appliedDashboardMapSize(): Pair<Int, Int>? = synchronized(appRailLock) {
        if (mapDisplayId > 0 && dashboardMode && !mapFullscreen) hintDisplaySize(mapDisplayId) else null
    }

    /** 挂/摘合成器上的叠加卡片。 */
    fun setOverlayCard(card: OverlayCard?) {
        composer?.overlayCard = card
    }

    /** 会话上下文（letterbox 重启后复探要用；未 attach 时为 null）。 */
    fun appContext(): Context? = appContextRef

    /** Mirrors the palette actually displayed by the dock, including vehicle night mode. */
    @Volatile internal var appRailDay = false
        private set

    internal fun updateAppRailDay(display: Int, day: Boolean) {
        if (display > 0 && display == dockDisplayId) appRailDay = day
    }

    /**
     * 挂载：建 GL 合成器 → 就绪回调里建两块虚拟屏 → 拉起 Dock/Grid。
     * [encoderSurface] 为编码器输入 Surface；返回是否全部成功。
     */
    @SuppressLint("WrongConstant")
    fun attach(
        context: Context,
        encoderSurface: Surface,
        frameWidth: Int,
        frameHeight: Int,
        densityDpi: Int,
        log: (String) -> Unit,
        independentControllerFocus: Boolean = false,
        viewport: ProjectionArea? = null,
        canContinueStartup: ((String) -> Boolean)? = null,
    ): Boolean {
        detach()
        fun allowed(stage: String) = canContinueStartup?.invoke(stage) != false
        if (!allowed("launcher_attach")) return false
        val totalWidth = viewport?.width ?: frameWidth
        val totalHeight = viewport?.height ?: frameHeight
        DefaultMapPrefs.clearLegacySelection(context)
        val session = LaunchSession(launchGenerations.incrementAndGet(), defaultMapComponent(context) != null,
            controllerShortcuts = independentControllerFocus, mapPackage = DefaultMapPrefs.selectedPackage(context))
        synchronized(navigationStateLock) {
            launchSession = session
            AppOrientationCompat.beginSession()
        }
        // Only the attaching thread may tear down published displays or join the GL thread.
        fun stoppedBefore(stage: String): Boolean {
            if (allowed(stage)) return false
            if (launchSession === session) detach()
            return true
        }
        log("MAP: 中控默认地图=${session.mapPackage} 可用=${session.carMapAvailable}")
        mapDensityDpi = MapDisplayPrefs.densityDpi(context)
        appliedMapDpi = mapDensityDpi
        wideBaiduCruise = MapDisplayPrefs.wideCruise(context)
        log("MAP: 本次地图文字与控件=${MapDisplayPrefs.percent(context)}% density=${mapDensityDpi}dpi")
        // 新会话：「本次会话不再提示」等用户级决定作废
        LetterboxHintController.resetSession()
        val density = densityDpi / 160f
        // dock 栏宽度缩放（「显示」面板 50%–100%，下次连接起效）：厚度像素与 dock 屏
        // 密度**同乘**比例——内容 dp 布局不变、渲染进更少像素，整条 dock（图标/时钟/
        // 文字）等比变窄；只缩厚度不缩密度会让内容溢出或留白。下限 80px 同乘缩放防
        // 极端画布下压没。密度下限 120 防 ROM 拒绝异常密度。
        val dockScale = DockPrefs.widthPercent(context) / 100f
        val thicknessPx =
            (DOCK_WIDTH_DP * density * dockScale)
                .toInt()
                .coerceAtLeast((80 * dockScale).toInt().coerceAtLeast(1))
        val dockDensityDpi = (densityDpi * dockScale).toInt().coerceAtLeast(120)
        // 车机方向决定 dock 位置：横屏 → 左侧竖条；竖屏 → 底部横条（2026-10-11 用户要求）
        dockAtBottom = totalHeight > totalWidth
        streamWidthPx = totalWidth
        streamHeightPx = totalHeight
        val appWidth: Int
        if (dockAtBottom) {
            dockWidthPx = totalWidth
            dockHeightPx = thicknessPx
            appHeightPx = (totalHeight - thicknessPx).coerceAtLeast(200)
            appWidth = totalWidth
        } else {
            dockWidthPx = thicknessPx
            dockHeightPx = totalHeight
            appHeightPx = totalHeight
            appWidth = (totalWidth - thicknessPx).coerceAtLeast(200)
        }
        appAreaWidth = appWidth
        appAreaHeight = appHeightPx
        // 竖屏应用屏密度：窗口逻辑宽度目标 ≈ 手机竖屏宽度（LETTERBOX_TARGET_DP）。
        // 错用 dock 的 densityDpi（随画布分辨率等比、非手机密度）会把窗口压到 ~206dp——文字观感大一倍
        // （2026-10-14 竖屏实测：应用与桌面字号明显偏大的根因）。
        val appPortraitDensity =
            (appWidth / LETTERBOX_TARGET_DP * 160f).toInt().coerceIn(160, 640)
        // 地图屏：按应用区全尺寸创建，分屏/全屏间动态 resize（见 resizeMapDisplay）。
        // tile 尺寸 = SPLIT 绘制矩形，边距统一用契约值 CARD_MARGIN_PX（勿再裸写数字）。
        // 分屏比例由用户拖动把手调整（持久化偏好）；几何推导集中在 [dashSplitGeom]
        // 纯函数（单测钉死四方一致性）。tile 主轴长（横=宽、竖=高）=比例×可用长度。
        dashSplitFraction =
            context
                .getSharedPreferences("settings", Context.MODE_PRIVATE)
                .getFloat(PREF_KEY_DASH_SPLIT, DASH_SPLIT_DEFAULT_FRACTION)
                .let(::clampDashSplitFraction)
        val split = dashSplitGeom(splitMainLen(), dashSplitFraction)
        mapTileWidth = if (dockAtBottom) totalWidth - CARD_MARGIN_PX * 2 else split.tileLen
        mapTileHeight = if (dockAtBottom) split.tileLen else totalHeight - CARD_MARGIN_PX * 2
        dashSplitPos = split.splitCenter
        // 横屏应用屏的密度选择（2026-10-11 实测标定）：
        // 竖屏锁定应用（如头条）在横屏屏上被系统 letterbox 成窄条窗口，窗口逻辑宽度
        // = 屏高px/letterbox宽高比，再由屏幕密度换算 dp。密度偏高 → 窗口只有 ~343dp，
        // 应用呈现「大字大搜索框」的窄屏布局；密度 ~200 → 窗口 ~411dp ≈ 手机宽度，
        // 应用呈现紧凑手机布局（截图验证）。目标：letterbox 窗口 ≈ LETTERBOX_TARGET_DP。
        val landscapeApp = appWidth > appHeightPx && !dockAtBottom
        // 超采样：部分应用（头条实测）按「手机状态栏物理像素」预留顶部区域
        // （28dp@560dpi=98px 原始像素，与显示密度无关），在 540px 高的流里占 18%、
        // 手机上仅 3.5%——无法去除（应用内部绘制），只能靠「渲染更多像素再缩回」
        // 把固定像素的占比压小。×2：98px→49px（9%）；超采样高度上限 1620px。
        val appScaleFactor =
            if (landscapeApp) {
                minOf(APP_SUPERSAMPLE, SUPERSAMPLE_MAX_HEIGHT.toFloat() / appHeightPx)
            } else {
                1f
            }
        val appHiWidth = (appWidth * appScaleFactor).toInt()
        val appHiHeight = (appHeightPx * appScaleFactor).toInt()
        this.hiScale = appScaleFactor
        val appHiDensity =
            if (landscapeApp) {
                val letterboxWindowPx = appHiHeight / LETTERBOX_ASPECT_RATIO
                (letterboxWindowPx / LETTERBOX_TARGET_DP * 160f).toInt().coerceIn(180, 640)
            } else {
                appPortraitDensity
            }
        // 原生应用屏密度：与超采样屏保持**相同逻辑尺寸**（应用布局不受所在屏影响，
        // 超采样只是渲染分辨率差异）。横屏：原生 1034×540 @~200dpi = 827×432dp，
        // 与超采样屏（1551×810 @301dpi）的 824×431dp 等值；竖屏车机：直接用流密度。
        val appNativeDensity =
            if (landscapeApp) {
                val hiLogicalHeightDp = appHiHeight * 160f / appHiDensity
                (appHeightPx * 160f / hiLogicalHeightDp).toInt().coerceIn(160, 640)
            } else {
                appPortraitDensity
            }

        // 等待 Shizuku UserService 绑定（受信虚拟屏需要 shell 权限创建）
        var svc = CarInputClient.service
        if (svc == null &&
            ShizukuGate
                .state(context) ==
            ShizukuGate.State.READY
        ) {
            val deadline = SystemClock.uptimeMillis() + 2_500L
            while (svc == null && SystemClock.uptimeMillis() < deadline) {
                if (stoppedBefore("wait_display_service")) return false
                CarInputClient
                    .ensure(context)
                Thread.sleep(150)
                svc = CarInputClient.service
            }
        }
        val useTrusted = svc != null
        if (stoppedBefore("start_composer")) return false
        log("LAUNCHER: 虚拟屏模式=${if (useTrusted) "受信屏(shell)" else "应用屏(回退)"}")

        nativeAppDpi = appNativeDensity
        supersampledAppDpi = appHiDensity
        val composer = DualDisplayComposer(encoderSurface, frameWidth, frameHeight, dockAtBottom, appNativeDensity, viewport)
        composer.targetFps = CarPictures.runningFps() ?: DisplayPrefs.baseFps(context)
        this.composer = composer
        val displaysCreated = arrayOf(false)
        composer.onSurfacesReady = surfaces@{ dockSurface, appSurface, appHiSurface, mapSurface ->
            if (!allowed("display_surfaces")) return@surfaces
            // 优先：Shizuku shell 创建受信虚拟屏（VIRTUAL_DISPLAY_FLAG_TRUSTED）——
            // 允许第三方应用的新任务落在该屏；解决「应用内跳转的任务被重定向到手机主屏」。
            var viaService = false
            if (useTrusted) {
                runCatching {
                    // 残留清理：进程重启/上轮会话遗留的同名虚拟屏不释放会一直占位
                    // （新宽度/新 surface 不生效——2026-10-11 dock 改宽后视觉无变化的根因）
                    val dm = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
                    dm.displays
                        .filter {
                            it.name == "CarPlayDock" ||
                                it.name == "CarPlayApp" ||
                                it.name == "CarPlayAppHi" ||
                                it.name == "CarPlayMap"
                        }.forEach { stale ->
                            runCatching { svc!!.releaseDisplay(stale.displayId) }
                                .onSuccess { log("LAUNCHER: 已释放残留虚拟屏 ${stale.name}#${stale.displayId}") }
                        }
                    Thread.sleep(150) // 等系统完成注销
                    if (!allowed("trusted_dock")) return@surfaces
                    fun interactive(name: String, width: Int, height: Int, dpi: Int, surface: android.view.Surface): Int {
                        // A skipped mandatory display follows the existing partial-allocation cleanup.
                        if (!allowed("trusted_display")) return -1
                        if (independentControllerFocus && android.os.Build.VERSION.SDK_INT >= 34) {
                            val id = runCatching { svc!!.createControllerDisplay(name, width, height, dpi, surface) }.getOrDefault(-1)
                            if (id > 0) return id
                            log("ROTARY: $name 独立焦点不可用，使用原虚拟屏参数")
                        }
                        return svc!!.createDisplay(name, width, height, dpi, surface, true)
                    }
                    // dock 屏不声明受信：只承载自有 DockActivity，杜绝第三方任务逃逸上来
                    val dockId =
                        svc!!.createDisplay(
                            "CarPlayDock",
                            dockWidthPx,
                            dockHeightPx,
                            dockDensityDpi,
                            dockSurface,
                            false,
                        )
                    val appId =
                        interactive(
                            "CarPlayApp",
                            appWidth,
                            appHeightPx,
                            appNativeDensity,
                            appSurface,
                        )
                    // 超采样屏（竖屏车机无、应用侧回退时也无）
                    val appHiId =
                        if (appHiSurface != null) {
                            interactive(
                                "CarPlayAppHi",
                                appHiWidth,
                                appHiHeight,
                                appHiDensity,
                                appHiSurface,
                            )
                        } else {
                            -1
                        }
                    // 地图屏（横竖屏都创建；按应用区全尺寸创建，分屏/全屏间动态 resize）
                    val mapId =
                        if (mapSurface != null) {
                            interactive(
                                "CarPlayMap",
                                appWidth,
                                appHeightPx,
                                mapDensityDpi,
                                mapSurface,
                            )
                        } else {
                            -1
                        }
                    val reportDisplayFailures = allowed("trusted_displays_ready")
                    if (dockId >= 0 && appId >= 0) {
                        dockDisplayId = dockId
                        appDisplayId = appId
                        appDisplayW = appWidth
                        appDisplayH = appHeightPx
                        if (appHiId >= 0) {
                            appHiDisplayId = appHiId
                            appHiDisplayW = appHiWidth
                            appHiDisplayH = appHiHeight
                        } else if (appHiSurface != null && reportDisplayFailures) {
                            log("LAUNCHER: 超采样屏创建失败——本次会话全部走原生屏")
                        }
                        if (mapId >= 0) {
                            mapDisplayId = mapId
                            // 创建尺寸=应用区全尺寸（resizeMapDisplay 的幂等基线）
                            mapDisplayW = appWidth
                            mapDisplayH = appHeightPx
                        } else if (mapSurface != null && reportDisplayFailures) {
                            log("LAUNCHER: 地图屏创建失败——仪表盘无地图 tile")
                        }
                        viaService = true
                    } else {
                        // 逐屏留痕：EMUI 等 ROM 对 shell 侧 createVirtualDisplay 是**静默
                        // 返回 null**（不抛异常）——整体回退时不打这条，日志里只剩
                        // 「回退」两个字，无法判断是哪块屏被拒（华为 Mate30Pro/EMUI12
                        // 2026-10-20 实测定位）
                        if (dockId < 0 && reportDisplayFailures) {
                            log("LAUNCHER: 受信屏 CarPlayDock 创建失败（createVirtualDisplay 返回 null——ROM 限制 shell 侧虚拟屏？）")
                        }
                        if (appId < 0 && reportDisplayFailures) {
                            log("LAUNCHER: 受信屏 CarPlayApp 创建失败（同上）")
                        }
                        // 半成功：释放已建的
                        if (dockId >= 0) runCatching { svc!!.releaseDisplay(dockId) }
                        if (appId >= 0) runCatching { svc!!.releaseDisplay(appId) }
                        if (appHiId >= 0) runCatching { svc!!.releaseDisplay(appHiId) }
                        if (mapId >= 0) runCatching { svc!!.releaseDisplay(mapId) }
                    }
                }.onFailure { log("LAUNCHER: 受信屏创建异常 ${it.message}") }
            }
            if (viaService) {
                displaysViaService = true
                if (!allowed("trusted_displays_ready")) return@surfaces
                log(
                    "LAUNCHER: 三屏创建(受信) dock=$dockDisplayId(${dockWidthPx}px) " +
                        "app=$appDisplayId(${appWidth}x$appHeightPx @${appNativeDensity}dpi) " +
                        "appHi=$appHiDisplayId(${appHiWidth}x$appHiHeight @${appHiDensity}dpi scale=x$appScaleFactor)",
                )
                // 会话建立：为「强制应用横屏」名单内的应用逐个写入兼容覆盖
                // （会话结束/断开时由 SessionController 统一复原，见 retireSession/onEnded）。
                // 异步：6 个应用 × 2 次 am compat ≈1.6s，此前同步跑在虚拟屏 attach 里，
                // 直接推迟首帧（2026-10-18 实测）。
                AppOrientationCompat.applyAllAsync(context, log)
                // 音乐卡数据源前置：会话建立是「Shizuku 一定可用」的可靠时机，
                // 补一次通知使用权（幂等；已授权直接返回）。
                // 覆盖「App 启动时 Shizuku 未就绪、之后才就绪」的整条路径。
                Bg.run("notification-access-session") {
                    NotificationAccess.ensureGranted(context.applicationContext, log)
                }
                // 覆盖写入是异步的（probe 内部会 awaitPending 等它排空）；
                // 应用若已在运行且此前被当成竖窗恢复，这里就能发现并给出提示。
                LetterboxHintController.scheduleProbe(context, "会话建立")
            } else {
                // 回退：应用侧 PUBLIC 屏（应用内跳转任务会逃逸到手机主屏，尽量可用的降级形态）
                if (!allowed("public_dock")) return@surfaces
                val dm = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
                // Keep all car activities off the handset when the public projection displays are removed.
                val displayFlags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or CAR_DISPLAY_CONTENT_FLAGS
                dockDisplay =
                    dm.createVirtualDisplay(
                        "CarPlayDock",
                        dockWidthPx,
                        dockHeightPx,
                        dockDensityDpi,
                        dockSurface,
                        displayFlags,
                        null,
                        null,
                    )
                if (!allowed("public_app")) return@surfaces
                appDisplay =
                    dm.createVirtualDisplay(
                        "CarPlayApp",
                        appWidth,
                        appHeightPx,
                        appNativeDensity,
                        appSurface,
                        displayFlags,
                        null,
                        null,
                    )
                if (appHiSurface != null) {
                    if (!allowed("public_app_hi")) return@surfaces
                    appHiDisplay =
                        dm.createVirtualDisplay(
                            "CarPlayAppHi",
                            appHiWidth,
                            appHiHeight,
                            appHiDensity,
                            appHiSurface,
                            displayFlags,
                            null,
                            null,
                        )
                    appHiDisplayId = appHiDisplay?.display?.displayId ?: -1
                    appHiDisplayW = appHiWidth
                    appHiDisplayH = appHiHeight
                }
                // 地图屏同样建（应用侧 PUBLIC）：地图启动走 shell `am start --display`，
                // 不需要受信；resize 用应用侧公开 API（见 resizeMapDisplay）。
                // 回退形态曾完全不建地图屏——受信创建在 EMUI12 上静默失败后，仪表盘
                // 就永远没有地图 tile（2026-10-20 华为 Mate30Pro 实测）。
                if (mapSurface != null) {
                    if (!allowed("public_map")) return@surfaces
                    mapDisplay =
                        dm.createVirtualDisplay(
                            "CarPlayMap",
                            appWidth,
                            appHeightPx,
                            mapDensityDpi,
                            mapSurface,
                            displayFlags,
                            null,
                            null,
                        )
                    val fallbackMapId = mapDisplay?.display?.displayId ?: -1
                    if (fallbackMapId >= 0) {
                        mapDisplayId = fallbackMapId
                        mapDisplayW = appWidth
                        mapDisplayH = appHeightPx
                    } else {
                        log("LAUNCHER: 地图屏（回退）创建失败——仪表盘无地图 tile")
                    }
                }
                dockDisplayId = dockDisplay?.display?.displayId ?: -1
                appDisplayId = appDisplay?.display?.displayId ?: -1
                appDisplayW = appWidth
                appDisplayH = appHeightPx
                log(
                    "LAUNCHER: 三屏创建(回退) dock=$dockDisplayId(${dockWidthPx}px) " +
                        "app=$appDisplayId(${appWidth}x$appHeightPx @${appNativeDensity}dpi) " +
                        "appHi=$appHiDisplayId(${appHiWidth}x$appHiHeight @${appHiDensity}dpi scale=x$appScaleFactor) " +
                        "map=$mapDisplayId(${mapDisplayW}x$mapDisplayH)——受信屏不可用，已回退应用侧 PUBLIC 屏",
                )
            }
            displaysCreated[0] = dockDisplayId >= 0 && appDisplayId >= 0
        }
        return try {
            composer.start(
                dockWidthPx,
                dockHeightPx,
                appWidth,
                appHeightPx,
                if (landscapeApp) appHiWidth else 0,
                if (landscapeApp) appHiHeight else 0,
                appWidth,
                appHeightPx,
            )
            if (stoppedBefore("display_setup")) return false
            // 分屏把手位置推给合成器（覆盖默认中线公式；拖动时 previewDashSplit 持续更新）
            composer.setTileEdgeOverride(dashSplitPos - DASH_GAP_PX / 2f)
            if (!displaysCreated[0]) {
                log("LAUNCHER: 虚拟屏创建失败")
                detach()
                return false
            }
            // 应用屏方向策略：**忽略应用请求的方向**，虚拟屏保持创建时的形态。
            // 竖屏应用（头条等）在横屏车机上会请求 portrait，系统若照办会把整个
            // 虚拟屏旋转（dumpsys 里 rotation 0→3、逻辑尺寸 2251×1152→1152×2251），
            // 而合成器按整幅映射、触摸按未旋转坐标换算 —— 表现为「分辨率变了 +
            // 点击漂移、点不到目标」，退回桌面也仍是旋转态（2026-10-18 实测）。
            // 缩在 letterbox 里（见下方 aspectRatio）才是车机该有的形态。
            applyIgnoreOrientationRequest(appDisplayId, appHiDisplayId, mapDisplayId)
            if (stoppedBefore("letterbox_setup")) return false
            // 放宽竖屏应用的 letterbox 窗口（默认窄条 → 手机宽度）；断开时还原（detach）
            Shell.exec("cmd window set-letterbox-style --aspectRatio $LETTERBOX_ASPECT_RATIO")
            log(
                "LAUNCHER: letterbox 宽高比=$LETTERBOX_ASPECT_RATIO " +
                    "appDensity=${appNativeDensity}dpi appHiDensity=${appHiDensity}dpi",
            )
            // 自启组件必须写成「applicationId/绝对类名」：`am -n` 只认带斜杠的规范，
            // 且相对类名按 applicationId 展开——.rd 调试包（applicationId 后缀）下
            // `pkg/.launcher.DockActivity` 会指向不存在的类、纯类名直接被拒
            // （Bad component name），两种写法都让 dock/grid 启动失败、车机黑屏
            // 0fps（2026-10-21 .rd 包实测）。绝对类名取自 Class 引用，随重构自动跟随。
            val selfPkg = context.packageName
            gridDisplayId = if (appHiDisplayId >= 0) appHiDisplayId else appDisplayId
            composer.requestActiveApp(appHiDisplayId >= 0)
            if (stoppedBefore("dock_activity")) return false
            val dockOk = startOn(dockDisplayId, "$selfPkg/${DockActivity::class.java.name}")
            if (stoppedBefore("grid_activity")) return false
            val gridOk = startOn(gridDisplayId, "$selfPkg/${GridActivity::class.java.name}")
            if (stoppedBefore("publish_desktop")) return false
            synchronized(navigationStateLock) {
                if (launchSession !== session) return false
                if (dockOk && gridOk) ProjectionAppMobileData.start(context.applicationContext, session.generation)
                appContextRef = context.applicationContext
            }
            if (dashboardMode || widgetMode) selectGridRail()
            log("LAUNCHER: dock=$dockOk grid=$gridOk gridDisplay=$gridDisplayId")
            startShizukuHealer()
            // 暗幕组件就绪（常亮+暗幕功能；主界面开关控制启停）
            ScreenDimmer
                .attach(context)
            if (dockOk && gridOk) VoiceCarMap.observePhone(context, session.generation, log)
            dockOk && gridOk
        } catch (error: IllegalStateException) {
            log("LAUNCHER: GL 合成器启动失败 - ${error.message}")
            detach()
            false
        }
    }

    /** 受信屏标记：true 时虚拟屏由 shell UserService 持有，须经服务释放。 */
    @Volatile
    private var displaysViaService = false

    @Volatile internal var outputSuspended = false
        private set

    internal fun suspendProjection(): Boolean {
        if (outputSuspended || appDisplayId <= 0 || dockDisplayId <= 0) return false
        // Shortcut pages own request callbacks on the old transport. Rebuild them instead.
        val revision = presentationRevision()
        if (mediaLanding?.request == revision || mediaShortcut?.presentation == revision ||
            settingsShortcut?.presentation == revision || composer?.suspendOutput() != true) return false
        if (!presentationRequests.compareAndSet(revision, revision + 1)) return false
        outputSuspended = true
        shortcutGate.reset()
        settingsShortcut = null
        mediaShortcut = null
        mediaLanding = null
        return true
    }

    internal fun resumeProjection(context: Context, generation: Long, surface: Surface): Boolean {
        if (!outputSuspended || !isCurrentSession(generation) ||
            launchSession.mapPackage != DefaultMapPrefs.selectedPackage(context)) return false
        if (displaysViaService && CarInputClient.service?.asBinder()?.isBinderAlive != true) return false
        val manager = context.getSystemService(android.hardware.display.DisplayManager::class.java) ?: return false
        if (appDisplayId <= 0 || dockDisplayId <= 0 ||
            listOf(dockDisplayId, appDisplayId, appHiDisplayId, mapDisplayId).any {
                it >= 0 && manager.getDisplay(it)?.isValid != true
            }) return false
        if (composer?.resumeOutput(surface) != true) return false
        outputSuspended = false
        composer?.targetFps = CarPictures.runningFps() ?: DisplayPrefs.baseFps(context)
        ProjectionAppMobileData.recheck(generation)
        // If the disconnect interrupted the asynchronous first map launch, re-evaluate that tile once.
        val revision = presentationRevision()
        mediaUi.post {
            if (isCurrentSession(generation) && !outputSuspended && presentationRevision() == revision &&
                dashboardMode && !mapFullscreen) syncGridPage(GridPages.DASHBOARD)
        }
        return true
    }

    fun detach() {
        synchronized(navigationStateLock) {
            appContextRef?.let { ProjectionAppMobileData.stop(it, launchSession.generation) }
            shortcutGate.reset()
            settingsShortcut = null
            mediaShortcut = null
            mediaLanding = null
            AppOrientationCompat.endSession()
            // 先使排队操作失效，并让实时切换立即看到连接结束。
            launchSession = LaunchSession(launchGenerations.incrementAndGet())
            appContextRef = null
            outputSuspended = false
        }
        synchronized(appRailLock) {
            appRail.select(null)
            updateWidgetRail()
            railOwner = null
        }
        io.github.shaonialife.cardeck.media.OnlineLyrics.onProjectionEnded()
        LauncherActivityTracker.finishCaptured()
        ScreenDimmer
            .detach()
        // 还原方向策略（false = 跟随应用请求，系统默认）。
        //
        // **必须异步且不读回**：detach 由 disconnect() 在 UI 线程触发，而这里的每一次
        // `Shell.exec` 都是 Shizuku newProcess + 进程等待（单条 100ms 量级、异常时可达
        // 数秒超时）。三块屏 × (set+get) = 6 次往返足以触发 ANR（2026-10-18 实测：
        // 手动断开后连续弹出「应用无响应」）。改为一次性投递到后台，不再读回——
        // 这里是**清理**路径，失败也只是残留一个方向策略，不影响会话正确性；
        // 建立路径（applyIgnoreOrientationRequest）才需要读回校验。
        //
        // 执行时机：投递后立即释放虚拟屏，但后台任务与释放是并发的——为保证命令
        // 命中的是**尚存活的 displayId**，这里先同步取好 id 字符串并在投递时即排队；
        // 若已被释放（id 失效）命令只会报错，不影响后续会话（下轮创建时会重新设置）。
        val orientationIds = intArrayOf(appDisplayId, appHiDisplayId, mapDisplayId).filter { it >= 0 }
        if (orientationIds.isNotEmpty()) {
            Bg.run("orientation-cleanup") {
                orientationIds.forEach { runCatching { setIgnoreOrientationRequest(it, false, verify = false) } }
            }
        }
        if (displaysViaService) {
            val svc = CarInputClient.service
            if (svc != null) {
                if (dockDisplayId >= 0) runCatching { svc.releaseDisplay(dockDisplayId) }
                if (appDisplayId >= 0) runCatching { svc.releaseDisplay(appDisplayId) }
                if (appHiDisplayId >= 0) runCatching { svc.releaseDisplay(appHiDisplayId) }
                // 地图屏同样由 shell 持有：不释放会在断开后残留（重装后由启动检测兜底发现）
                if (mapDisplayId >= 0) runCatching { svc.releaseDisplay(mapDisplayId) }
            }
            displaysViaService = false
        }
        appContextRef = null
        watchdogActive = false
        // 还原 letterbox 宽高比为系统默认（不把会话调参留在系统里）
        runCatching {
            Shell
                .exec("cmd window reset-letterbox-style aspectRatio")
        }
        runCatching { composer?.stop() }
        composer = null
        runCatching { dockDisplay?.release() }
        dockDisplay = null
        runCatching { appDisplay?.release() }
        appDisplay = null
        runCatching { appHiDisplay?.release() }
        appHiDisplay = null
        runCatching { mapDisplay?.release() }
        mapDisplay = null
        dockDisplayId = -1
        appDisplayId = -1
        appHiDisplayId = -1
        gridDisplayId = -1
        mapDisplayId = -1
        mapTileWidth = 0
        mapTileHeight = 0
        dashSplitPos = -1f
        mapDisplayW = 0
        mapDisplayH = 0
        appDisplayW = 0
        appDisplayH = 0
        appHiDisplayW = 0
        appHiDisplayH = 0
        appAreaWidth = 0
        appAreaHeight = 0
        mapFullscreen = false
        // 提示卡片属于会话状态：拆屏时一并清掉（合成器已停，卡片纹理随 GL 上下文销毁）
        LetterboxHintController.clear()
        if (dashboardMode) {
            dashboardMode = false
            notifyDashboard()
        }
        dockWidthPx = 0
        dockHeightPx = 0
        appHeightPx = 0
        dockAtBottom = false
        hiScale = 1f
        streamWidthPx = 0
        streamHeightPx = 0
    }

    private fun startOn(
        displayId: Int,
        component: String,
    ): Boolean {
        if (displayId < 0) return false
        val result =
            Shell.exec(
                "am start -n $component --display $displayId --windowingMode 1",
                timeoutMs = 8000,
            )
        return result.ok && result.output.contains("Starting:", ignoreCase = true)
    }

    /** 回桌面：GridActivity 任务带回前台（后台应用保留）；合成器切回桌面所在屏。
     *
     *  shell 启动必须异步：调用方（dock 回桌面/桌面 pager 落定）都在主线程，
     *  同步等 shell 最坏 8s 超时足以 ANR（2026-10-21 实测触发主线程调用告警）。 */
    fun goGrid(allowed: () -> Boolean = { true }) {
        val session = launchSession
        val presentation = presentationRequests.get()
        val grid = if (gridDisplayId >= 0) gridDisplayId else appDisplayId
        val pkg = appContextRef?.packageName ?: return
        if (!allowed()) return
        selectGridRail()
        Bg.run("go-grid") {
            if (!allowed() || launchSession !== session || presentationRequests.get() != presentation ||
                (grid != gridDisplayId && grid != appDisplayId)
            ) return@run
            if (!startOn(grid, "$pkg/${GridActivity::class.java.name}")) Log.w(TAG, "回桌面失败")
        }
        composer?.requestActiveApp(appHiDisplayId >= 0 && grid == appHiDisplayId)
        // 桌面上的提示没有意义（顶层不是第三方应用），直接收起
        LetterboxHintController.clear()
    }

    // ---- 仪表盘（分屏）与 home 键模式循环 ----
    //
    // home 键语义（用户定义）：应用 → 仪表盘；桌面 → 仪表盘；仪表盘 → 桌面。
    // 仪表盘 = 应用区左半为地图 tile（地图屏 resize 至 tile 尺寸）、右半为
    // GridActivity 的音乐卡；地图任务常驻地图屏，全屏 ⇄ 分屏只 resize 不迁移，
    // 导航等应用状态不丢。

    /**
     * dock 的 ⌂ 键：模式循环（仪表盘 ⇄ 桌面；应用/全屏地图 → 仪表盘）。
     * 注意必须先复位 mapFullscreen——路由闸门依赖它，漏复位会把桌面触摸
     * 继续送进已隐藏的地图屏（实测：桌面无法点击而日志注入成功的根因）。
     */
    fun onHomePressed() {
        presentationRequests.incrementAndGet()
        if (mapFullscreen || !dashboardMode) showDashboard() else showDesktop()
    }

    /** 进入仪表盘：地图屏缩回 tile、默认地图占屏（缺则启动）、桌面切分屏布局。 */
    fun showDashboard() {
        syncDashboard(true)
        goGrid()
        composer?.requestActiveApp(appHiDisplayId >= 0 && gridDisplayId == appHiDisplayId)
        logSink?.invoke("LAUNCHER: 仪表盘模式（地图 tile + 音乐卡）")
    }

    /**
     * 仪表盘模式唯一对账口：置 dashboardMode → 通知（dock 图标/GridActivity pager）
     * → 进入时补地图任务并切 SPLIT，退出时隐藏 tile。
     * pager 滑动时只预览 tile 位移，落定后用 syncGridPage 同步实际页码。
     */
    fun syncDashboard(dashboard: Boolean) = syncGridPage(if (dashboard) GridPages.DASHBOARD else GridPages.APPS)

    internal fun syncGridPage(position: Int) {
        val dashboard = position == GridPages.DASHBOARD
        val widgets = position == GridPages.WIDGETS
        val session = launchSession
        val leaveFullscreen = dashboard && mapFullscreen
        val changed = dashboardMode != dashboard || session.widgetPage != widgets
        if (changed || leaveFullscreen) presentationRequests.incrementAndGet()
        val presentation = presentationRequests.get()
        session.widgetPage = widgets
        dashboardMode = dashboard
        if (leaveFullscreen) mapFullscreen = false
        if (dashboard || widgets || changed) selectGridRail()
        if (changed) notifyDashboard()
        if (leaveFullscreen) {
            notifyMapLayout()
            LetterboxHintController.clear()
        }
        if (!dashboard || !session.carMapAvailable) {
            composer?.setTileLayout(DualDisplayComposer.TileLayout.HIDDEN)
            return
        }
        val targetDisplay = mapDisplayId
        val targetComposer = composer ?: return
        fun current() = launchSession === session && presentationRequests.get() == presentation &&
            mapDisplayId == targetDisplay && composer === targetComposer && dashboardMode && !mapFullscreen

        // Restore the already-buffered tile immediately. Neither the pager settling nor a
        // slow activity dump should leave the map hidden while the music card is visible.
        if (!current()) return
        setTileSlide(0f)
        targetComposer.setTileLayout(DualDisplayComposer.TileLayout.SPLIT)
        if (targetDisplay <= 0 || !session.dashboardMapRequests.claim(presentation)) return
        Bg.run("dashboard-enter") {
            if (current()) ensureMapTask(session, presentation)
            if (current()) {
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                    if (current()) logSink?.invoke("MAP: 首页地图 display=$targetDisplay ${targetComposer.dashboardMapStatus()}")
                }, 1000)
            }
        }
    }

    /** 滑动预览：仅切 tile 可见（不动 dashboardMode/监听），落定后由 syncDashboard 对账。 */
    fun showMapTile() {
        composer?.setTileLayout(
            if (launchSession.carMapAvailable) DualDisplayComposer.TileLayout.SPLIT else DualDisplayComposer.TileLayout.HIDDEN,
        )
    }

    /** 回普通桌面：隐藏地图层并退出仪表盘，桌面恢复全宽图标网格（地图任务保留）。 */
    fun showDesktop() {
        syncDashboard(false)
        goGrid()
        logSink?.invoke("LAUNCHER: 桌面模式（图标网格）")
    }

    /** Direct dock destination from any projected page, including a full-screen map. */
    internal fun openControllerAppList(allowed: () -> Boolean) {
        if (!allowed()) return
        presentationRequests.incrementAndGet()
        if (mapFullscreen) {
            mapFullscreen = false
            notifyMapLayout()
        }
        syncDashboard(false)
        goGrid(allowed)
        logSink?.invoke("ROTARY: 打开车机应用列表")
    }

    /**
     * 地图屏全屏 ⇄ 分屏：动态 resize 地图屏到目标尺寸（全屏=应用区、分屏=tile 显示尺寸），
     * 屏上地图应用由系统派发配置变更并 relayout（任务不迁移，导航等状态天然连续）。
     * 合成器同步切换布局：resize 后地图屏内容即目标区域内容，整幅映射、不再裁剪采样。
     */
    fun setMapFullscreen(fullscreen: Boolean) = setMapFullscreen(fullscreen, invalidateRequest = true)

    private fun setMapFullscreen(fullscreen: Boolean, invalidateRequest: Boolean) {
        if (fullscreen && !launchSession.carMapAvailable) return
        if (mapDisplayId <= 0) return
        if (fullscreen) {
            selectAppRail(mapDisplayId, launchSession.mapPackage)
        } else if (mapFullscreen) {
            selectGridRail(leavingMap = true)
        }
        if (mapFullscreen == fullscreen) {
            // Switching between full-screen map tasks does not otherwise cause a resize.
            if (fullscreen && appliedMapDpi != launchSession.baiduKeyboardLayout.density(mapDensityDpi, presentationRevision())) {
                resizeMapDisplay(true)
            }
            return
        }
        val session = launchSession
        val presentation = if (invalidateRequest) presentationRequests.incrementAndGet() else presentationRequests.get()
        mapFullscreen = fullscreen
        resizeMapDisplay(fullscreen)
        if (launchSession !== session || presentationRequests.get() != presentation) return
        composer?.setTileLayout(
            if (fullscreen) {
                DualDisplayComposer.TileLayout.FULLSCREEN
            } else {
                if (session.carMapAvailable) DualDisplayComposer.TileLayout.SPLIT else DualDisplayComposer.TileLayout.HIDDEN
            },
        )
        notifyMapLayout()
        logSink?.invoke("LAUNCHER: 地图屏 ${if (fullscreen) "全屏" else "分屏"}")
        // 地图屏 resize 后 letterbox 内外框变了：全屏时重探，分屏 tile 太小不提示
        if (fullscreen) {
            appContextRef?.let {
                // resize 已生效，目标就是地图屏（不必等合成器切布局）
                LetterboxHintController.scheduleProbe(it, "地图全屏", displayIdHint = mapDisplayId)
            }
        } else {
            LetterboxHintController.clear()
        }
    }

    /**
     * 拖动中预览分屏位置：**只改合成器绘制矩形**（地图纹理整幅拉伸渲染，不动
     * buffer、不动虚拟屏）——拖动流畅、不触发地图应用配置变更。松手才
     * [commitDashSplit] 真实 resize。
     *
     * @param streamPos 把手中心（流像素，顶部原点；横屏 x / 竖屏 y），内部钳制
     */
    fun previewDashSplit(streamPos: Float) {
        val clamped = clampDashSplitStream(streamPos) ?: return
        composer?.setTileEdgeOverride(clamped - DASH_GAP_PX / 2f)
    }

    /**
     * 松手落定：钳制 → 更新把手位置与 tile 派生尺寸 → 真实 resize 地图屏（含
     * 消费端 buffer 同步）→ 持久化比例 → 通知（音乐卡壁纸切片重切）。
     *
     * @return 钳制后的把手中心（流像素）——UI 据此校正 margin，防显示与状态漂移
     */
    fun commitDashSplit(streamPos: Float): Float {
        val clamped = clampDashSplitStream(streamPos) ?: return dashSplitPos
        val geom =
            dashSplitGeom(
                splitMainLen(),
                (clamped - CARD_MARGIN_PX - DASH_GAP_PX / 2f) / splitUsableLen(),
            )
        dashSplitPos = clamped
        dashSplitFraction = geom.fraction
        if (dockAtBottom) mapTileHeight = geom.tileLen else mapTileWidth = geom.tileLen
        composer?.setTileEdgeOverride(clamped - DASH_GAP_PX / 2f)
        if (!mapFullscreen) resizeMapDisplay(false)
        notifyMapLayout()
        appContextRef
            ?.getSharedPreferences("settings", Context.MODE_PRIVATE)
            ?.edit()
            ?.putFloat(PREF_KEY_DASH_SPLIT, dashSplitFraction)
            ?.apply()
        logSink?.invoke(
            "LAUNCHER: 仪表盘分屏落定 ${if (dockAtBottom) "地图高" else "地图宽"}=" +
                "${if (dockAtBottom) mapTileHeight else mapTileWidth}px（比例 " +
                String.format("%.2f", dashSplitFraction) + "）",
        )
        return clamped
    }

    /** 当前把手中心换算到应用屏像素（GridActivity 布局用；未 attach 返回 -1）。 */
    fun dashSplitScreenPos(): Float = if (dashSplitPos < 0) -1f else dashSplitPos * gridScale()

    /** 把手中心·应用屏像素（应用区坐标系，已扣 dock 偏移；把手 DOWN 起点，<0=未 attach）。 */
    fun dashHandleCenterScreen(): Float = if (dashSplitPos < 0) -1f else dashSplitPos * gridScale()

    /** 音乐卡内容侧起始·应用屏像素（横=左缘、竖=顶缘；<0=未 attach）。 */
    fun dashMusicStartScreen(): Int =
        if (dashSplitPos < 0) {
            -1
        } else {
            ((dashSplitPos + DASH_GAP_PX / 2f) * gridScale()).toInt()
        }

    /** [previewDashSplit] 的应用屏像素入参版（把手拖动直调，内部换回流像素）。 */
    fun previewDashSplitScreen(centerScreen: Float) {
        previewDashSplit(centerScreen / gridScale().coerceAtLeast(1e-6f))
    }

    /** [commitDashSplit] 的应用屏像素入参版；返回钳制后的把手中心（应用屏像素）。 */
    fun commitDashSplitScreen(centerScreen: Float): Float =
        commitDashSplit(centerScreen / gridScale().coerceAtLeast(1e-6f)) * gridScale()

    /**
     * 触点是否落在分屏把手条内（流像素坐标）——TouchRouter 粘性路由判定用：
     * 按下命中即整条触摸流固定路由应用屏（拖动中把手落后手指、坐标越界也不改投，
     * 否则跨屏重注会掐断拖拽并误触地图，2026-10-21 方案评审定谳）。
     */
    fun dashHandleHit(
        x: Float,
        y: Float,
    ): Boolean {
        if (dashSplitPos < 0 || !dashboardMode || mapFullscreen) return false
        val half = DASH_HANDLE_TOUCH_PX / 2f
        return if (dockAtBottom) {
            y in dashSplitPos - half..dashSplitPos + half
        } else {
            x in dashSplitPos - half..dashSplitPos + half
        }
    }

    /** 主轴可用长度 = 应用区主轴 − 两端边距 − 中缝宽（与 dashSplitGeom 同式）。 */
    private fun splitUsableLen(): Int = splitMainLen() - CARD_MARGIN_PX * 2 - DASH_GAP_PX.toInt()

    /**
     * 钳制流坐标把手中心；未 attach 返回 null。
     * 边界必须按**比例钳制域**（20%~80%）换算——按 [边距, 边距+可用] 钳等于允许
     * 比例 [0,1]，卡片能被拉成一条线（2026-10-22 用户实测「拉到 0」根因）。
     */
    private fun clampDashSplitStream(streamPos: Float): Float? {
        val usable = splitUsableLen()
        if (usable <= 0) return null
        val base = CARD_MARGIN_PX + DASH_GAP_PX / 2f
        val min = base + DASH_SPLIT_MIN_FRACTION * usable
        val max = base + DASH_SPLIT_MAX_FRACTION * usable
        return streamPos.coerceIn(min, max)
    }

    /**
     * resize 地图屏到目标布局尺寸（幂等：尺寸未变不调——每次 resize 都会触发屏上
     * 应用的配置变更/重布局，能免则免）。Shizuku 未绑定或调用失败时保持现尺寸，
     * 合成器整幅映射依旧成立（只是地图 UI 密度与可视区域暂不匹配）。
     */
    private fun resizeMapDisplay(fullscreen: Boolean): Unit = synchronized(appRailLock) {
        val session = launchSession
        val id = mapDisplayId
        if (id < 0) return
        val w = if (fullscreen) streamWidthPx else mapTileWidth
        val h = if (fullscreen) streamHeightPx else mapTileHeight
        val dpi = if (!fullscreen && !dockAtBottom && wideBaiduCruise && session.baiduAutoTile
        ) MapUiScale.baiduTileDensity(mapDensityDpi, w, h)
        else if (fullscreen) session.baiduKeyboardLayout.density(mapDensityDpi, presentationRevision()) else mapDensityDpi
        if (w <= 0 || h <= 0 || (w == mapDisplayW && h == mapDisplayH && dpi == appliedMapDpi)) return
        runCatching {
            val applied = resizeVirtualDisplay(id, mapDisplay, w, h, dpi)
            if (applied && launchSession === session && mapDisplayId == id) {
                mapDisplayW = w
                mapDisplayH = h
                appliedMapDpi = dpi
                // 消费端 buffer 尺寸必须同步——否则新尺寸内容画进旧 buffer 左上区域
                // （tile 内容偏左、宽度只剩比例值、右侧全黑）
                composer?.resizeMapInput(w, h)
                if (appRail.scene?.display == id && fullscreen) composer?.setAppRail(true, appRail.expanded, railBufferIsFull(id), appRail.generation)
                logSink?.invoke(
                    "LAUNCHER: 地图屏 resize → ${w}x$h@${dpi}dpi（${if (fullscreen) "全屏" else "分屏"}，" +
                        "逻辑宽高 ${w * 160L / dpi}×${h * 160L / dpi}dp，首选 ${mapDensityDpi}dpi）",
                )
            }
        }
    }

    /** Place the active task on its final landscape surface in one configuration change. */
    internal fun receiveVoiceMap(task: Int, display: Int, valid: () -> Boolean): Boolean = mapLaunchLock.withLock {
        val session = launchSession
        val scene = presentationRevision()
        fun current() = mapDisplayId == display && display > 0 && launchSession === session &&
            presentationRevision() == scene && valid()
        if (!current()) return false
        resizeMapDisplay(true)
        try {
            if (!current()) return false
            val moved = Shell.exec("am display move-stack $task $display 2>&1", 4000)
            for (attempt in 0..6) {
                if (!current()) return false
                if (currentMapPlacement(display, BaiduCruise.PACKAGE).activity?.taskId == task && current()) {
                    setMapFullscreen(true)
                    return true
                }
                if (!moved.ok) break
                android.os.SystemClock.sleep(220)
            }
            return false
        } finally {
            if (launchSession === session && mapDisplayId == display && presentationRevision() == scene && !mapFullscreen) {
                resizeMapDisplay(false)
            }
        }
    }

    /**
     * 地图应用启动到地图屏（全屏形态）：resize 地图屏 → 启动 → 合成器全屏布局。
     */
    private fun launchMapOnMapDisplay(component: ComponentName, session: LaunchSession, presentation: Long): Boolean {
        if (component.packageName != session.mapPackage || launchSession !== session ||
            presentationRequests.get() != presentation || !session.carMapAvailable) return false
        val targetDisplay = mapDisplayId
        fun current(): Boolean = launchSession === session && mapDisplayId == targetDisplay &&
            presentationRequests.get() == presentation && session.carMapAvailable
        dashboardMode = false
        notifyDashboard()
        setMapFullscreen(true, invalidateRequest = false)
        val target = component.flattenToShortString()
        val ctx = appContextRef ?: return false
        if (!current() || !prepareMapBackdrop(ctx, session, targetDisplay, component.packageName) || !current()) return false
        val placement = currentMapPlacement(targetDisplay, component.packageName)
        if (!current()) return false
        if (placement.activity != null) {
            synchronized(runningApps) { runningApps.add(component) }
            notifyRunningAppsChanged()
            ctx?.let { ProjectionAppMobileData.note(it, session.generation, component.packageName) }
            logSink?.invoke("MAP: 显示原地图任务 display=$targetDisplay task=${placement.activity.taskId}")
            return true
        }
        if (!current()) return false
        val result =
            Shell.exec(
                "am start -n ${shellArgument(target)} --display $targetDisplay" + (placement.taskId?.let { " --task $it" } ?: " -f 0x18000000"),
                timeoutMs = 8000,
            )
        val ok = current() && result.ok && result.output.contains("Starting:", ignoreCase = true) &&
            !result.output.contains("Error:", ignoreCase = true)
        logSink?.invoke(
            "LAUNCH(${component.packageName}): → 地图屏全屏 ok=$ok out=${result.output.take(80)}",
        )
        if (ok) {
            synchronized(runningApps) { runningApps.add(component) }
            notifyRunningAppsChanged()
            appContextRef?.let {
                LetterboxHintController.scheduleProbe(it, "地图启动", displayIdHint = mapDisplayId)
                if (!result.output.contains("Error:", true)) ProjectionAppMobileData.note(it, session.generation, component.packageName)
            }
        }
        return ok
    }

    /**
     * 一次 `dumpsys activity activities` 解析出「displayId → 包 → 任务 ID 列表」。
     * 此前三个查询函数各自 dump 一遍（launchApp 一次启动最多跑 3 遍、每遍 4s 超时
     * 的 shell 命令）——统一从这里取快照复用。
     */
    private fun taskIdsByDisplayPkg(
        dump: String = Shell.exec("dumpsys activity activities", timeoutMs = 4000).output,
    ): Map<Int, Map<String, List<String>>> {
        var current = -1
        val out = HashMap<Int, HashMap<String, MutableList<String>>>()
        for (line in dump.lineSequence()) {
            displayRegex.find(line)?.let { current = it.groupValues[1].toInt() }
            val task = taskRegex.find(line) ?: continue
            out
                .getOrPut(current) { HashMap() }
                .getOrPut(task.groupValues[2]) { ArrayList() }
                .add(task.groupValues[1])
        }
        return out
    }

    private fun tasksOf(
        snapshot: Map<Int, Map<String, List<String>>>,
        pkg: String,
        displayId: Int,
    ): List<String> = snapshot[displayId]?.get(pkg).orEmpty()

    /**
     * Restore the default map on its own display. A resumed Baidu task keeps its current
     * navigation page and rendering surface; only use its launcher when it needs bringing up.
     */
    private fun ensureMapTask(session: LaunchSession, presentation: Long) {
        mapLaunchLock.withLock {
            if (launchSession !== session || !session.carMapAvailable) return
            val targetDisplay = mapDisplayId
            if (targetDisplay < 0) {
                // 诊断（2026-10-18「重装后地图卡不渲染」）：此前静默 return，无法区分
                // 「没创建地图屏」与「地图屏已创建但没启动 app」
                logSink?.invoke("LAUNCHER: 地图屏未创建（mapDisplayId=-1）——跳过默认地图启动")
                return
            }
            val ctx =
                appContextRef ?: run {
                    logSink?.invoke("LAUNCHER: appContext 未就绪——跳过默认地图启动")
                    return
                }
            val component =
                defaultMapComponent(ctx) ?: run {
                    refreshCarMapAvailability(ctx)
                    logSink?.invoke("LAUNCHER: 请安装或启用已选的中控地图")
                    return
                }
            fun current(): Boolean = launchSession === session && appContextRef === ctx &&
                session.carMapAvailable &&
                mapDisplayId == targetDisplay && dashboardMode && presentationRequests.get() == presentation &&
                defaultMapComponent(ctx) == component
            if (!current()) return
            session.baiduAutoTile = component.packageName == BaiduCruise.PACKAGE
            resizeMapDisplay(fullscreen = false)
            if (!current()) return
            if (!prepareMapBackdrop(ctx, session, targetDisplay, component.packageName) || !current()) return
            val placement = currentMapPlacement(targetDisplay, component.packageName)
            if (!current()) return
            placement.activity?.let { visible ->
                ProjectionAppMobileData.note(ctx, session.generation, component.packageName)
                logSink?.invoke("MAP: 首页复用前台地图 display=$targetDisplay task=${visible.taskId}")
                return
            }
            if (!current()) return
            val target = component.flattenToShortString()
            val task = placement.taskId?.let { " --task $it" } ?: " -f 0x18000000"
            val result = Shell.exec("am start -n ${shellArgument(target)} --display $targetDisplay$task", timeoutMs = 8000)
            if (!current()) return
            val started = result.ok && result.output.contains("Starting:", true) && !result.output.contains("Error:", true)
            if (started) ProjectionAppMobileData.note(ctx, session.generation, component.packageName)
            logSink?.invoke(
                "LAUNCHER: 默认地图 ${component.packageName} → 地图屏（display=$targetDisplay）ok=" +
                    started +
                    (if (!result.ok) " err=${result.output.take(120)}" else ""),
            )
        }
    }

    private fun shellArgument(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    /**
     * Lay a neutral Deck task above the previous provider and below the newly selected map.
     * If the new app exits during startup, Android reveals this task and preserves the older route.
     * All callers hold mapLaunchLock and verify the scene again after starting the backdrop.
     */
    private fun prepareMapBackdrop(ctx: Context, session: LaunchSession, display: Int, pkg: String): Boolean {
        if (launchSession !== session || display <= 0 || display != mapDisplayId || session.mapPackage != pkg) return false
        if (session.backdropForMap == pkg) return true
        val component = ComponentName(ctx, MapBackdropActivity::class.java)
        val result = Shell.exec(
            "am start -n ${shellArgument(component.flattenToShortString())} --display $display " +
                "--el mapSession ${session.generation}",
            timeoutMs = 4000,
        )
        val started = result.ok && result.output.contains("Starting:", true) && !result.output.contains("Error", true)
        if (started) session.backdropForMap = pkg
        return started
    }

    private fun currentBaiduPlacement(display: Int) = currentMapPlacement(display, BaiduCruise.PACKAGE)

    private fun currentMapPlacement(display: Int, pkg: String): BaiduMapPlacement {
        val dump = Shell.exec("dumpsys -t 2 activity activities", timeoutMs = 3000)
        return if (dump.ok) mapPackagePlacement(display, dump.output, pkg) else BaiduMapPlacement()
    }

    private fun shortcutCurrent(request: ShortcutRequest): Boolean =
        appContextRef != null && launchSession === request.session && presentationRequests.get() == request.presentation &&
            shortcutGate.owns(request.ticket) && request.live()

    /** Called only for a recognized user action. The caller owns the current receiver's screen grant. */
    fun submitShortcut(shortcut: CarShortcut, live: () -> Boolean): Boolean = enqueueShortcut(shortcut, true, live = live)

    /** A dashboard shortcut always names one of Baidu's saved commute destinations. */
    internal fun submitDashboardCommute(place: CommutePlace, live: () -> Boolean): Boolean {
        if (!isMapPackage(BaiduCruise.PACKAGE)) return false
        val client = io.github.shaonialife.cardeck.SessionController.currentClient ?: run {
            logSink?.invoke("SHORTCUT: NAV dashboard=no-client")
            return false
        }
        val guarded = io.github.shaonialife.cardeck.airplay.BmwControlIapCompatibility.matches(client.receiverIdentity())
        val revision = client.controllerInputRevision
        if (guarded && revision == null) {
            logSink?.invoke("SHORTCUT: NAV dashboard=screen-unavailable")
            return false
        }
        return enqueueShortcut(CarShortcut.NAV, false, place) {
            live() && !client.cancelled && io.github.shaonialife.cardeck.SessionController.currentClient === client &&
                (!guarded || client.controllerInputRevision == revision)
        }.also { logSink?.invoke("SHORTCUT: NAV dashboardQueued=$it") }
    }

    private fun enqueueShortcut(
        shortcut: CarShortcut, hardware: Boolean, place: CommutePlace? = null, live: () -> Boolean,
    ): Boolean {
        if (!live()) return false
        val request = synchronized(navigationStateLock) {
            val session = launchSession
            if ((hardware && !session.controllerShortcuts) || appContextRef == null || composer == null ||
                gridDisplayId <= 0 || appDisplayId <= 0 || !live()) return false
            val ticket = shortcutGate.claim(shortcut, session.generation, android.os.SystemClock.elapsedRealtime(), place) ?: return false
            val revision = presentationRequests.incrementAndGet()
            ShortcutRequest(ticket, session, revision, live).also {
                if (shortcut == CarShortcut.MEDIA) mediaShortcut = it
                if (shortcut == CarShortcut.OPTION) settingsShortcut = it
            }
        }
        Bg.run("car-shortcut") {
            try {
                if (!shortcutCurrent(request)) return@run
                val ctx = appContextRef ?: return@run
                when (shortcut) {
                    CarShortcut.MEDIA -> {
                        val states = ShortcutMusic.known.mapNotNull { pkg ->
                            io.github.shaonialife.cardeck.media.MediaSessionsState.forPackage(pkg)?.let { pkg to it.playing }
                        }.toMap()
                        val target = MusicSources.validate(ctx) ?: ShortcutMusic.choose(
                            io.github.shaonialife.cardeck.media.MediaSessionsState.nowPlaying?.pkg,
                            states.filterValues { it }.keys, states.keys, lastShortcutMusic,
                        ) { pkg -> ctx.packageManager.getLaunchIntentForPackage(pkg) != null }
                        if (target != null) {
                            launchCarMedia(target, request.session, request.presentation) { shortcutCurrent(request) }
                        } else showShortcutNotice(request, "未找到可用的音乐应用")
                    }
                    CarShortcut.MAP, CarShortcut.NAV -> openShortcutMap(ctx, request)
                    CarShortcut.OPTION -> openShortcutSettings(ctx, request)
                }
            } finally {
                shortcutGate.finished(request.ticket)
            }
        }
        return true
    }

    private fun openShortcutMap(ctx: Context, request: ShortcutRequest) {
        val component = defaultMapComponent(ctx)
        if (component == null || mapDisplayId <= 0) {
            showShortcutNotice(request, "请在手机安装或启用已选的中控地图")
            return
        }
        val place = request.ticket.place
        if (place != null && component.packageName != BaiduCruise.PACKAGE) return
        AppOrientationCompat.awaitPending()
        var replacingRoute = false
        mapLaunchLock.withLock {
            val display = mapDisplayId
            fun current(): Boolean = shortcutCurrent(request) && display > 0 && display == mapDisplayId &&
                request.session.carMapAvailable && defaultMapComponent(ctx) == component
            if (!current()) return
            if (!prepareMapBackdrop(ctx, request.session, display, component.packageName) || !current()) return
            val placement = currentMapPlacement(display, component.packageName)
            // The full-screen resize can briefly rebuild Baidu's guidance panel. Inspect the live tile first.
            if (place != null && placement.activity != null) {
                replacingRoute = readCommuteGuidance(placement.activity, display) == CommuteGuidance.ROUTE
            }
            val existing = placement.taskId != null
            if (!current()) return
            val result = if (placement.activity != null) null else Shell.exec(
                "am start -n ${shellArgument(component.flattenToShortString())} --display $display" +
                    (placement.taskId?.let { " --task $it" } ?: " -f 0x18000000"), 8_000)
            if (!current()) return
            if (result != null && (!result.ok || !result.output.contains("Starting:", true) || result.output.contains("Error:", true))) {
                showShortcutNotice(request, "车机地图未打开")
                return
            }
            dashboardMode = false
            notifyDashboard()
            setMapFullscreen(true, invalidateRequest = false)
            synchronized(runningApps) { runningApps.add(component) }
            notifyRunningAppsChanged()
            logSink?.invoke("SHORTCUT: MAP display=$display existing=$existing")
            ProjectionAppMobileData.note(ctx, request.session.generation, component.packageName)
        }
        if (place != null && shortcutCurrent(request)) openCommute(request, place, replacingRoute)
    }

    private fun openCommute(request: ShortcutRequest, place: CommutePlace, activeBeforeResize: Boolean) {
        val display = mapDisplayId
        fun current() = display > 0 && display == mapDisplayId && mapFullscreen && shortcutCurrent(request) &&
            request.session.carMapAvailable && request.session.mapPackage == BaiduCruise.PACKAGE
        if (!current()) return
        val placement = currentBaiduPlacement(display)
        if (!current()) return
        val replacingRoute = activeBeforeResize || placement.activity?.let { readCommuteGuidance(it, display) } == CommuteGuidance.ROUTE
        if (!current()) return
        val task = placement.taskId?.let { " --task $it" }.orEmpty()
        val result = Shell.exec(
            "am start --display $display$task -a android.intent.action.VIEW -p ${BaiduCruise.PACKAGE} -d ${shellArgument(place.uri)}",
            4_000,
        )
        if (!current()) return
        val accepted = result.ok && result.output.contains("Starting:") && !result.output.contains("Error", ignoreCase = true) &&
            !result.output.contains("Exception", ignoreCase = true)
        logSink?.invoke("COMMUTE: ${place.name} requested=$accepted display=$display")
        if (!accepted) {
            showShortcutNotice(request, "未能打开百度汽车版，请回首页重试")
            return
        }
        // Release the shortcut gate while monitoring. A later tap can retry or supersede this request.
        Bg.run("commute-observe") {
            val started = SystemClock.elapsedRealtime()
            val deadline = started + if (replacingRoute) 52_000L else 16_000L
            var waitingSince: Long? = null
            var interval = 400L
            var sawPanel = false
            do {
                SystemClock.sleep(interval)
                if (!current()) return@run
                val activity = currentBaiduPlacement(display).activity
                val state = activity?.let { readCommuteGuidance(it, display) } ?: CommuteGuidance.NONE
                if (!current()) return@run
                val now = SystemClock.elapsedRealtime()
                if (state != CommuteGuidance.NONE) sawPanel = true
                if (replacingRoute && state == CommuteGuidance.CALCULATING) {
                    val since = waitingSince ?: now
                    waitingSince = since
                    if (now - since >= 30_000L) {
                        logSink?.invoke("COMMUTE: ${place.name} still-calculating display=$display")
                        showShortcutNotice(request, "百度仍在算路，可退出当前导航后再点一次")
                        return@run
                    }
                } else {
                    if (state == CommuteGuidance.ROUTE && (!replacingRoute || waitingSince != null)) {
                        // The external app does not report the identity of the active destination.
                        logSink?.invoke("COMMUTE: ${place.name} turn-and-distance-visible display=$display")
                        return@run
                    }
                    waitingSince = null
                }
                interval = (interval * 2).coerceAtMost(if (replacingRoute) 3_000L else 1_600L)
            } while (SystemClock.elapsedRealtime() < deadline)
            if (current()) {
                logSink?.invoke("COMMUTE: ${place.name} route-unconfirmed display=$display")
                if (!sawPanel && !replacingRoute) {
                    val address = if (place == CommutePlace.HOME) "家" else "公司"
                    showShortcutNotice(request, "如未开始导航，请先在百度汽车版设置${address}地址")
                }
            }
        }
    }

    internal fun readCommuteGuidance(activity: BaiduMapActivity, display: Int): CommuteGuidance {
        val dump = Shell.exec(
            "dumpsys -t 1 activity ${shellArgument(activity.component)} | grep -E " +
                shellArgument("^TASK | V[^ ]* .*app:id/($commuteViewIds)\\}"),
            1_600,
        )
        return if (dump.ok) commuteGuidance(dump.output, display, activity.taskId) else CommuteGuidance.NONE
    }

    internal fun observeDestinationKeyboard(display: Int) {
        if (display == mapDisplayId && mapFullscreen) DockActivity.noteMapInteraction()
    }

    /** Called off the UI thread. Filter on-device to keep editor text and candidate addresses private. */
    internal fun baiduHasCarKeyboard(display: Int): Boolean {
        if (!isMapPackage(BaiduCruise.PACKAGE)) return false
        if (display <= 0 || display != mapDisplayId || !mapFullscreen || !canRouteMapTouch()) return false
        val state = Shell.exec("dumpsys -t 1 input_method | grep -oE " +
            "'mCurTokenDisplayId=-?[0-9]+|mInputShown=(true|false)' | head -n 2", 1500)
        return state.ok && keyboardShownOnDisplay(state.output, display) && currentBaiduPlacement(display).activity != null
    }

    /** Only resize the projected map. Its normal full-screen size comes from the user's original preference. */
    internal fun updateBaiduKeyboardLayout(display: Int, scene: Long, visible: Boolean): Boolean {
        if (!isMapPackage(BaiduCruise.PACKAGE)) return false
        if (display <= 0 || display != mapDisplayId || scene != presentationRevision() || !mapFullscreen || !canRouteMapTouch()) return false
        val layout = launchSession.baiduKeyboardLayout
        if (layout.observe(scene, visible && mapDensityDpi > BaiduKeyboardLayout.SEARCH_DPI, SystemClock.elapsedRealtime())) {
            resizeMapDisplay(true)
        }
        return layout.active(scene)
    }

    /** Consume BACK when a car keyboard was verified, including if the service disconnects during dispatch. */
    internal fun dismissBaiduKeyboard(display: Int, current: () -> Boolean): Boolean {
        if (!current() || !baiduHasCarKeyboard(display)) return false
        if (current() && display == mapDisplayId && canRouteMapTouch() && mapFullscreen) {
            val sent = runCatching { CarInputClient.service?.sendNavigationKey(display, android.view.KeyEvent.KEYCODE_BACK, false) }
                .getOrNull() == true
            logSink?.invoke("MAP: 收起百度搜索键盘 display=$display sent=$sent")
            DockActivity.noteMapInteraction()
        }
        return true
    }

    private fun openShortcutSettings(ctx: Context, request: ShortcutRequest) {
        val display = gridDisplayId
        if (!shortcutCurrent(request) || display <= 0) return
        val intent = android.content.Intent(ctx, SettingsActivity::class.java)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or
                android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(SettingsActivity.EXTRA_SHORTCUT_SESSION, request.session.generation)
            .putExtra(SettingsActivity.EXTRA_SHORTCUT_REQUEST, request.presentation)
        val options = android.app.ActivityOptions.makeBasic().setLaunchDisplayId(display)
        if (shortcutCurrent(request) && gridDisplayId == display) {
            runCatching { ctx.startActivity(intent, options.toBundle()) }
                .onFailure { showShortcutNotice(request, "车机设置未打开") }
        }
    }

    /** Private Activity acknowledges the actual landing display before the compositor switches. */
    internal fun acceptShortcutSettings(display: Int, session: Long, presentation: Long): Boolean {
        val request = settingsShortcut ?: return false
        if (display <= 0 || display != gridDisplayId || session != request.session.generation ||
            presentation != request.presentation || !shortcutCurrent(request)
        ) return false
        val comp = composer ?: return false
        dashboardMode = false
        mapFullscreen = false
        notifyDashboard()
        comp.setTileLayout(DualDisplayComposer.TileLayout.HIDDEN)
        comp.requestActiveApp(gridDisplayId == appHiDisplayId)
        selectAppRail(display, SettingsActivity::class.java.name)
        LetterboxHintController.clear()
        logSink?.invoke("SHORTCUT: OPTION display=$display")
        return true
    }

    /** Render on the encoded car surface, including while another app is showing there. */
    private fun showShortcutNotice(request: ShortcutRequest, text: String) {
        val target = composer ?: return
        val notice = ShortcutNotice.create(text, streamWidthPx, streamHeightPx) ?: return
        if (!shortcutCurrent(request) || target !== composer) return
        LetterboxHintController.clear()
        target.shortcutNotice = notice
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            if (target.shortcutNotice === notice) target.shortcutNotice = null
        }, 1700)
        logSink?.invoke("SHORTCUT: notice=$text")
    }

    /** 车载播放页使用自有应用屏，第三方选歌仍走原 launchApp；不改变音频采集。 */
    fun launchCarMedia(targetPackage: String? = null, expectedSession: Long = sessionGeneration(),
        expectedNavigation: Long = navigationRevision(), allowed: () -> Boolean = { true }): Boolean {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) return false
        val session = launchSession
        if (session.generation != expectedSession || session.navigationRevision != expectedNavigation || !allowed()) return false
        return launchCarMedia(targetPackage, session, presentationRequests.incrementAndGet(), allowed)
    }

    private fun launchCarMedia(targetPackage: String?, session: LaunchSession, presentation: Long, allowed: () -> Boolean): Boolean {
        val ctx = appContextRef ?: return false
        val targetDisplay = appDisplayId
        val targetComposer = composer ?: return false
        if (targetDisplay < 0) return false
        val target = targetPackage?.takeIf { it.matches(Regex("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_]+)+")) }
            ?: "com.netease.cloudmusic"
        fun current(): Boolean = allowed() && launchSession === session && appContextRef === ctx &&
            appDisplayId == targetDisplay && composer === targetComposer && presentationRequests.get() == presentation
        if (!current()) return false
        val landing = MediaLanding(session.generation, presentation, targetDisplay, targetComposer, ::current)
        synchronized(navigationStateLock) {
            if (!current()) return false
            mediaLanding = landing
        }
        mediaUi.post { advanceMediaLanding(landing) }
        val component = ComponentName(ctx, CarMediaActivity::class.java)
        val result = Shell.exec(
            "am start -n ${shellArgument(component.flattenToString())} --display $targetDisplay " +
                "--es ${CarMediaActivity.EXTRA_TARGET_PACKAGE} ${shellArgument(target)} " +
                "--el car_media_session ${session.generation} --el car_media_request $presentation",
            timeoutMs = 8000,
        )
        val ok = current() && result.ok && result.output.contains("Starting:", ignoreCase = true) &&
            !result.output.contains("Error:", ignoreCase = true)
        if (ok) ProjectionAppMobileData.note(ctx, session.generation, target)
        if (!ok) {
            logSink?.invoke("MEDIA: 车载播放页未启动或连接已结束")
            mediaUi.post { returnFromMedia(landing, "启动失败") }
            return false
        }
        logSink?.invoke("MEDIA: 播放页启动已受理 display=$targetDisplay request=$presentation")
        if (target in ShortcutMusic.known) lastShortcutMusic = target
        return true
    }

    internal fun mediaWindowOpened(activity: CarMediaActivity, session: Long, request: Long): Boolean {
        val landing = mediaLanding ?: return false
        if (landing.session != session || landing.request != request || landing.display != activity.display?.displayId ||
            !landing.current()) return false
        landing.window = java.lang.ref.WeakReference(activity)
        return true
    }

    internal fun mediaWindowDrawn(activity: CarMediaActivity, request: Long): Boolean {
        val landing = mediaLanding ?: return false
        if (landing.request != request || landing.window?.get() !== activity || !landing.current()) return false
        return landing.handoff.onWindowDrawn(landing.renderer.nativeAppFrame())
    }

    /** Poll only while a media page is changing, on the main thread. Retain the old scene until ready. */
    private fun advanceMediaLanding(landing: MediaLanding) {
        if (mediaLanding !== landing || !landing.current()) return
        val renderer = landing.renderer
        val presented = renderer.drawnAppRail?.let {
            it.displayId == landing.display && it.revision == landing.request && !it.map && !it.grid
        } == true
        when (landing.handoff.advance(android.os.SystemClock.uptimeMillis(), renderer.nativeAppFrame(), presented)) {
            MediaPageHandoff.Action.SELECT -> {
                dashboardMode = false
                mapFullscreen = false
                notifyDashboard()
                renderer.setTileLayout(DualDisplayComposer.TileLayout.HIDDEN)
                renderer.requestActiveApp(false, landing.handoff.baseFrame)
                selectAppRail(landing.display, CarMediaActivity::class.java.name)
                LetterboxHintController.clear()
            }
            MediaPageHandoff.Action.REQUEST_KEYFRAME -> {
                val requested = io.github.shaonialife.cardeck.SessionController.videoSender?.requestKeyFrame() == true
                logSink?.invoke("MEDIA: 播放页画面已合成 request=${landing.request} keyFrame=$requested")
                return
            }
            MediaPageHandoff.Action.RETURN_HOME -> {
                returnFromMedia(landing, "播放页画面超时")
                return
            }
            MediaPageHandoff.Action.DONE -> return
            MediaPageHandoff.Action.WAIT -> Unit
        }
        mediaUi.postDelayed({ advanceMediaLanding(landing) }, 40L)
    }

    internal fun hasMediaRequest(session: Long, request: Long): Boolean =
        mediaLanding?.let { it.session == session && it.request == request } == true

    internal fun backFromCarMedia(session: Long, request: Long): Boolean {
        val landing = mediaLanding ?: return false
        if (landing.session != session || landing.request != request) return false
        if (landing.window?.get()?.dismissMusicSources() == true) return true
        return returnFromMedia(landing, "实体 BACK")
    }

    private fun returnFromMedia(landing: MediaLanding, reason: String): Boolean {
        if (mediaLanding !== landing || !landing.current() ||
            !presentationRequests.compareAndSet(landing.request, landing.request + 1)) return false
        mediaLanding = null
        showDashboard()
        landing.window?.get()?.finish()
        logSink?.invoke("MEDIA: 已返回首页 request=${landing.request} reason=$reason")
        return true
    }

    /**
     * 启动/切换应用。
     * 目标屏按每应用超采样偏好路由（SupersamplePrefs）：
     *  - 超采样开启（或自动判定为竖屏应用）→ 超采样屏（1551×810 缩回，固定像素顶带占比小）
     *  - 超采样关闭（横屏/地图类）→ 原生屏（1:1 渲染，更清晰、GPU 开销 1/2.25）
     *
     * 本 ROM（MagicOS）实测行为：`am start --display X` 对已有任务只做"带到前台"，
     * 不落到 X 屏；`am task move` 静默无效；`am task remove` 不存在，清任务用
     * `am stack remove <taskId>`（本版本 RootTask id == taskId）。可靠做法：
     *  1) 目标屏已有该包任务 → 普通启动带回前台（复用，保留任务栈）
     *  2) 目标屏没有 → 先清掉该包在**另一个应用屏**上的任务（偏好切换后避免双实例），
     *     再 `-f 0x18000000`（NEW_TASK|MULTIPLE_TASK）在目标屏新建实例
     *
     * 已知局限（2026-10-10 实测）：应用在手机侧也有实例时，进程基准密度停留在
     * 手机屏（560dpi），车机屏渲染文字偏大（≈2.2 倍）。唯一根治是强制重启该进程，
     * 但会杀掉用户手机侧正在用的实例（不可接受）——故维持现状不处理。
     */
    fun launchApp(component: ComponentName, expectedSession: Long = sessionGeneration(), expectedNavigation: Long = navigationRevision()): Boolean {
        val session = launchSession
        if (session.generation != expectedSession || session.navigationRevision != expectedNavigation) return false
        val ctx = appContextRef ?: return false
        val info = try {
            ctx.packageManager.getApplicationInfo(component.packageName, 0)
        } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
            return false
        }
        if (!isMapPackage(info.packageName) &&
            (info.packageName == BaiduCruise.PACKAGE || BaiduCruise.isExcludedCarMap(info.packageName, info.category))) return false
        val presentation = presentationRequests.incrementAndGet()
        if (appDisplayId < 0) return false
        val car = if (component.packageName == NetEaseCarEdition.MOBILE) appContextRef?.let(NetEaseCarEdition::launcher) else null
        if (car != null) {
            logSink?.invoke("MEDIA: 从网易云图标打开已安装的网易云车机版")
            if (launchResolvedApp(car, session, presentation)) return true
        }
        return launchResolvedApp(component, session, presentation)
    }

    private fun launchResolvedApp(component: ComponentName, session: LaunchSession, presentation: Long): Boolean {
        if (launchSession !== session || presentationRequests.get() != presentation) return false
        // 会话建立时的「强制横屏」覆盖是异步写的，而 am compat 会立即杀掉目标应用：
        // 必须等队列排空再启动，否则应用刚起来就被覆盖写入杀掉（表现为闪退/落回手机屏）。
        // 执行器单线程 FIFO，正常情况下覆盖早已写完，这里立即返回。
        AppOrientationCompat.awaitPending()
        if (launchSession !== session || presentationRequests.get() != presentation ||
            (!isMapPackage(component.packageName) && (component.packageName == BaiduCruise.PACKAGE || BaiduCruise.isExcludedCarMap(component.packageName)))
        ) return false
        // 地图应用 → 地图屏全屏（任务常驻地图屏；从桌面 grid 点击同样去地图屏，
        // 与仪表盘共用同一任务，导航状态不丢）
        if (isMapPackage(component.packageName)) {
            if (mapDisplayId <= 0) return false
            val target = appContextRef?.let(::defaultMapComponent) ?: return false
            return mapLaunchLock.withLock { launchMapOnMapDisplay(target, session, presentation) }
        }
        val ctx = appContextRef
        val wantHi =
            ctx != null &&
                appHiDisplayId >= 0 &&
                SupersamplePrefs.shouldSupersample(ctx, component)
        val targetDisplay = if (wantHi) appHiDisplayId else appDisplayId
        fun current(): Boolean = launchSession === session &&
            presentationRequests.get() == presentation &&
            (targetDisplay == appDisplayId || targetDisplay == appHiDisplayId)
        // 任务查询共用一次 dumpsys 快照（此前 onTarget + 清理两块屏最多连跑 3 遍 4s 超时命令）
        val tasks = taskIdsByDisplayPkg()
        val onTarget = tasksOf(tasks, component.packageName, targetDisplay).isNotEmpty()
        if (!current()) return false
        if (!onTarget) {
            // 偏好切换后清理另一块应用屏上的旧任务（不同屏双实例会各自维护状态，易混淆）
            val otherDisplay = if (targetDisplay == appHiDisplayId) appDisplayId else appHiDisplayId
            if (otherDisplay >= 0) {
                tasksOf(tasks, component.packageName, otherDisplay).forEach { taskId ->
                    if (!current()) return false
                    Shell.exec("am stack remove $taskId", timeoutMs = 4000)
                    Log.i(TAG, "清理旧屏任务 pkg=${component.packageName} task=$taskId display=$otherDisplay")
                }
            }
        }
        val target = component.flattenToShortString()
        if (!current()) return false
        val result =
            if (onTarget) {
                Shell.exec("am start -n ${shellArgument(target)} --display $targetDisplay", timeoutMs = 8000)
            } else {
                // MULTIPLE_TASK：即使该应用在其他屏有任务，也强制在目标屏新建实例
                Shell.exec("am start -n ${shellArgument(target)} --display $targetDisplay -f 0x18000000", timeoutMs = 8000)
            }
        if (!current()) return false
        var ok = result.ok && result.output.contains("Starting:", ignoreCase = true) && !result.output.contains("Error:", true)
        if (!ok && onTarget && current()) {
            // 复用路径失败（任务可能已被系统移走）：退回 MULTIPLE_TASK 新建
            val retry = Shell.exec("am start -n ${shellArgument(target)} --display $targetDisplay -f 0x18000000", timeoutMs = 8000)
            ok = current() && retry.ok && retry.output.contains("Starting:", ignoreCase = true) && !retry.output.contains("Error:", true)
        }
        logSink?.invoke(
            "LAUNCH(${component.packageName}): hi=$wantHi disp=$targetDisplay onTarget=$onTarget ok=$ok " +
                "out=${result.output.take(80)}",
        )
        if (ok) {
            synchronized(runningApps) { runningApps.add(component) }
            notifyRunningAppsChanged()
            // 仪表盘/全屏地图中打开普通应用：退出仪表盘并隐藏地图层，
            ctx?.let { ProjectionAppMobileData.note(it, session.generation, component.packageName) }
            // 否则 SPLIT 带区继续画在应用上面（实测地图 tile 盖住打开的应用）
            if (dashboardMode || mapFullscreen) {
                dashboardMode = false
                mapFullscreen = false
                notifyDashboard()
                composer?.setTileLayout(DualDisplayComposer.TileLayout.HIDDEN)
                logSink?.invoke("LAUNCHER: 退出仪表盘（普通应用已打开）")
            }
            // 合成器切到目标屏（超采样屏等其出帧再切；原生屏即时切换）
            composer?.requestActiveApp(targetDisplay == appHiDisplayId)
            selectAppRail(targetDisplay, component.packageName)
            checkAppRailForeground()
            if (component.packageName in VideoBarControls.packages) {
                composer?.let { target ->
                    if (videoMonitorGeneration.getAndSet(session.generation) != session.generation) {
                        monitorVideo(session.generation, target)
                    }
                }
            }
            // 应用已在运行、被系统按旧配置带回前台的情况：启动后探测一次是否仍
            // letterbox（提示卡只对「应用横屏」名单内的应用生效，其它应用不计）
            val ctx = appContextRef
            if (ctx != null) {
                LetterboxHintController.scheduleProbe(ctx, "应用启动", displayIdHint = targetDisplay)
            }
        } else {
            Log.w(TAG, "启动失败：${result.output.take(120)}")
        }
        return ok
    }

    // ICU 汉字→拼音转写（Android 内置，无需第三方拼音库）。
    // "Han-Latin" 输出带声调，追加 Latin-ASCII 去音调（gāo → gao）。
    // Transliterator 非线程安全，统一加锁访问。
    private val hanLatinLock = Any()
    private val hanLatin by lazy {
        android.icu.text.Transliterator
            .getInstance("Han-Latin; Latin-ASCII")
    }

    private fun toLatin(text: String): String =
        synchronized(hanLatinLock) {
            runCatching { hanLatin.transliterate(text) }.getOrDefault(text)
        }

    /** 排序键：全名转拼音小写、仅保留字母数字（数字 < 字母，即 # 组自然在前）。 */
    private fun pinyinKey(label: String): String = toLatin(label).lowercase().filter { it.isLetterOrDigit() }

    /** 拼音排序键（设置页等外部列表按字母分组排序用）。 */
    fun sortKeyOf(label: String): String = pinyinKey(label)

    private val appCatalog = LauncherAppCache<AppEntry>()

    fun peekCachedApps(): List<AppEntry>? = appCatalog.entries

    @androidx.annotation.MainThread
    fun invalidateAppsCache() = appCatalog.invalidate()

    @androidx.annotation.MainThread
    fun loadApps(context: Context, onReady: (List<AppEntry>?) -> Unit) {
        val app = context.applicationContext
        appCatalog.load({ done ->
            Bg.run("launcher-apps") {
                val started = android.os.SystemClock.elapsedRealtime()
                val result = try {
                    scanLaunchableApps(app)
                } catch (error: Exception) {
                    android.util.Log.w("VirtualLauncher", "启动应用列表暂不可用", error)
                    null
                }
                logSink?.invoke("LAUNCHER: 应用清单扫描 count=${result?.size ?: -1} ms=${android.os.SystemClock.elapsedRealtime() - started}")
                android.os.Handler(android.os.Looper.getMainLooper()).post { done(result) }
            }
        }, onReady)
    }

    private fun scanLaunchableApps(context: Context): List<AppEntry> {
        val pm = context.packageManager
        val map = DefaultMapPrefs.selectedPackage(context)
        val intent =
            android.content.Intent(android.content.Intent.ACTION_MAIN).apply {
                addCategory(android.content.Intent.CATEGORY_LAUNCHER)
            }
        // 拼音键每应用只算一次（此前在比较器里逐对重复转写，150 应用 ≈ 上千次 ICU 调用）
        return pm
            .queryIntentActivities(intent, 0)
            .asSequence()
            .map { it.activityInfo }
            .filter { it.packageName != context.packageName && (it.packageName == map ||
                (it.packageName != BaiduCruise.PACKAGE && !BaiduCruise.isExcludedCarMap(it.packageName, it.applicationInfo.category))) }
            // Keep frequently projected apps selectable on phones with many launcher entries.
            .filterIndexed { index, info ->
                index < 200 || info.packageName == map ||
                    info.packageName == CarVideoSources.CHEYU || info.packageName == "com.ss.android.ugc.aweme"
            }
            .map { info ->
                val label = info.loadLabel(pm).toString()
                AppEntry(
                    component = ComponentName(info.packageName, info.name),
                    label = label,
                    icon = info.loadIcon(pm),
                ) to pinyinKey(label)
            }
            .toList()
            .sortedBy { it.second }
            .map { it.first }
    }

    /** 字母导航条分组键：数字→"#"，ASCII 字母→大写字母，汉字→拼音首字母。 */
    fun indexLetterOf(label: String): String {
        val first = label.firstOrNull() ?: return "#"
        return when {
            first.isDigit() -> "#"
            first.isLetter() && first.code < 128 -> first.uppercaseChar().toString()
            else -> {
                val latin = toLatin(first.toString()).lowercase()
                latin.firstOrNull { it in 'a'..'z' }?.uppercaseChar()?.toString() ?: "#"
            }
        }
    }

    // ---- Shizuku 自愈 ----

    @Volatile
    private var watchdogActive = false
    private var watchdogThread: Thread? = null

    val taskRegex = Regex("""Task\{[0-9a-f]+ #(\d+) type=standard A=\d+:(\S+)""")
    private val displayRegex = Regex("""Display: mDisplayId=(\d+)""")

    /** 诊断日志出口（由 MainActivity 接到文件日志）。 */
    @Volatile
    var logSink: ((String) -> Unit)? = null

    /** 应用上下文（Shizuku 自愈需要）。 */
    @Volatile
    private var appContextRef: android.content.Context? = null

    /**
     * Shizuku 触摸注入自愈：服务断开时尝试解冻并重绑（每 4s 一次；健康时
     * service 非空直接跳过、零开销）。解决「必须强行停止 App 重开」问题。
     *
     * 注：原「任务看护」（应用逃逸到主屏后自动拉回）已于 2026-10-10 实机验证后移除：
     * 受信虚拟屏下应用内跳转天然留在车机屏、手机侧打开自然跟随到手机、从车机 dock
     * 重开又回到车机侧——不再需要任何拉回干预。
     */
    private fun startShizukuHealer() {
        if (watchdogActive) return
        watchdogActive = true
        watchdogThread =
            Thread({
                while (watchdogActive && appDisplayId >= 0) {
                    try {
                        val ctx = appContextRef
                        if (ctx != null && CarInputClient.service == null) {
                            runCatching {
                                Shell.exec("am unfreeze moe.shizuku.privileged.api", timeoutMs = 2500)
                            }
                            CarInputClient
                                .ensure(ctx)
                        }
                    } catch (_: Exception) {
                    }
                    try {
                        Thread.sleep(4000)
                    } catch (_: InterruptedException) {
                        break
                    }
                }
            }, "shizuku-healer").apply {
                isDaemon = true
                start()
            }
    }

    private val ownContentResumes = java.util.concurrent.atomic.AtomicLong()

    internal fun onGridWindowDrawn(display: Int, session: Long): Boolean =
        display > 0 && isCurrentSession(session) && display == gridDisplayId &&
            composer?.gridWindowDrawn(display == appHiDisplayId) == true

    internal fun onDeckContentResumed(display: Int, activity: String) {
        if (display > 0 && display == activeAppDisplayId() && !mapFullscreen) {
            // Returning to the dashboard can reconfigure a settings activity that is already
            // behind the grid. Its late resume must not reclaim the dashboard's display size.
            if (dashboardMode || widgetMode && synchronized(appRailLock) { appRail.scene?.key == GridPages.WIDGET_RAIL }) {
                if (activity == GridActivity::class.java.name) selectGridRail()
                return
            }
            // Multiple activities may be RESUMED on one virtual display after a resize. A hidden
            // grid receiving that callback must not shrink the foreground app and restart both pages.
            if (activity == GridActivity::class.java.name && railOwner != null) {
                checkAppRailForeground()
                return
            }
            ownContentResumes.incrementAndGet()
            if (activity == GridActivity::class.java.name) selectGridRail() else selectAppRail(display, activity)
        }
    }

    private val railProbeBusy = java.util.concurrent.atomic.AtomicBoolean(false)

    /** A media session or a phone task may continue playing behind another projected app. */
    internal fun checkAppRailForeground() {
        val session = launchSession
        val renderer = composer ?: return
        if (dashboardMode || mapFullscreen || appContextRef == null) return
        val revision = presentationRevision()
        val display = activeAppDisplayId()
        val ownResume = ownContentResumes.get()
        val expectedScene = synchronized(appRailLock) { appRail.scene } ?: return
        if (expectedScene.display != display || GridPages.isCardPage(expectedScene.key)) return
        if (display <= 0 || !railProbeBusy.compareAndSet(false, true)) return
        Bg.run("app-rail") {
            try {
                val top = Shell.exec("dumpsys -t 1 activity activities | ${CarAppForeground.ACTIVITY_FILTER}", timeoutMs = 1500)
                val foreground = if (top.ok && !top.output.contains("DUMP TIMEOUT"))
                    CarAppForeground.topOnDisplay(top.output, display)?.component else null
                if (foreground != null) {
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        if (launchSession === session && composer === renderer && presentationRevision() == revision &&
                            ownContentResumes.get() == ownResume && !dashboardMode && !mapFullscreen && activeAppDisplayId() == display) {
                            val pkg = foreground.substringBefore('/')
                            val activity = foreground.substringAfter('/')
                            synchronized(appRailLock) {
                                if (appRail.scene != expectedScene) return@post
                                if (pkg == appContextRef?.packageName && activity == GridActivity::class.java.name) selectGridRail()
                                else {
                                    val key = if (pkg != appContextRef?.packageName) pkg else when (activity) {
                                        io.github.shaonialife.cardeck.PhoneSettingsActivity::class.java.name,
                                        io.github.shaonialife.cardeck.SettingsContentActivity::class.java.name -> SettingsActivity::class.java.name
                                        else -> activity
                                    }
                                    selectAppRail(display, key)
                                }
                            }
                        }
                    }
                }
            } finally {
                railProbeBusy.set(false)
            }
        }
    }

    private val videoMonitorGeneration = java.util.concurrent.atomic.AtomicLong(-1)

    @Volatile private var dockVideoTarget: VideoBarControls.Target? = null
    private val dockBackPending = java.util.concurrent.atomic.AtomicBoolean(false)

    internal fun dockVideoBackTarget(): VideoBarControls.Target? = dockVideoTarget?.takeIf { target ->
        isCurrentSession(target.generation) && target.revision == presentationRevision() &&
            activeAppDisplayId() == target.display && composer?.isActiveAppHi() == target.hi && !dashboardMode && !mapFullscreen
    }

    internal fun sendDockVideoBack(target: VideoBarControls.Target, allowed: () -> Boolean = { true }) {
        if (!dockBackPending.compareAndSet(false, true)) return
        Bg.run("dock-video-back") {
            try {
                val result = YoukuDockBack.send(
                    target,
                    current = { allowed() && dockVideoBackTarget() == target },
                    foreground = { videoForeground(target.generation, target.revision, target.display, target.hi) },
                    dispatch = { display ->
                        CarInputClient.service?.sendNavigationKey(display, android.view.KeyEvent.KEYCODE_BACK, false) == true
                    },
                )
                logSink?.invoke("VIDEO-BACK: dock result=$result display=${target.display} task=${target.task} activity=${target.component}")
            } catch (error: Exception) {
                logSink?.invoke("VIDEO-BACK: dock error=${error.javaClass.simpleName} display=${target.display}")
            } finally {
                dockBackPending.set(false)
            }
        }
    }

    private val appToolPending = java.util.concurrent.atomic.AtomicBoolean()
    private val pointerRevision = java.util.concurrent.atomic.AtomicLong()
    @Volatile private var pointerGrant: (() -> Boolean)? = null

    internal fun cancelAppPointer() {
        pointerRevision.incrementAndGet()
        pointerGrant = null
        composer?.let { renderer ->
            if (renderer.appPointer != null) renderer.appPointer = null
            val hint = renderer.appPointerHint
            if (hint != null && renderer.shortcutNotice === hint) renderer.shortcutNotice = null
            renderer.appPointerHint = null
        }
    }

    private fun appToolNotice(target: VideoBarControls.Target, text: String, pointerHint: Boolean = false) {
        if (target.revision != presentationRevision() || !isCurrentSession(target.generation)) return
        showPointerNotice(text, pointerHint)
    }

    private fun showPointerNotice(text: String, pointerHint: Boolean) {
        val renderer = composer ?: return
        val notice = ShortcutNotice.create(text, streamWidthPx, streamHeightPx, pointerHint) ?: return
        if (pointerHint) renderer.appPointerHint = notice
        renderer.shortcutNotice = notice
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            if (renderer.shortcutNotice === notice) renderer.shortcutNotice = null
            if (renderer.appPointerHint === notice) renderer.appPointerHint = null
        }, 2200)
    }

    internal fun useCheyuTool(target: VideoBarControls.Target, tool: CheyuDockTool, allowed: () -> Boolean) {
        if (target.pkg != CarVideoSources.CHEYU) return
        val renderer = composer ?: return
        val client = io.github.shaonialife.cardeck.SessionController.currentClient
        val guarded = client != null && io.github.shaonialife.cardeck.airplay.BmwControlIapCompatibility.matches(client.receiverIdentity())
        val grant = client?.controllerInputRevision
        val revision = pointerRevision.get()
        fun current() = allowed() && composer === renderer && dockVideoBackTarget() == target &&
            client === io.github.shaonialife.cardeck.SessionController.currentClient && client?.cancelled != true &&
            (!guarded || grant != null && client?.controllerInputRevision == grant)
        if (!current() || !appToolPending.compareAndSet(false, true)) return
        Bg.run("cheyu-dock-control") {
            try {
                if (!current() || videoForeground(target.generation, target.revision, target.display, target.hi) != target ||
                    !current() || pointerRevision.get() != revision) return@run
                if (tool == CheyuDockTool.POINTER) {
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        if (current() && pointerRevision.get() == revision) {
                            pointerGrant = ::current
                            val area = appAreaRect() ?: return@post
                            renderer.appPointer = CarAppPoint(target, area.width().toInt() / 2, area.height().toInt() / 2)
                            appToolNotice(target, "拨动移指针 · 旋转滚动 · 按下选择 · 返回退出", pointerHint = true)
                        }
                    }
                } else {
                    val size = hintDisplaySize(target.display) ?: return@run
                    val stroke = tool.stroke(size.first, size.second) ?: return@run
                    if (current() && pointerRevision.get() == revision) {
                        CarInputClient.service?.swipe(target.display, stroke.x, stroke.fromY, stroke.x, stroke.toY, 240)
                    }
                }
            } finally { appToolPending.set(false) }
        }
    }

    internal fun pointerSurface(): PointerSurface? = synchronized(appRailLock) {
        val scene = appRail.scene ?: return@synchronized null
        when {
            scene.key == GridPages.DASHBOARD_RAIL && scene.display == gridDisplayId && dashboardMode &&
                !mapFullscreen && canRouteMapTouch() && tileSlideFraction == 0f -> PointerSurface.MAP
            scene.key == NetEaseCarEdition.CAR && scene.display == activeAppDisplayId() &&
                !dashboardMode && !mapFullscreen -> PointerSurface.NETEASE
            else -> null
        }
    }

    internal fun markMapCardFocus(focused: Boolean) {
        composer?.mapCardFocused = focused
        if (focused && pointerSurface() == PointerSurface.MAP) {
            showPointerNotice("地图卡 · 按下开启指针", pointerHint = true)
        }
    }

    private var rotaryMusicScene = -1L

    internal fun startSurfacePointer(surface: PointerSurface, allowed: () -> Boolean) {
        val renderer = composer ?: return
        val ctx = appContextRef ?: return
        if (surface != pointerSurface() || !allowed()) return
        val map = surface == PointerSurface.MAP
        val pkg = if (map) defaultMapComponent(ctx)?.packageName ?: return else NetEaseCarEdition.CAR
        val display = if (map) mapDisplayId else activeAppDisplayId()
        val size = hintDisplaySize(display) ?: return
        val generation = sessionGeneration()
        val presentation = presentationRevision()
        val railGeneration = appRailFrame?.sceneGeneration ?: return
        val hi = !map && renderer.isActiveAppHi()
        val client = io.github.shaonialife.cardeck.SessionController.currentClient
        val guarded = client != null && io.github.shaonialife.cardeck.airplay.BmwControlIapCompatibility.matches(client.receiverIdentity())
        val grant = client?.controllerInputRevision
        fun current() = allowed() && composer === renderer && isCurrentSession(generation) &&
            presentationRevision() == presentation && appRailFrameCurrent(railGeneration) && pointerSurface() == surface &&
            (!map || isMapPackage(pkg)) && hintDisplaySize(display) == size &&
            client === io.github.shaonialife.cardeck.SessionController.currentClient &&
            client?.cancelled != true && (!guarded || grant != null && client?.controllerInputRevision == grant)
        if (!current() || !appToolPending.compareAndSet(false, true)) return
        val revision = pointerRevision.get()
        setAppRailExpanded(false, railGeneration)
        Bg.run("car-surface-pointer") {
            try {
                val target = projectedForeground(generation, presentation, display, hi)
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    if (!current() || pointerRevision.get() != revision) return@post
                    if (target == null || target.pkg != pkg) {
                        showPointerNotice("应用正在打开，请稍后再试", pointerHint = false)
                        return@post
                    }
                    pointerGrant = ::current
                    if (!map) rotaryMusicScene = railGeneration
                    renderer.appPointer = CarAppPoint(target, size.first / 2, size.second / 2, surface, size.first, size.second)
                    appToolNotice(target, "旋转左右移动 · 按下换纵向 · 方向键可直移 · 返回退出", pointerHint = true)
                }
            } finally { appToolPending.set(false) }
        }
    }

    private fun routeSurfacePointer(renderer: DualDisplayComposer, point: CarAppPoint, input: CarControllerInput, allowed: () -> Boolean) {
        if (!allowed() || pointerGrant?.invoke() != true || input.action == CarControllerAction.BACK) {
            cancelAppPointer()
            return
        }
        if (input.action != CarControllerAction.CONFIRM) {
            renderer.appPointer = point.steer(input.action, input.steps)
            return
        }
        if (point.axis == PointerAxis.HORIZONTAL) {
            renderer.appPointer = point.copy(axis = PointerAxis.VERTICAL)
            appToolNotice(point.target, "旋转上下移动 · 按下点击 · 返回退出", pointerHint = true)
            return
        }
        if (!appToolPending.compareAndSet(false, true)) return
        val target = point.target
        fun current() = renderer.appPointer === point && composer === renderer && pointerGrant?.invoke() == true && allowed()
        Bg.run("car-pointer-click") {
            try {
                if (!current()) return@run
                // A fast move and press can arrive within a single rendered frame.
                val until = SystemClock.uptimeMillis() + 220
                while (renderer.drawnAppPointer !== point && current() && SystemClock.uptimeMillis() < until) {
                    SystemClock.sleep(12)
                }
                if (renderer.drawnAppPointer !== point || !current()) return@run
                val top = projectedForeground(target.generation, target.revision, target.display, target.hi)
                if (top?.pkg != target.pkg || !current() || renderer.drawnAppPointer !== point) return@run
                if (CarInputClient.service?.tap(target.display, point.x, point.y) != true) return@run
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    if (current()) {
                        renderer.appPointer = point.copy(axis = PointerAxis.HORIZONTAL)
                        appToolNotice(target, "已点击 · 旋转左右移动 · 返回退出", pointerHint = true)
                    }
                }
            } finally { appToolPending.set(false) }
        }
    }

    internal fun routeAppPointer(input: CarControllerInput, allowed: () -> Boolean): Boolean {
        val renderer = composer ?: return false
        val point = renderer.appPointer
        if (point == null) {
            if ((input.action == CarControllerAction.NEXT || input.action == CarControllerAction.PREVIOUS) &&
                pointerSurface() == PointerSurface.NETEASE && appRailFrame?.expanded == false &&
                appRailFrame?.sceneGeneration != rotaryMusicScene) {
                startSurfacePointer(PointerSurface.NETEASE, allowed)
                return true
            }
            return false
        }
        if (point.surface != PointerSurface.VIDEO) {
            routeSurfacePointer(renderer, point, input, allowed)
            return true
        }
        val target = point.target
        val area = appAreaRect() ?: return false
        val width = area.width().toInt().coerceAtLeast(1)
        val height = area.height().toInt().coerceAtLeast(1)
        if (pointerGrant?.invoke() != true || dockVideoBackTarget() != target || !allowed()) {
            cancelAppPointer()
            return true
        }
        when (input.action) {
            CarControllerAction.BACK -> cancelAppPointer()
            CarControllerAction.LEFT, CarControllerAction.RIGHT,
            CarControllerAction.UP, CarControllerAction.DOWN ->
                renderer.appPointer = point.move(input.action, input.steps, width, height)
            else -> {
                if (renderer.drawnAppPointer !== point || !appToolPending.compareAndSet(false, true)) return true
                fun current() = allowed() && pointerGrant?.invoke() == true && renderer.appPointer === point &&
                    renderer.drawnAppPointer === point && dockVideoBackTarget() == target
                Bg.run("cheyu-pointer") {
                    try {
                        if (!current() || videoForeground(target.generation, target.revision, target.display, target.hi) != target ||
                            !current()) return@run
                        val size = hintDisplaySize(target.display) ?: return@run
                        val x = (point.x.toLong() * size.first / width).toInt().coerceIn(0, size.first - 1)
                        val y = (point.y.toLong() * size.second / height).toInt().coerceIn(0, size.second - 1)
                        val svc = CarInputClient.service ?: return@run
                        when (input.action) {
                            CarControllerAction.CONFIRM -> {
                                if (current()) svc.tap(target.display, x, y)
                            }
                            CarControllerAction.NEXT, CarControllerAction.PREVIOUS -> {
                                val height = size.second
                                val width = size.first
                                if (height < 48 || width < 24) return@run
                                val marginY = height / 14
                                val span = (height * (0.22f + 0.07f * (input.steps.coerceIn(1, 6) - 1))).toInt()
                                val down = input.action == CarControllerAction.NEXT
                                val startY = if (down) y.coerceIn(marginY + span, height - marginY)
                                    else y.coerceIn(marginY, height - marginY - span)
                                val column = x.coerceIn(width / 40, width - 1 - width / 40)
                                if (current()) svc.swipe(target.display, column, startY, column, startY + if (down) -span else span, 240)
                            }
                            else -> Unit
                        }
                    } finally { appToolPending.set(false) }
                }
            }
        }
        return true
    }

    private fun videoForeground(generation: Long, revision: Long, display: Int, hi: Boolean): VideoBarControls.Target? {
        if (dashboardMode || mapFullscreen) return null
        return projectedForeground(generation, revision, display, hi)?.takeIf { it.pkg in VideoBarControls.packages }
    }

    private fun projectedForeground(generation: Long, revision: Long, display: Int, hi: Boolean): VideoBarControls.Target? {
        if (display <= 0) return null
        val top = Shell.exec(
            "dumpsys -t 1 activity activities | ${CarAppForeground.ACTIVITY_FILTER}",
            timeoutMs = 1500,
        )
        if (!top.ok || top.output.contains("DUMP TIMEOUT")) return null
        val active = CarAppForeground.topOnDisplay(top.output, display) ?: return null
        return VideoBarControls.Target(generation, revision, display, hi, active.component, active.task)
    }

    /** SurfaceView evidence must name this foreground activity, including on single-activity players. */
    private fun hasVideoSurface(target: VideoBarControls.Target): Boolean {
        val name = target.component.substringAfter('/').substringAfterLast('.')
        if (name.contains("Player", true) || name.contains("VideoPlay", true) || name.contains("PlayVideo", true)) return true
        val pkg = shellArgument(target.pkg + "/")
        val activity = shellArgument(name)
        return Shell.exec(
            "dumpsys -t 1 SurfaceFlinger --list | grep -F $pkg | grep -F $activity | grep -Em1 'SurfaceView|VideoSurface'",
            timeoutMs = 1500,
        ).let { it.ok && it.output.isNotBlank() }
    }

    private fun monitorVideo(generation: Long, renderer: DualDisplayComposer) = Bg.run("video-bar-controls") {
        val motion = VideoBarControls.Motion()
        var previous: VideoBarControls.Target? = null
        var visibleFor: String? = null
        fun live() = isCurrentSession(generation) && composer === renderer
        while (live()) {
            var candidate: VideoBarControls.Target? = null
            val applied = runCatching {
                val hi = renderer.isActiveAppHi()
                val display = if (hi) appHiDisplayId else appDisplayId
                val current = videoForeground(generation, presentationRevision(), display, hi) ?: return@runCatching false
                if (current != previous) motion.reset()
                candidate = current
                // The native feed fills the display and has its own controls.
                if (current.pkg == CarVideoSources.CHEYU) return@runCatching false
                val media = MediaSessionsState.forPackage(current.pkg)
                val playing = media?.reportedPlaying
                if (playing == false || (playing == null && !hasVideoSurface(current))) {
                    motion.reset()
                    return@runCatching false
                }
                if (!live() || presentationRevision() != current.revision || hi != renderer.isActiveAppHi()) return@runCatching false
                val canPause = MediaSessionsState.accessGranted && TargetedMediaControls.supported(media, TargetedMediaControls.Command.PAUSE)
                renderer.sampleVideoControls(current, playing, canPause, motion)
            }.getOrElse { motion.reset(); false }
            if (!applied) renderer.clearVideoControls()
            if (live()) {
                val nextTarget = candidate?.takeIf { YoukuDockBack.supports(it.pkg) }
                if (dockVideoTarget != nextTarget) {
                    dockVideoTarget = nextTarget
                    notifyRunningAppsChanged()
                }
                val point = renderer.appPointer
                if (point != null && ((point.surface == PointerSurface.VIDEO && point.target != nextTarget) || pointerGrant?.invoke() != true)) {
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        if (composer === renderer && renderer.appPointer === point &&
                            ((point.surface == PointerSurface.VIDEO && point.target != dockVideoBackTarget()) || pointerGrant?.invoke() != true)) cancelAppPointer()
                    }
                }
            }
            previous = candidate
            val visible = candidate?.pkg?.takeIf { applied }
            if (visible != visibleFor && live()) {
                logSink?.invoke(if (visible == null) "VIDEO: 收起黑边按键" else "VIDEO: $visible 播放黑边按键已显示")
                visibleFor = visible
            }
            Thread.sleep(if (candidate != null) 450L else 2000L)
        }
    }

    internal fun videoButtonAt(x: Float, y: Float, verifyDown: Boolean = false): VideoBarControls.Hit? {
        val renderer = composer ?: return null
        val hit = renderer.videoButtonAt(x, y) ?: return null
        if (!verifyDown) return hit
        // Only a potential button DOWN pays for a fresh frame. The HID reader is off the UI thread.
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) return null
        return hit.takeIf { runCatching { renderer.videoButtonStillVisible(it, 65L) }.getOrDefault(false) }
    }

    internal fun tapVideoButton(hit: VideoBarControls.Hit) {
        val renderer = composer ?: return
        val target = hit.target
        val ctx = appContextRef ?: return
        val media = MediaSessionsState.forPackage(target.pkg)
        fun live() = composer === renderer && isCurrentSession(target.generation) && presentationRevision() == target.revision &&
            renderer.isActiveAppHi() == target.hi && activeAppDisplayId() == target.display && !dashboardMode && !mapFullscreen
        Bg.run("video-button") {
            if (!live() || videoForeground(target.generation, target.revision, target.display, target.hi) != target) return@run
            if (MediaSessionsState.forPackage(target.pkg)?.reportedPlaying == false ||
                !runCatching { renderer.videoButtonStillVisible(hit) }.getOrDefault(false) || !live()
            ) return@run
            when (hit.button.action) {
                VideoBarControls.Action.BACK -> CarInputClient.service?.sendNavigationKey(target.display, android.view.KeyEvent.KEYCODE_BACK, false)
                VideoBarControls.Action.DESKTOP -> openControllerAppList { composer === renderer && isCurrentSession(target.generation) }
                VideoBarControls.Action.PAUSE -> if (media != null) TargetedMediaControls.send(ctx, media, TargetedMediaControls.Command.PAUSE)
            }
            renderer.clearVideoControls()
        }
    }

    /**
     * 让应用屏**忽略应用请求的方向**（保持虚拟屏创建时的横/竖形态）。
     *
     * 命令只接受 true/1/false/0 —— 传 `reset` 会报
     * `Error: expecting true, 1, false, 0, but we get reset` 且**只写 stderr**，
     * 而 `Shell.exec` 不读 stderr，于是静默无效（本方法的前身就是这么写的：
     * 方向策略从未生效，头条把 AppHi 屏整块旋转成竖屏）。因此这里写完必须读回校验。
     */
    private fun applyIgnoreOrientationRequest(vararg ids: Int) {
        val targets = ids.filter { it >= 0 }
        if (targets.isEmpty()) return
        val failed = targets.filter { id -> !setIgnoreOrientationRequest(id, true) }
        if (failed.isEmpty()) {
            logSink?.invoke("LAUNCHER: 应用屏已忽略方向请求 ${targets.joinToString("/")}（防竖屏应用旋转虚拟屏）")
        } else {
            logSink?.invoke(
                "LAUNCHER: ⚠ 应用屏忽略方向请求失败 $failed（读回非 true）" +
                    "——竖屏应用可能旋转虚拟屏，导致画面比例异常与触摸漂移",
            )
        }
    }

    /**
     * 设置单个屏的忽略方向策略。
     *
     * @param verify true 时读回校验（**仅用于会话建立路径**——那条路径本就在后台线程，
     *   且策略不生效会导致整屏旋转、必须确认）。清理路径传 false，避免触发一连串
     *   shell 往返（那是 ANR 根因，2026-10-18）。
     * @return verify=false 时恒为 true（只表示命令已投递）
     */
    private fun setIgnoreOrientationRequest(
        displayId: Int,
        enabled: Boolean,
        verify: Boolean = true,
    ): Boolean {
        if (displayId < 0) return true
        val value = if (enabled) "true" else "false"
        Shell.exec("cmd window set-ignore-orientation-request -d $displayId $value", timeoutMs = 3_000)
        if (!verify) return true
        val readBack =
            Shell
                .exec("cmd window get-ignore-orientation-request -d $displayId", timeoutMs = 3_000)
                .output
        return readBack.contains(value)
    }

    data class AppEntry(
        val component: ComponentName,
        val label: String,
        val icon: Drawable,
    )
}
