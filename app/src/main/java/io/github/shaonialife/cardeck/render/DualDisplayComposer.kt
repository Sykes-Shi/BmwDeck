package io.github.shaonialife.cardeck.render

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.util.Log
import android.view.Surface
import io.github.shaonialife.cardeck.launcher.PointerAxis
import io.github.shaonialife.cardeck.launcher.PointerSurface
import io.github.shaonialife.cardeck.launcher.VirtualLauncher
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 仪表盘卡片边距（流像素）——地图 tile 与音乐卡共用的契约值，四方统一引用：
 * 本类 SPLIT 绘制矩形、VirtualLauncher 建屏 tile 尺寸、GridActivity 音乐卡布局、
 * TouchRouter tile 触摸命中域。此前 16 在四个文件各自定义/裸写、仅靠注释结盟，
 * 改一处即静默错位（触摸命中域/卡片布局/绘制矩形三者不一致，坏味道审查 P1 收敛）。
 */
const val CARD_MARGIN_PX = 16

/**
 * 仪表盘分屏中缝宽（流像素）——地图 tile 与音乐卡之间**视觉**缝隙，几何契约同
 * [CARD_MARGIN_PX]：tile 内容侧边缘 = 把手中心 − DASH_GAP_PX/2，音乐卡内容侧
 * 边缘 = 把手中心 + DASH_GAP_PX/2（VirtualLauncher.dashSplitGeom 统一推导）。
 */
const val DASH_GAP_PX = 24f

/**
 * 分屏把手**触达**宽（流像素）：把手 View 宽度与 TouchRouter 粘性路由域按此值，
 * 比 [DASH_GAP_PX] 宽——两侧各溢出 (TOUCH−GAP)/2 压在卡片上扩大触控目标
 * （音乐卡侧把手叠在其上层；地图侧溢出段被 tile 盖住不可见但可触摸——
 * 视觉与触摸分层，2026-10-22 用户反馈「中缝太宽」的解法）。
 */
const val DASH_HANDLE_TOUCH_PX = 60f

/**
 * 双虚拟屏 GL 合成器：dock 屏 + 应用屏（原生 / 超采样两块，按活动切换）→ 拼接输出到编码器输入 Surface。
 *
 * 三路 SurfaceTexture 作为各虚拟屏的输出；GL 线程轮询新帧标志，有新帧即重绘合成画面。
 * 应用区同一时刻只画两块应用屏中的**活动**一块（[requestActiveApp] 切换；超采样屏
 * 等其画出首帧再切换，避免闪黑）。两块应用屏的内容持续消费（纹理保持最新）。
 * 输入 Surface 在 EGL/纹理就绪后经 [onSurfacesReady] 交给调用方去 createVirtualDisplay。
 */
class DualDisplayComposer(
    private val output: Surface,
    frameWidth: Int,
    frameHeight: Int,
    /** true：dock 是底部横条（竖屏车机）；false：dock 是左侧竖条（横屏车机）。 */
    private val dockAtBottom: Boolean = false,
    private val appDensityDpi: Int = 160,
    viewport: ProjectionArea? = null,
) {
    private val outWidth = viewport?.width ?: frameWidth
    private val outHeight = viewport?.height ?: frameHeight
    private val glLeft = viewport?.left ?: 0
    private val glBottom = viewport?.glBottom(frameHeight) ?: 0

    /** 仪表盘↔桌面滑动进度（0=tile 原位，1=完全滑出左侧），由 GridActivity 随滑动驱动。 */
    @Volatile
    var tileSlideFraction: Float = 0f

    /**
     * 地图 tile 把手侧边缘覆盖值（流像素，顶部原点；横屏=tile 右缘 x、竖屏=tile
     * 下缘 y）。>0 时替代 SPLIT 公式值——拖动分屏把手时由 VirtualLauncher 逐帧写入，
     * **只改绘制矩形（纹理整幅拉伸），不动 buffer、不动虚拟屏**；松手 commit 才真实
     * resize。≤0 = 用默认中线公式。语义与 [tileSlideFraction] 同类：连续视觉态。
     */
    @Volatile
    private var tileEdgeOverride = -1f

    fun setTileEdgeOverride(edgePx: Float) {
        tileEdgeOverride = edgePx
    }

    /**
     * 目标帧率（30/60，合成出帧节奏上限；「显示」设置运行中实时切换）。
     * 有新输入帧时按 1000/targetFps 节流；静止画面保底 30fps 心跳（编码器不能断粮）。
     */
    @Volatile
    var targetFps: Int = 30

    companion object {
        private const val TAG = "DualComposer"
        private const val EGL_RECORDABLE_ANDROID = 0x3142

        private const val TILE_CORNER_RADIUS = 24f

        /** 2D 纹理程序用的单位纹理矩阵（Bitmap 已按目标方向摆好顶点）。 */
        private val IDENTITY_ST =
            floatArrayOf(
                1f,
                0f,
                0f,
                0f,
                0f,
                1f,
                0f,
                0f,
                0f,
                0f,
                1f,
                0f,
                0f,
                0f,
                0f,
                1f,
            )
    }

    internal val rotaryBrightnessProbe = RotaryBrightnessProbe { width, y, row ->
        GLES20.glReadPixels(glLeft, glBottom + y, width, 1, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, row)
        GLES20.glGetError() == GLES20.GL_NO_ERROR
    }
    private val running = AtomicBoolean(false)
    @Volatile private var glThread: Thread? = null

    // EGL context and input textures always stay on their owner thread.
    private class OutputChange(val target: Surface?) {
        val done = CountDownLatch(1)
        @Volatile var ok = false
    }
    private val outputChanges = java.util.concurrent.ArrayBlockingQueue<OutputChange>(1)

    fun suspendOutput(): Boolean = changeOutput(null)
    fun resumeOutput(surface: Surface): Boolean = surface.isValid && changeOutput(surface)

    @Synchronized
    private fun changeOutput(target: Surface?): Boolean {
        val thread = glThread ?: return false
        if (!running.get() || !thread.isAlive || Thread.currentThread() === thread) return false
        val request = OutputChange(target)
        if (!outputChanges.offer(request)) return false
        val completed = try {
            request.done.await(1200, java.util.concurrent.TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
        if (!completed) {
            outputChanges.remove(request)
            stop()
        }
        return completed && request.ok
    }

    /** start() 的就绪闩：GL 交付输入 Surface 后放行（注意不能等合成循环退出） */
    @Volatile
    private var startLatch: CountDownLatch? = null

    /** 是否创建了超采样应用屏（start 时根据传入尺寸确定）。 */
    @Volatile
    private var hasHiInput = false

    /** 是否创建了地图屏输入（start 时根据传入尺寸确定）。 */
    @Volatile
    private var hasMapInput = false

    /** 当前应用区显示的是超采样屏（true）还是原生屏（false）。触摸路由以它为准。 */
    @Volatile
    private var activeAppHi = false

    private data class VideoControls(
        val target: VideoBarControls.Target,
        val buttons: List<VideoBarControls.Button>,
        val expires: Long,
    )

    @Volatile private var videoControls: VideoControls? = null
    @Volatile private var drawnControls: VideoControls? = null

    internal fun clearVideoControls() {
        videoControls = null
        drawnControls = null
    }

    private fun matchesVideoTarget(target: VideoBarControls.Target) =
        running.get() && activeAppHi == target.hi && pendingTargetHi == null &&
            tileLayout == TileLayout.HIDDEN && !VirtualLauncher.dashboardMode && !VirtualLauncher.mapFullscreen &&
            VirtualLauncher.isCurrentSession(target.generation) && VirtualLauncher.presentationRevision() == target.revision

    private fun currentVideoControls() = videoControls?.takeIf {
        matchesVideoTarget(it.target) && overlayCard == null && shortcutNotice == null &&
            android.os.SystemClock.uptimeMillis() < it.expires
    }

    internal fun videoButtonAt(x: Float, y: Float): VideoBarControls.Hit? {
        val shown = drawnControls ?: return null
        val current = currentVideoControls() ?: return null
        if (shown.target != current.target || shown.buttons != current.buttons) return null
        return shown.buttons.firstOrNull { it.contains(x, y) }?.let { VideoBarControls.Hit(shown.target, it) }
    }

    /** Worker only. PixelCopy owns the destination until a successful return. */
    private fun readVideoBars(hi: Boolean, timeoutMs: Long = 450L): Pair<IntArray, VideoBarControls.Bars>? {
        val input = (if (hi) appHi else appInput) ?: return null
        val probe = Bitmap.createBitmap(VideoBarControls.WIDTH, VideoBarControls.HEIGHT, Bitmap.Config.ARGB_8888)
        SurfaceFrameCopy.copyInto(input.surface, probe, java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(timeoutMs))
        try {
            val pixels = IntArray(probe.width * probe.height)
            probe.getPixels(pixels, 0, probe.width, 0, 0, probe.width, probe.height)
            val bars = VideoBarControls.detect(pixels, input.geometry.width.toFloat() / input.geometry.height)
            return bars?.let { pixels to it }
        } finally {
            probe.recycle()
        }
    }

    private fun videoButtons(bars: VideoBarControls.Bars, canPause: Boolean): List<VideoBarControls.Button> {
        val frame = drawnAppRail ?: return VideoBarControls.buttons(bars, appLeft, outWidth, projectedAppHeight, canPause)
        return VideoBarControls.buttons(bars, frame.contentLeft, frame.contentRight, frame.contentHeight, canPause)
            .map { it.copy(top = it.top + frame.contentTop, bottom = it.bottom + frame.contentTop) }
            .filterNot { b -> frame.containsDock(((b.left + b.right) / 2).toInt(), ((b.top + b.bottom) / 2).toInt()) }
    }

    internal fun sampleVideoControls(
        target: VideoBarControls.Target, playing: Boolean?, canPause: Boolean, motion: VideoBarControls.Motion,
    ): Boolean {
        val frame = readVideoBars(target.hi)
        if (frame == null) {
            motion.reset()
            return false
        }
        val now = android.os.SystemClock.uptimeMillis()
        if (!motion.playing(frame.first, frame.second, now, playing) || !matchesVideoTarget(target)) return false
        val buttons = videoButtons(frame.second, canPause)
        if (buttons.isEmpty()) return false
        videoControls = VideoControls(target, buttons, now + 1500L)
        overlayDirty = true
        return true
    }

    /** Verify the original picture one last time before a queued button tap executes. */
    internal fun videoButtonStillVisible(hit: VideoBarControls.Hit) = videoButtonStillVisible(hit, 450L)

    internal fun videoButtonStillVisible(hit: VideoBarControls.Hit, timeoutMs: Long): Boolean {
        val current = currentVideoControls() ?: return false
        if (current.target != hit.target || hit.button !in current.buttons) return false
        val bars = readVideoBars(hit.target.hi, timeoutMs)?.second ?: return false
        val canPause = current.buttons.any { it.action == VideoBarControls.Action.PAUSE }
        return hit.button in videoButtons(bars, canPause) &&
            currentVideoControls()?.target == hit.target
    }

    @Volatile internal var appPointer: io.github.shaonialife.cardeck.launcher.CarAppPoint? = null
        set(value) { field = value; overlayDirty = true }
    @Volatile internal var mapCardFocused = false
    @Volatile internal var appPointerHint: OverlayCard? = null
    @Volatile internal var drawnAppPointer: io.github.shaonialife.cardeck.launcher.CarAppPoint? = null
        private set

    private data class AppRail(val expanded: Boolean, val fullscreenBuffer: Boolean, val sceneGeneration: Long, val grid: Boolean)
    @Volatile private var appRail: AppRail? = null
    @Volatile internal var drawnAppRail: AppRailFrame? = null
        private set

    internal fun setAppRail(eligible: Boolean, expanded: Boolean, fullscreenBuffer: Boolean, sceneGeneration: Long = 0, grid: Boolean = false) {
        val next = if (eligible) AppRail(expanded, fullscreenBuffer, sceneGeneration, grid) else null
        if (next != appRail) {
            appRail = next
            overlayDirty = true
        }
    }

    @Volatile private var appLeft = 0
    @Volatile private var projectedAppHeight = 0

    @Volatile private var drawnGrid: GridFrameFence? = null
    @Volatile private var firstFramePresented = false

    /** The view has committed its first draw. Latch a fresh buffer from that same display next. */
    internal fun gridWindowDrawn(hi: Boolean): Boolean {
        if (firstFramePresented) return false
        val input = (if (hi) appHi else appInput) ?: return false
        drawnGrid = GridFrameFence(hi, input.frameCount)
        return true
    }

    /** 待切换的目标屏（true=超采样屏；null=无待切换）；切屏等目标出帧，避免闪黑/闪旧帧。 */
    @Volatile
    private var pendingTargetHi: Boolean? = null

    @Volatile
    private var pendingBaseFrame = 0

    @Volatile
    private var pendingSince = 0L

    /**
     * 叠加卡片（输出画面坐标，顶部原点）。由调用方在后台线程生成位图后设置；
     * GL 线程负责上传纹理并绘制在最上层。触控命中用同一坐标，见 [OverlayCard.contains]。
     */
    @Volatile
    var overlayCard: OverlayCard? = null
        set(value) {
            field = value
            overlayDirty = true
        }
    @Volatile var shortcutNotice: OverlayCard? = null
        set(value) {
            field = value
            overlayDirty = true
        }

    @Volatile
    private var overlayDirty = false

    /** 已上传纹理对应的卡片（仅 GL 线程访问）。 */
    private var uploadedOverlay: OverlayCard? = null

    /** 叠加卡片纹理（0 = 尚未创建，仅 GL 线程访问）。 */
    private var overlayTexture = 0
    private var touchTexture = 0
    private var touchStep = -1

    /** 超采样输入（GL 线程创建；start() 返回后对其他线程安全可读）。 */
    @Volatile
    private var appHi: Input? = null

    /** 原生应用屏输入（同上；requestActiveApp 读其帧号作切换判据）。 */
    @Volatile
    private var appInput: Input? = null

    /** 地图屏输入（GL 线程创建）。 */
    @Volatile
    private var mapInput: Input? = null

    @Volatile
    var onSurfacesReady: ((dock: Surface, app: Surface, appHi: Surface?, map: Surface?) -> Unit)? = null

    @Throws(IllegalStateException::class)
    fun start(
        dockWidthPx: Int,
        dockHeightPx: Int,
        appWidthPx: Int,
        appHeightPx: Int,
        appHiWidthPx: Int = 0,
        appHiHeightPx: Int = 0,
        mapWidthPx: Int = 0,
        mapHeightPx: Int = 0,
    ) {
        if (running.getAndSet(true)) return
        appLeft = if (dockAtBottom) 0 else dockWidthPx
        projectedAppHeight = if (dockAtBottom) outHeight - dockHeightPx else outHeight
        hasHiInput = appHiWidthPx > 0 && appHiHeightPx > 0
        hasMapInput = mapWidthPx > 0 && mapHeightPx > 0
        val ready = CountDownLatch(1)
        startLatch = ready
        var failure: IllegalStateException? = null
        glThread =
            Thread({
                try {
                    runGl(dockWidthPx, dockHeightPx, appWidthPx, appHeightPx, appHiWidthPx, appHiHeightPx, mapWidthPx, mapHeightPx)
                } catch (error: IllegalStateException) {
                    failure = error
                } finally {
                    running.set(false)
                    outputChanges.poll()?.done?.countDown()
                    ready.countDown()
                }
            }, "dual-composer").apply {
                isDaemon = true
                start()
            }
        ready.await()
        failure?.let {
            running.set(false)
            throw it
        }
    }

    /**
     * 切换应用区显示：false=原生屏，true=超采样屏。目标屏出帧后生效（期间继续显示原
     * 画面）：等待「目标屏帧号前进」（新应用首帧）；600ms 兜底（目标屏有历史内容时
     * 平滑切换）；2s 超时兜底（目标屏迟迟不出帧也要把画面切过去）。
     * 无超采样屏（未创建）时恒为原生屏。
     */
    internal fun nativeAppFrame(): Int = appInput?.frameCount ?: 0

    fun requestActiveApp(hi: Boolean) = requestActiveApp(hi, null)

    internal fun requestActiveApp(hi: Boolean, frameBeforeLaunch: Int?) {
        val target = if (!hasHiInput) false else hi
        if (activeAppHi == target && pendingTargetHi == null) return
        val targetInput = if (target) appHi else appInput
        pendingBaseFrame = frameBeforeLaunch ?: targetInput?.frameCount ?: 0
        pendingSince = android.os.SystemClock.uptimeMillis()
        pendingTargetHi = target
        if (!hasHiInput) {
            // 无超采样屏：无需等待，直接生效
            activeAppHi = false
            pendingTargetHi = null
        }
    }

    /** 应用区当前活动屏（触摸路由/坐标换算以此为准）。 */
    fun isActiveAppHi(): Boolean = activeAppHi

    /**
     * 地图屏（tile）布局状态：HIDDEN=普通桌面；SPLIT=采样画面中央带区映射到
     * 应用区左半（地图中心≈车辆位置，裁剪语义正确）；FULLSCREEN=整个应用区。
     * 地图屏始终以全屏尺寸创建（应用窗口稳定，任务不迁移），分/全屏只是采样几何。
     */
    enum class TileLayout { HIDDEN, SPLIT, FULLSCREEN }

    @Volatile
    private var tileLayout = TileLayout.HIDDEN

    @Volatile
    private var lastPortraitTileDiag = 0L

    private fun launcherDashHint(): Boolean =
        try {
            VirtualLauncher.dashboardMode
        } catch (_: Throwable) {
            false
        }

    fun dashboardMapStatus(): String =
        "layout=$tileLayout frames=${mapInput?.frameCount ?: 0} slide=$tileSlideFraction"

    /** 切换地图 tile 布局。 */
    fun setTileLayout(layout: TileLayout) {
        tileLayout = layout
    }

    /**
     * 地图屏动态 resize 后同步消费端 buffer 尺寸。VirtualDisplay.resize 只改系统侧
     * 显示设备——SurfaceTexture 的 defaultBufferSize 仍锁在创建时的旧尺寸，投影会把
     * 新尺寸内容画进旧 buffer 的左上区域（tile 内容偏居左、宽度只剩比例值、右侧全黑）。
     */
    fun resizeMapInput(
        width: Int,
        height: Int,
    ) {
        resizeInput(mapInput, width, height)
    }

    internal fun resizeAppInput(hi: Boolean, width: Int, height: Int) =
        resizeInput(if (hi) appHi else appInput, width, height)

    private fun resizeInput(input: Input?, width: Int, height: Int) {
        if (input == null || width <= 0 || height <= 0) return
        input.surfaceTexture.setDefaultBufferSize(width, height)
        input.geometry = InputSize(width, height)
        overlayDirty = true
    }

    fun stop() {
        if (!running.getAndSet(false)) return
        clearVideoControls()
        glThread?.interrupt()
        glThread = null
    }

    private data class InputSize(val width: Int, val height: Int)

    private class Input(
        val texture: Int,
        val surfaceTexture: SurfaceTexture,
        val surface: Surface,
        @Volatile var geometry: InputSize,
    ) {
        @Volatile
        var hasNewFrame = false

        /** 是否已产出过至少一帧（未产出的输入不参与绘制，避免空纹理） */
        @Volatile
        var hasContent = false

        /** 累计产出帧数（活动屏切换的「已出帧」判据）。 */
        @Volatile
        var frameCount = 0
    }

    private fun runGl(
        dockW: Int,
        dockH: Int,
        appW: Int,
        appH: Int,
        hiW: Int,
        hiH: Int,
        mapW: Int,
        mapH: Int,
    ) {
        val startAt = android.os.SystemClock.elapsedRealtime()
        drawnGrid = null
        firstFramePresented = false
        // ---- EGL ----
        val display: EGLDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        checkEgl(display != EGL14.EGL_NO_DISPLAY, "eglGetDisplay")
        checkEgl(EGL14.eglInitialize(display, IntArray(2), 0, IntArray(2), 1), "eglInitialize")

        val attribs =
            intArrayOf(
                EGL14.EGL_RED_SIZE,
                8,
                EGL14.EGL_GREEN_SIZE,
                8,
                EGL14.EGL_BLUE_SIZE,
                8,
                EGL14.EGL_ALPHA_SIZE,
                8,
                EGL14.EGL_RENDERABLE_TYPE,
                EGL14.EGL_OPENGL_ES2_BIT,
                EGL_RECORDABLE_ANDROID,
                1,
                EGL14.EGL_NONE,
            )
        val configs = arrayOfNulls<EGLConfig>(1)
        val num = IntArray(1)
        checkEgl(
            EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, num, 0) && num[0] > 0,
            "eglChooseConfig",
        )
        val context: EGLContext =
            EGL14.eglCreateContext(
                display,
                configs[0],
                EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE),
                0,
            )
        checkEgl(context != EGL14.EGL_NO_CONTEXT, "eglCreateContext")
        var outputSurface: EGLSurface =
            EGL14.eglCreateWindowSurface(
                display,
                configs[0],
                output,
                intArrayOf(EGL14.EGL_NONE),
                0,
            )
        checkEgl(outputSurface != EGL14.EGL_NO_SURFACE, "eglCreateWindowSurface")
        checkEgl(
            EGL14.eglMakeCurrent(display, outputSurface, outputSurface, context),
            "eglMakeCurrent",
        )

        // ---- 输入纹理 ----
        fun newInput(
            width: Int,
            height: Int,
        ): Input {
            val tex = IntArray(1)
            GLES20.glGenTextures(1, tex, 0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex[0])
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            val st = SurfaceTexture(tex[0])
            st.setDefaultBufferSize(width, height)
            val input = Input(tex[0], st, Surface(st), InputSize(width, height))
            st.setOnFrameAvailableListener { input.hasNewFrame = true }
            return input
        }

        val dock = newInput(dockW, dockH)
        val app = newInput(appW, appH).also { appInput = it }
        val hi = if (hasHiInput) newInput(hiW, hiH).also { appHi = it } else null
        val map = if (hasMapInput) newInput(mapW, mapH).also { mapInput = it } else null

        // ---- 着色器 ----
        val program = buildProgram(oes = true)
        GLES20.glUseProgram(program)
        val aPos = GLES20.glGetAttribLocation(program, "aPos")
        val aTexCoord = GLES20.glGetAttribLocation(program, "aTexCoord")
        val uSTMatrix = GLES20.glGetUniformLocation(program, "uSTMatrix")
        val uTexture = GLES20.glGetUniformLocation(program, "uTexture")
        val uClipEnabled = GLES20.glGetUniformLocation(program, "uClipEnabled")
        val uClipRect = GLES20.glGetUniformLocation(program, "uClipRect")
        val uClipRadius = GLES20.glGetUniformLocation(program, "uClipRadius")
        GLES20.glUniform1i(uTexture, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)

        val matrix = FloatArray(16)

        // ---- 叠加卡片着色器（普通 2D 纹理；Bitmap 由 Canvas 预排版）----
        val overlayProgram = buildProgram(oes = false)
        val oaPos = GLES20.glGetAttribLocation(overlayProgram, "aPos")
        val oaTexCoord = GLES20.glGetAttribLocation(overlayProgram, "aTexCoord")
        val ouSTMatrix = GLES20.glGetUniformLocation(overlayProgram, "uSTMatrix")
        val ouTexture = GLES20.glGetUniformLocation(overlayProgram, "uTexture")

        val ouSource = GLES20.glGetUniformLocation(overlayProgram, "uSource")
        val ouVideo = GLES20.glGetUniformLocation(overlayProgram, "uVideo")
        val ouRect = GLES20.glGetUniformLocation(overlayProgram, "uRect")
        val ouSourceMatrix = GLES20.glGetUniformLocation(overlayProgram, "uSourceMatrix")
        val pointerTextures = mutableMapOf<PointerAxis, Int>()
        val handleTextures = mutableMapOf<Pair<Int, Boolean>, Int>()
        val buttonTextures = mutableMapOf<VideoBarControls.Action, Int>()

        fun uploadBitmap(texture: Int, bitmap: Bitmap): Int {
            var id = texture
            if (id == 0) {
                val names = IntArray(1)
                GLES20.glGenTextures(1, names, 0)
                id = names[0]
            }
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
            android.opengl.GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
            return id
        }

        /** 上传/更新叠加卡片纹理（仅 GL 线程；卡片引用变化时才重新上传）。 */
        fun syncOverlayTexture(): OverlayCard? {
            val card =
                overlayCard ?: shortcutNotice ?: run {
                    uploadedOverlay = null
                    return null
                }
            if (card === uploadedOverlay && overlayTexture != 0) return card
            overlayTexture = uploadBitmap(overlayTexture, card.bitmap)
            uploadedOverlay = card
            return card
        }

        /**
         * 绘制叠加卡片。[left]/[top]/[right]/[bottom] 是输出画面坐标（顶部原点），
         * 这里转成 GL 底部原点；Bitmap 首行在顶部，故纹理 v 轴与顶点方向相反。
         */
        fun drawOverlay(
            texture: Int,
            left: Float,
            top: Float,
            right: Float,
            bottom: Float,
            videoInput: Input? = null,
            railFrame: AppRailFrame? = null,
        ) {
            GLES20.glUseProgram(overlayProgram)
            GLES20.glUniform1i(ouTexture, 0)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
            GLES20.glUniform1i(ouSource, 1)
            GLES20.glUniform1i(ouVideo, if (videoInput == null) 0 else 1)
            if (videoInput != null) {
                GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
                GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, videoInput.texture)
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
                videoInput.surfaceTexture.getTransformMatrix(matrix)
                GLES20.glUniformMatrix4fv(ouSourceMatrix, 1, false, matrix, 0)
                val x = railFrame?.contentLeft ?: appLeft
                val y = railFrame?.contentTop ?: 0
                val w = (railFrame?.contentWidth ?: (outWidth - appLeft)).toFloat()
                val h = (railFrame?.contentHeight ?: projectedAppHeight).toFloat()
                GLES20.glUniform4f(ouRect, (left - x) / w, 1f - (top - y) / h,
                    (right - x) / w, 1f - (bottom - y) / h)
            }
            GLES20.glEnable(GLES20.GL_BLEND)
            GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
            GLES20.glUniformMatrix4fv(ouSTMatrix, 1, false, IDENTITY_ST, 0)

            fun px(v: Float) = v / outWidth * 2f - 1f

            fun py(v: Float) = v / outHeight * 2f - 1f
            val yTop = outHeight - top
            val yBottom = outHeight - bottom
            val positions =
                floatBuffer(
                    px(left),
                    py(yBottom),
                    px(right),
                    py(yBottom),
                    px(left),
                    py(yTop),
                    px(right),
                    py(yTop),
                )
            // Bitmap v=0 在顶部：底部顶点取 v=1，顶部顶点取 v=0
            val coords = floatBuffer(0f, 1f, 1f, 1f, 0f, 0f, 1f, 0f)
            GLES20.glVertexAttribPointer(oaPos, 2, GLES20.GL_FLOAT, false, 0, positions)
            GLES20.glEnableVertexAttribArray(oaPos)
            GLES20.glVertexAttribPointer(oaTexCoord, 2, GLES20.GL_FLOAT, false, 0, coords)
            GLES20.glEnableVertexAttribArray(oaTexCoord)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glDisable(GLES20.GL_BLEND)
            // 恢复主着色器状态（后续帧继续用 OES 程序）
            GLES20.glUseProgram(program)
            GLES20.glUniform1i(uTexture, 0)
        }

        /** [u0]/[u1]：横向纹理采样区间（地图分屏时采样缓冲中央带区用）。 */
        fun drawInputUV(
            input: Input,
            x0: Float,
            x1: Float,
            y0: Float,
            y1: Float,
            u0: Float = 0f,
            u1: Float = 1f,
            cornerRadius: Float = 0f,
            v0: Float = 0f,
            v1: Float = 1f,
        ) {
            input.surfaceTexture.getTransformMatrix(matrix)
            GLES20.glUniformMatrix4fv(uSTMatrix, 1, false, matrix, 0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, input.texture)
            // 圆角裁剪：shader 用 gl_FragCoord（GL 底部原点）与 uClipRect 比较，
            // 故直接传顶点坐标（本函数 y 即 GL 坐标）。此前翻转成屏幕坐标——
            // 全高 tile（横屏）对称区间恰好重合未暴露；竖屏半高 tile 顶点区域
            // 与裁剪区域完全不相交，整块被 discard（「地图卡不可见」根因）
            if (cornerRadius > 0f) {
                GLES20.glUniform1i(uClipEnabled, 1)
                GLES20.glUniform4f(uClipRect, glLeft + x0, glBottom + y0, glLeft + x1, glBottom + y1)
                GLES20.glUniform1f(uClipRadius, cornerRadius)
            } else {
                GLES20.glUniform1i(uClipEnabled, 0)
            }

            // 像素坐标 → 裁剪坐标（GL 左下原点；纹理翻转由 uSTMatrix 处理，勿重复翻转）
            fun px(v: Float) = v / outWidth * 2f - 1f

            fun py(v: Float) = v / outHeight * 2f - 1f
            val positions =
                floatBuffer(
                    px(x0),
                    py(y0),
                    px(x1),
                    py(y0),
                    px(x0),
                    py(y1),
                    px(x1),
                    py(y1),
                )
            val coords = floatBuffer(u0, v0, u1, v0, u0, v1, u1, v1)
            GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, positions)
            GLES20.glEnableVertexAttribArray(aPos)
            GLES20.glVertexAttribPointer(aTexCoord, 2, GLES20.GL_FLOAT, false, 0, coords)
            GLES20.glEnableVertexAttribArray(aTexCoord)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        }

        fun drawInput(
            input: Input,
            x0: Float,
            x1: Float,
            y0: Float,
            y1: Float,
        ) = drawInputUV(input, x0, x1, y0, y1, u0 = 0f, u1 = 1f)

        fun drawAppRailContent(input: Input, frame: AppRailFrame) {
            val x0 = frame.contentLeft.toFloat()
            val x1 = frame.contentRight.toFloat()
            val y0 = (outHeight - frame.contentBottom).toFloat()
            val y1 = (outHeight - frame.contentTop).toFloat()
            // An older display may reject resizing. Keep its image intact and extend only its border pixels.
            if (x0 > 0) drawInputUV(input, 0f, x0, y0, y1, 0f, 0f)
            if (x1 < outWidth) drawInputUV(input, x1, outWidth.toFloat(), y0, y1, 1f, 1f)
            if (y0 > 0) drawInputUV(input, x0, x1, 0f, y0, v0 = 0f, v1 = 0f)
            if (y1 < outHeight) drawInputUV(input, x0, x1, y1, outHeight.toFloat(), v0 = 1f, v1 = 1f)
            drawInput(input, x0, x1, y0, y1)
        }

        var presented = 0L
        fun composeFrame(fullRedraw: Boolean) {
            // 待切应用屏：目标屏出帧即切（帧号前进 / 已有内容 600ms 兜底 / 2s 超时兜底）
            pendingTargetHi?.let { targetHi ->
                val nowMs = android.os.SystemClock.uptimeMillis()
                val target = if (targetHi) hi else app
                val advanced = target != null && target.frameCount > pendingBaseFrame
                if (advanced ||
                    (target?.hasContent == true && nowMs - pendingSince >= 600L) ||
                    nowMs - pendingSince >= 2_000L
                ) {
                    activeAppHi = targetHi
                    pendingTargetHi = null
                }
            }
            GLES20.glViewport(glLeft, glBottom, outWidth, outHeight)
            GLES20.glClearColor(0.04f, 0.07f, 0.09f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            // 只对有新帧的输入 updateTexImage；已有内容的输入沿用旧纹理（画面持久）。
            // 两块应用屏都持续消费（非活动屏也保持最新，切换时不闪旧帧）。
            if (dock.hasNewFrame) {
                dock.hasNewFrame = false
                dock.hasContent = true
                dock.frameCount++
                dock.surfaceTexture.updateTexImage()
            }
            if (app.hasNewFrame) {
                app.hasNewFrame = false
                app.hasContent = true
                app.frameCount++
                app.surfaceTexture.updateTexImage()
            }
            hi?.let {
                if (it.hasNewFrame) {
                    it.hasNewFrame = false
                    it.hasContent = true
                    it.frameCount++
                    it.surfaceTexture.updateTexImage()
                }
            }
            map?.let {
                if (it.hasNewFrame) {
                    it.hasNewFrame = false
                    it.hasContent = true
                    it.frameCount++
                    it.surfaceTexture.updateTexImage()
                }
            }
            val activeInput = if (activeAppHi) hi else app
            val layout = tileLayout
            val wantsMap = layout == TileLayout.FULLSCREEN && VirtualLauncher.mapFullscreen
            val content = if (wantsMap) map else activeInput
            val dashboard = VirtualLauncher.dashboardMode
            val widgets = VirtualLauncher.widgetMode
            val rail = appRail?.takeIf {
                if (it.grid) (dashboard || widgets) && !wantsMap
                else layout != TileLayout.SPLIT && (wantsMap || !VirtualLauncher.dashboardMode)
            }?.let { requested ->
                content?.let contentFrame@{ input ->
                    val displayId = if (wantsMap) VirtualLauncher.mapDisplayId else VirtualLauncher.activeAppDisplayId()
                    if (!VirtualLauncher.appRailFrameCurrent(requested.sceneGeneration, displayId)) return@contentFrame null
                    val side = if (dockAtBottom) AppRailFrame.Side.BOTTOM else AppRailFrame.Side.LEFT
                    val geometry = input.geometry
                    AppRailFrame(side, requested.expanded, requested.fullscreenBuffer, wantsMap, outWidth, outHeight,
                        dockW, dockH, geometry.width, geometry.height, displayId, VirtualLauncher.presentationRevision(),
                        densityDpi = appDensityDpi, sceneGeneration = requested.sceneGeneration,
                        dashboard = requested.grid && dashboard, widgets = requested.grid && widgets)
                }
            }
            if (rail != null && content != null) {
                if (rail.grid) {
                    if (content.hasContent) drawInput(content, 0f, outWidth.toFloat(), 0f, outHeight.toFloat())
                    // A widget swipe may preview the adjacent map, but a settled widget page never owns it.
                    if (layout == TileLayout.SPLIT && (rail.dashboard || tileSlideFraction != 0f) && map?.hasContent == true) {
                        val tile = DashboardTile.at(outWidth, outHeight, dockAtBottom, tileEdgeOverride, tileSlideFraction)
                        drawInputUV(map!!, tile.left, tile.right, outHeight - tile.bottom, outHeight - tile.top,
                            cornerRadius = TILE_CORNER_RADIUS)
                    }
                } else if (content.hasContent) drawAppRailContent(content, rail)
                if (rail.expanded && dock.hasContent) {
                    when (rail.side) {
                        AppRailFrame.Side.BOTTOM -> drawInput(dock, 0f, outWidth.toFloat(), 0f, dockH.toFloat())
                        AppRailFrame.Side.LEFT -> drawInput(dock, 0f, dockW.toFloat(), 0f, outHeight.toFloat())
                        AppRailFrame.Side.RIGHT -> drawInput(dock, (outWidth - dockW).toFloat(), outWidth.toFloat(), 0f, outHeight.toFloat())
                    }
                }
            } else if (dockAtBottom) {
                // 竖屏：dock 横条贴底（GL 坐标 y=0 为底边），app 在其余区域；
                // 仪表盘时地图卡叠在应用区上半（地图上/音乐下），全屏盖满应用区。
                if (dock.hasContent) drawInput(dock, 0f, outWidth.toFloat(), 0f, dockH.toFloat())
                if (activeInput?.hasContent == true) {
                    drawInput(activeInput, 0f, outWidth.toFloat(), dockH.toFloat(), outHeight.toFloat())
                }
                val layoutP = tileLayout
                if (map?.hasContent == true && layoutP != TileLayout.HIDDEN) {
                    if (layoutP == TileLayout.FULLSCREEN) {
                        drawInput(map!!, 0f, outWidth.toFloat(), dockH.toFloat(), outHeight.toFloat())
                    } else {
                        // 上半卡片：左右留 16、顶留 16；pager 水平滑动 → tile 向左滑出（跟手）
                        // tileEdgeOverride = tile 把手侧边缘（顶部原点 y，即 tile 下缘）；
                        // GL y = outHeight − 顶部 y（底部原点换算，勿翻转——坐标系约定见类注释）
                        val tileH = (outHeight - dockH) / 2f - CARD_MARGIN_PX * 1.5f
                        val handleEdge =
                            if (tileEdgeOverride > 0f) tileEdgeOverride else CARD_MARGIN_PX + tileH
                        val slide = tileSlideFraction * outWidth
                        val nowMs = android.os.SystemClock.uptimeMillis()
                        if (nowMs - lastPortraitTileDiag > 5_000) {
                            lastPortraitTileDiag = nowMs
                            VirtualLauncher.logSink?.invoke(
                                "COMPOSER: 竖屏 tile 绘制 tileH=$tileH handleEdge=$handleEdge " +
                                    "slide=$slide frames=${map!!.frameCount}",
                            )
                        }
                        drawInputUV(
                            map!!,
                            CARD_MARGIN_PX - slide,
                            outWidth - CARD_MARGIN_PX - slide,
                            outHeight - handleEdge,
                            (outHeight - CARD_MARGIN_PX).toFloat(),
                            cornerRadius = TILE_CORNER_RADIUS,
                        )
                    }
                } else {
                    // 竖屏 tile 未绘制：状态节流采样（5s），排查「看不到地图卡」
                    val nowMs = android.os.SystemClock.uptimeMillis()
                    if (nowMs - lastPortraitTileDiag > 5_000) {
                        lastPortraitTileDiag = nowMs
                        VirtualLauncher.logSink?.invoke(
                            "COMPOSER: 竖屏 tile 未画 layout=$layoutP " +
                                "mapInput=${map != null} hasContent=${map?.hasContent} " +
                                "frames=${map?.frameCount} dash=${launcherDashHint()}",
                        )
                    }
                }
            } else {
                if (activeInput?.hasContent == true) {
                    drawInput(activeInput, dockW.toFloat(), outWidth.toFloat(), 0f, outHeight.toFloat())
                }
                // 地图层叠在应用区之上（HIDDEN 不画）：
                //  FULLSCREEN=整个应用区；SPLIT=左半卡片区域。
                //  地图屏经 VirtualLauncher 按布局动态 resize（分屏=tile 显示尺寸、
                //  全屏=应用区尺寸），屏上地图应用 relayout——两种布局都是整幅
                //  1:1 映射（旧的「全尺寸屏+中央带区裁剪采样」方案已移除）。
                if (map?.hasContent == true && layout != TileLayout.HIDDEN) {
                    if (layout == TileLayout.FULLSCREEN) {
                        drawInput(map!!, dockW.toFloat(), outWidth.toFloat(), 0f, outHeight.toFloat())
                    } else {
                        // 卡片形态：四周留边 + 圆角（与音乐卡一致）。
                        // 分屏把手拖动期间 tileEdgeOverride（tile 右缘 x）替代公式值：
                        // 只改绘制矩形、纹理整幅拉伸（不动 buffer/虚拟屏），松手才 resize。
                        // tileSlideFraction：随 pager 滑动把 tile 平移出/入左侧（视觉跟手）。
                        val half = (outWidth - dockW) / 2f
                        val tileW = half - CARD_MARGIN_PX - CARD_MARGIN_PX / 2f
                        val x1 =
                            if (tileEdgeOverride > 0f) {
                                tileEdgeOverride
                            } else {
                                dockW + CARD_MARGIN_PX + tileW
                            }
                        val slide = tileSlideFraction * (outWidth - dockW)
                        drawInputUV(
                            map!!,
                            dockW + CARD_MARGIN_PX - slide,
                            x1 - slide,
                            CARD_MARGIN_PX.toFloat(),
                            (outHeight - CARD_MARGIN_PX).toFloat(),
                            cornerRadius = TILE_CORNER_RADIUS,
                        )
                    }
                }
                // dock 最后绘制（最上层）：tile 滑动经过 dock 区域时从其下方穿过
                if (dock.hasContent) {
                    drawInput(dock, 0f, dockW.toFloat(), 0f, outHeight.toFloat())
                }
            }
            // 叠加卡片最后绘制（最上层，不受分支影响）：卡片坐标为输出画面坐标（顶部原点）
            val mapTile = if (rail?.dashboard == true && layout == TileLayout.SPLIT && tileSlideFraction == 0f &&
                map?.hasContent == true && !rail.expanded) DashboardTile.at(outWidth, outHeight, dockAtBottom, tileEdgeOverride, 0f) else null
            val point = appPointer?.takeIf {
                val targetVisible = when (it.surface) {
                    PointerSurface.VIDEO -> activeInput?.hasContent == true && matchesVideoTarget(it.target)
                    PointerSurface.NETEASE -> rail != null && !rail.expanded && rail.displayId == it.target.display &&
                        activeInput?.hasContent == true && matchesVideoTarget(it.target)
                    PointerSurface.MAP -> mapTile != null && VirtualLauncher.mapDisplayId == it.target.display &&
                        VirtualLauncher.isCurrentSession(it.target.generation) && VirtualLauncher.presentationRevision() == it.target.revision
                }
                targetVisible && overlayCard == null && (shortcutNotice == null || shortcutNotice === appPointerHint)
            }
            val video = currentVideoControls()?.takeIf { activeInput?.hasContent == true && point == null }
            video?.buttons?.forEach { button ->
                val texture = buttonTextures.getOrPut(button.action) { uploadBitmap(0, VideoButtonArt.bitmaps.getValue(button.action)) }
                drawOverlay(texture, button.left, button.top, button.right, button.bottom, activeInput, rail)
            }
            if (point != null || (mapCardFocused && mapTile != null && overlayCard == null)) {
                val axis = point?.takeIf { it.surface != PointerSurface.VIDEO }?.axis ?: PointerAxis.STICK
                val pointerTexture = pointerTextures.getOrPut(axis) { uploadBitmap(0, when (axis) {
                    PointerAxis.HORIZONTAL -> CarAppPointerArt.horizontal
                    PointerAxis.VERTICAL -> CarAppPointerArt.vertical
                    PointerAxis.STICK -> CarAppPointerArt.bitmap
                }) }
                val radius = (minOf(outWidth - appLeft, projectedAppHeight) * .023f).coerceIn(8f, 28f)
                val (x, y) = when {
                    point == null -> (mapTile!!.left + mapTile.right) / 2 to (mapTile.top + mapTile.bottom) / 2
                    point.surface == PointerSurface.MAP && mapTile != null ->
                        mapTile.left + point.x.toFloat() * (mapTile.right - mapTile.left) / point.width to
                            mapTile.top + point.y.toFloat() * (mapTile.bottom - mapTile.top) / point.height
                    point.surface == PointerSurface.NETEASE && rail != null ->
                        rail.contentLeft + point.x.toFloat() * rail.contentWidth / point.width to
                            rail.contentTop + point.y.toFloat() * rail.contentHeight / point.height
                    else -> (rail?.contentLeft ?: appLeft) + point.x.toFloat() to (rail?.contentTop ?: 0) + point.y.toFloat()
                }
                drawOverlay(pointerTexture, x - radius, y - radius, x + radius, y + radius)
            }
            syncOverlayTexture()?.let { card ->
                drawOverlay(overlayTexture, card.left, card.top, card.right, card.bottom)
            }
            if (rail != null) {
                val direction = RailHandleArt.direction(rail)
                val day = VirtualLauncher.appRailDay
                val texture = handleTextures.getOrPut(direction to day) {
                    val bitmap = RailHandleArt.bitmap(direction, day)
                    try { uploadBitmap(0, bitmap) } finally { bitmap.recycle() }
                }
                val left = (rail.toggleCenterX - rail.toggleWidth / 2).toFloat()
                val top = (rail.toggleCenterY - rail.toggleHeight / 2).toFloat()
                drawOverlay(texture, left, top, left + rail.toggleWidth, top + rail.toggleHeight)
            }
            val step = CarPictures.targetIndex()
            if (step != null) {
                if (touchStep != step || touchTexture == 0) {
                    val art = TouchTargetArt.create(outWidth, outHeight, step)
                    try {
                        touchTexture = uploadBitmap(touchTexture, art)
                        touchStep = step
                    } finally {
                        art.recycle()
                    }
                }
                drawOverlay(touchTexture, 0f, 0f, outWidth.toFloat(), outHeight.toFloat())
            } else if (touchTexture != 0) {
                GLES20.glDeleteTextures(1, intArrayOf(touchTexture), 0)
                touchTexture = 0
                touchStep = -1
            }
            val mainSource = if (wantsMap) map else activeInput
            if (!firstFramePresented && !canPresentFirstScreen(
                    mainSource?.hasContent == true, wantsMap || (rail != null && !rail.grid), activeAppHi,
                    mainSource?.frameCount ?: 0, drawnGrid,
                )
            ) return
            if (fullRedraw ||
                overlayDirty ||
                dock.hasContent ||
                app.hasContent ||
                hi?.hasContent == true ||
                map?.hasContent == true
            ) {
                rotaryBrightnessProbe.onFrame(outWidth, outHeight, dockW, dockH, dockAtBottom, false) {
                    VirtualLauncher.logSink?.invoke(it)
                }
                if (EGL14.eglSwapBuffers(display, outputSurface)) {
                    presented++
                    if (!firstFramePresented) {
                        firstFramePresented = true
                        val source = if (wantsMap) "map" else if (rail != null && !rail.grid) "app" else "grid"
                        VirtualLauncher.logSink?.invoke("DISPLAY: first-content source=$source hi=$activeAppHi elapsedMs=" +
                            (android.os.SystemClock.elapsedRealtime() - startAt))
                    }
                    drawnAppRail = rail
                    drawnControls = video
                    drawnAppPointer = point
                }
            }
            overlayDirty = false
        }

        // Publish the input surfaces immediately. The first encoder buffer belongs to a visible window.
        onSurfacesReady?.invoke(dock.surface, app.surface, hi?.surface, map?.surface)
        startLatch?.countDown()

        // ---- 合成循环 ----
        // 有输入新帧：按目标帧率（1000/targetFps）节流合成。
        // 无新帧（界面静止，如启动器/阅读页/地图停靠）：以 33ms 心跳重复合成最后一帧内容——
        // 否则编码器无输入、视频流停摆，接收端画面冻结（表现为"桌面卡死/不可交互"，
        // 2026-10-09 实测踩坑：触摸其实送到了，只是没有帧能反映出来）。
        try {
            var lastComposeAt = System.currentTimeMillis()
            fun unbindOutput(): Boolean {
                if (outputSurface == EGL14.EGL_NO_SURFACE) return true
                if (!EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)) return false
                if (!EGL14.eglDestroySurface(display, outputSurface)) return false
                outputSurface = EGL14.EGL_NO_SURFACE
                return true
            }
            while (running.get()) {
                val suspended = outputSurface == EGL14.EGL_NO_SURFACE
                val change = if (suspended) outputChanges.take() else outputChanges.poll()
                if (change != null) {
                    try {
                        val target = change.target
                        if (target == null) {
                            change.ok = firstFramePresented && !suspended && unbindOutput()
                        } else if (suspended && running.get() && target.isValid) {
                            outputSurface = EGL14.eglCreateWindowSurface(
                                display, configs[0], target, intArrayOf(EGL14.EGL_NONE), 0,
                            )
                            if (outputSurface != EGL14.EGL_NO_SURFACE &&
                                EGL14.eglMakeCurrent(display, outputSurface, outputSurface, context)) {
                                val before = presented
                                composeFrame(fullRedraw = true)
                                change.ok = running.get() && presented > before
                                lastComposeAt = System.currentTimeMillis()
                            }
                        }
                    } catch (_: RuntimeException) {
                        change.ok = false
                    } finally {
                        // Release a failed replacement before the cold path reuses the same codec.
                        if (suspended && !change.ok) runCatching { unbindOutput() }
                        change.done.countDown()
                    }
                    continue
                }
                // 快车道（60fps 节流）只由「会被画进输出画面」的输入驱动：
                // dock + 当前活动应用屏（app/hi 二选一）+ tile 可见时的地图屏。
                // 高德走地图屏、竖屏应用走超采样屏——只看 dock/原生屏会漏掉它们，
                // 60fps 档被 33ms 静止心跳锁死在 30fps。
                // 非活动屏的新帧不在判定内（画面不含它）：帧仍会在 composeFrame 里
                // 持续消费（纹理保持最新，避免 SurfaceTexture 队列积压卡住后台应用），
                // 但不为看不见的内容白烧 GPU/带宽。
                val hasNew =
                    overlayDirty ||
                        dock.hasNewFrame ||
                        (if (activeAppHi) appHi else app)?.hasNewFrame == true ||
                        (tileLayout != TileLayout.HIDDEN && mapInput?.hasNewFrame == true)
                val now = System.currentTimeMillis()
                val intervalMs = if (hasNew) 1000L / targetFps.coerceIn(1, 120) else 33L
                if (now - lastComposeAt >= intervalMs) {
                    composeFrame(fullRedraw = false)
                    lastComposeAt = now
                } else {
                    Thread.sleep(8)
                }
            }
        } catch (_: InterruptedException) {
        } finally {
            if (outputSurface != EGL14.EGL_NO_SURFACE) {
                if (pointerTextures.isNotEmpty()) GLES20.glDeleteTextures(pointerTextures.size, pointerTextures.values.toIntArray(), 0)
                if (handleTextures.isNotEmpty()) GLES20.glDeleteTextures(handleTextures.size, handleTextures.values.toIntArray(), 0)
                if (buttonTextures.isNotEmpty()) GLES20.glDeleteTextures(buttonTextures.size, buttonTextures.values.toIntArray(), 0)
                if (touchTexture != 0) runCatching { GLES20.glDeleteTextures(1, intArrayOf(touchTexture), 0) }
                if (overlayTexture != 0) {
                    runCatching { GLES20.glDeleteTextures(1, intArrayOf(overlayTexture), 0) }
                    overlayTexture = 0
                }
            }
            runCatching { dock.surface.release() }
            runCatching { app.surface.release() }
            runCatching { dock.surfaceTexture.release() }
            runCatching { app.surfaceTexture.release() }
            map?.let {
                runCatching { it.surface.release() }
                runCatching { it.surfaceTexture.release() }
            }
            hi?.let {
                runCatching { it.surface.release() }
                runCatching { it.surfaceTexture.release() }
            }
            runCatching {
                EGL14.eglMakeCurrent(
                    display,
                    EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_CONTEXT,
                )
            }
            if (outputSurface != EGL14.EGL_NO_SURFACE) runCatching { EGL14.eglDestroySurface(display, outputSurface) }
            runCatching { EGL14.eglDestroyContext(display, context) }
            runCatching { EGL14.eglTerminate(display) }
        }
    }

    /** [oes]=true：外部纹理采样（SurfaceTexture）；false：普通 2D 采样（壁纸位图）。 */
    private fun buildProgram(oes: Boolean): Int {
        val fragment =
            if (oes) {
                """
                #extension GL_OES_EGL_image_external : require
                precision mediump float;
                varying vec2 vTexCoord;
                uniform samplerExternalOES uTexture;
                uniform int uClipEnabled;
                uniform vec4 uClipRect;
                uniform float uClipRadius;
                void main() {
                    if (uClipEnabled == 1) {
                        vec2 p = gl_FragCoord.xy;
                        vec2 half2 = vec2(uClipRadius);
                        vec2 c = clamp(p, uClipRect.xy + half2, uClipRect.zw - half2);
                        if (distance(p, c) > uClipRadius) discard;
                    }
                    gl_FragColor = texture2D(uTexture, vTexCoord);
                }
                """.trimIndent()
            } else {
                """
                #extension GL_OES_EGL_image_external : require
                precision mediump float;
                varying vec2 vTexCoord;
                uniform sampler2D uTexture;
                uniform samplerExternalOES uSource;
                uniform int uVideo;
                uniform vec4 uRect;
                uniform mat4 uSourceMatrix;
                float sourceBrightness(vec2 at) {
                    vec3 rgb = texture2D(uSource, (uSourceMatrix * vec4(at, 0.0, 1.0)).xy).rgb;
                    return max(rgb.r, max(rgb.g, rgb.b));
                }
                void main() {
                    if (uVideo == 1) {
                        // Suppress full-black fades, and preserve new full-width pages between worker probes.
                        float picture = max(sourceBrightness(vec2(0.34, 0.40)), max(sourceBrightness(vec2(0.50, 0.50)),
                            sourceBrightness(vec2(0.66, 0.60))));
                        float under = max(sourceBrightness(mix(uRect.xy, uRect.zw, vTexCoord)),
                            max(sourceBrightness(mix(uRect.xy, uRect.zw, vec2(0.5))),
                            max(sourceBrightness(mix(uRect.xy, uRect.zw, vec2(0.08))),
                                sourceBrightness(mix(uRect.xy, uRect.zw, vec2(0.92))))));
                        if (picture <= 0.06 || under > 0.06) discard;
                    }
                    gl_FragColor = texture2D(uTexture, vTexCoord);
                }
                """.trimIndent()
            }
        val vertex =
            """
            attribute vec2 aPos;
            attribute vec2 aTexCoord;
            uniform mat4 uSTMatrix;
            varying vec2 vTexCoord;
            void main() {
                gl_Position = vec4(aPos, 0.0, 1.0);
                vTexCoord = (uSTMatrix * vec4(aTexCoord, 0.0, 1.0)).xy;
            }
            """.trimIndent()

        fun compile(
            type: Int,
            source: String,
        ): Int {
            val shader = GLES20.glCreateShader(type)
            GLES20.glShaderSource(shader, source)
            GLES20.glCompileShader(shader)
            // 编译失败必须留痕并抛出：静默继续 = 黑屏无从排查（EGL 有 checkEgl，GLSL 这层此前漏了）
            val status = IntArray(1)
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
            if (status[0] == 0) {
                Log.e(TAG, "GLSL 编译失败（type=$type）：${GLES20.glGetShaderInfoLog(shader)}")
                GLES20.glDeleteShader(shader)
                throw IllegalStateException("GLSL compile type=$type")
            }
            return shader
        }

        val program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, compile(GLES20.GL_VERTEX_SHADER, vertex))
        GLES20.glAttachShader(program, compile(GLES20.GL_FRAGMENT_SHADER, fragment))
        GLES20.glLinkProgram(program)
        return program
    }

    private fun floatBuffer(vararg values: Float): FloatBuffer =
        ByteBuffer
            .allocateDirect(values.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(values)
                position(0)
            }

    private fun checkEgl(
        ok: Boolean,
        stage: String,
    ) {
        if (!ok) {
            Log.e(TAG, "EGL 失败：$stage")
            throw IllegalStateException("EGL $stage")
        }
    }
}
