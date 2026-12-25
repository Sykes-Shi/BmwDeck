package io.github.shaonialife.cardeck.capture

import android.content.Context
import android.view.Surface
import io.github.shaonialife.cardeck.launcher.VirtualLauncher
import io.github.shaonialife.cardeck.render.ProjectionArea
import io.github.shaonialife.cardeck.shizuku.CarInputClient
import io.github.shaonialife.cardeck.shizuku.ShizukuGate

/**
 * 隐形屏模式：以普通 API 创建与车机同分辨率的 PUBLIC 虚拟屏（surface 即编码输入），
 * 经 Shizuku(shell) `am start --display` 把应用启动进去。真实锁屏会影响这些屏上的
 * 第三方画面与输入；省电暗幕仅降低手机显示负担，手机仍保持解锁，不解除 keyguard。
 *
 * 中控导航使用独立地图屏上的百度地图汽车版。
 * （移植自参考项目 android-auto 的 VirtualDisplaySource）
 */
class HiddenDisplaySource(
    private val context: Context,
    private val log: (String) -> Unit = {},
    private val independentControllerFocus: Boolean = false,
    private val viewport: ProjectionArea? = null,
    private val canContinueStartup: ((String) -> Boolean)? = null,
) : ScreenSource {
    override val name: String = "隐形屏"

    /** 兼容字段：双屏架构下指向应用屏 displayId。 */
    var displayId: Int = -1
        private set

    private var geometry: Triple<Int, Int, Int>? = null
    private var generation = -1L

    internal fun reattach(previous: HiddenDisplaySource, surface: Surface, width: Int, height: Int, densityDpi: Int): Boolean {
        if (previous.displayId <= 0 || previous.displayId != VirtualLauncher.appDisplayId ||
            previous.geometry != Triple(width, height, densityDpi) ||
            previous.independentControllerFocus != independentControllerFocus ||
            previous.viewport != viewport || canContinueStartup?.invoke("hidden_source") == false ||
            ShizukuGate.state(context) != ShizukuGate.State.READY ||
            !VirtualLauncher.resumeProjection(context, previous.generation, surface)) return false
        displayId = previous.displayId
        generation = previous.generation
        geometry = previous.geometry
        previous.displayId = -1
        return true
    }

    override fun attach(
        surface: Surface,
        width: Int,
        height: Int,
        densityDpi: Int,
    ): Boolean {
        detach()
        if (canContinueStartup?.invoke("hidden_source") == false) return false
        // 逐状态诊断：Shizuku「开着」≠ 已授权本应用（服务端授权必须弹窗点一次）
        when (val gate = ShizukuGate.state(context)) {
            ShizukuGate.State.READY -> Unit

            ShizukuGate.State.NOT_INSTALLED -> {
                log("SHIZUKU: 未安装 Shizuku App（shizuku.rikka.app）")
                return false
            }

            ShizukuGate.State.NOT_RUNNING -> {
                log("SHIZUKU: 服务未运行——打开 Shizuku App 点「启动」（手机重启后需重新启动）")
                return false
            }

            ShizukuGate.State.UNAUTHORIZED -> {
                log("SHIZUKU: 未授权本应用——已发起授权请求，请在弹窗中点「允许」后重连")
                ShizukuGate.requestPermission()
                return false
            }
        }
        CarInputClient.ensure(context)
        // 双屏启动器：GL 合成器（dock 屏 + 应用屏）→ 编码 Surface
        val ok =
            VirtualLauncher.attach(
                context,
                surface,
                width,
                height,
                densityDpi,
                log,
                independentControllerFocus,
                viewport,
                canContinueStartup,
            )
        displayId =
            if (ok) VirtualLauncher.appDisplayId else -1
        if (ok) {
            generation = VirtualLauncher.sessionGeneration()
            geometry = Triple(width, height, densityDpi)
        }
        return ok
    }

    override fun detach() {
        VirtualLauncher
            .detach()
        displayId = -1
    }

    override fun release() = detach()
}
