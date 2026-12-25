package io.github.shaonialife.cardeck

import android.Manifest
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.method.ScrollingMovementMethod
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.DrawableCompat
import io.github.shaonialife.cardeck.audio.AudioCaptureMode
import io.github.shaonialife.cardeck.audio.CompatAudioMode
import io.github.shaonialife.cardeck.audio.CompatAudioPrefs
import io.github.shaonialife.cardeck.audio.Id6AudioTrial
import io.github.shaonialife.cardeck.audio.ConnectionAudioSettings
import io.github.shaonialife.cardeck.audio.ConnectionSound
import io.github.shaonialife.cardeck.ui.ConnectionAudioDialog
import io.github.shaonialife.cardeck.audio.AudioSender
import io.github.shaonialife.cardeck.audio.Gt5AudioStatus
import io.github.shaonialife.cardeck.bt.XiaomiBluetoothProfileCompat
import io.github.shaonialife.cardeck.bt.BtProfiles
import io.github.shaonialife.cardeck.bt.IqooId7BluetoothCompat
import io.github.shaonialife.cardeck.bt.TargetDevicePrefs
import io.github.shaonialife.cardeck.input.TouchRouter
import io.github.shaonialife.cardeck.launcher.VirtualLauncher
import io.github.shaonialife.cardeck.launcher.settings.AppOrientationCompat
import io.github.shaonialife.cardeck.legal.DisclaimerDialog
import io.github.shaonialife.cardeck.legal.DisclaimerPrefs
import io.github.shaonialife.cardeck.legal.needsDisclaimerAtLaunch
import io.github.shaonialife.cardeck.media.NotificationAccess
import io.github.shaonialife.cardeck.net.CarWifiAutoConnect
import io.github.shaonialife.cardeck.net.VpnCoexistencePrefs
import io.github.shaonialife.cardeck.service.CarPlayService
import io.github.shaonialife.cardeck.shizuku.CarInputClient
import io.github.shaonialife.cardeck.shizuku.Shell
import io.github.shaonialife.cardeck.shizuku.ShizukuGate
import io.github.shaonialife.cardeck.ui.DarkMessageDialog
import io.github.shaonialife.cardeck.ui.DirectMobileDataDialog
import io.github.shaonialife.cardeck.ui.PanelWindow
import io.github.shaonialife.cardeck.ui.ScreenDimmer
import io.github.shaonialife.cardeck.ui.WallpaperStore
import io.github.shaonialife.cardeck.util.Bg
import io.github.shaonialife.cardeck.util.LogExporter
import java.util.Locale

internal inline fun gt5AudioRecoveryVisibility(
    compatEdition: Boolean,
    pictureSent: Boolean,
    canRetry: () -> Boolean,
): Int = if (compatEdition && pictureSent && canRetry()) View.VISIBLE else View.GONE

internal fun connectionAudioStatusLabel(gt5: Gt5AudioStatus?, sending: Boolean): Int = when (gt5) {
    Gt5AudioStatus.WAITING_FIRST -> R.string.gt5_phone_audio_waiting
    Gt5AudioStatus.STALE -> R.string.gt5_phone_audio_stale
    Gt5AudioStatus.SILENT -> R.string.gt5_phone_audio_silent
    Gt5AudioStatus.STOPPED -> R.string.gt5_phone_audio_not_sending
    Gt5AudioStatus.SENDING -> R.string.gt5_phone_audio_sending
    null -> if (sending) R.string.connection_car_audio_on else R.string.connection_car_audio_off
}

/**
 * 手机端分为连接、偏好和诊断，可独立切换查看。
 * 会话管线（对象、日志缓冲）全部由 [SessionController] 持有——Activity 只是挂屏：
 * 销毁重建不影响会话，重进界面日志自动续显；连接状态由 1s 轮询对账。
 */
class MainActivity : AppCompatActivity() {
    private lateinit var localLyricsImport: io.github.shaonialife.cardeck.ui.LocalLyricsImport
    private enum class HomeTab(val buttonId: Int, val pageId: Int) {
        CONNECT(R.id.tabConnect, R.id.contentRow),
        PREFERENCES(R.id.tabPreferences, R.id.preferencesPage),
        DIAGNOSTICS(R.id.tabDiagnostics, R.id.diagnosticsPage),
    }

    private var homeTab = HomeTab.CONNECT
    private val returnToConnection = object : androidx.activity.OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = selectHomeTab(HomeTab.CONNECT)
    }

    private enum class HeroState { IDLE, CONNECTING, CONNECTED }

    /** 连接中的默认副标题（无阶段提示时）。 */
    private companion object {
        const val DEFAULT_CONNECTING_HINT = "蓝牙 iAP2 握手 → 加入车机热点 → 建立 CarPlay 会话"
        const val KEY_DISCLAIMER_DEADLINE = "disclaimer_deadline"
    }

    private lateinit var deviceSubtitle: TextView
    private lateinit var shizukuChip: TextView
    private lateinit var shizukuDesc: TextView
    private lateinit var shizukuBadge: TextView
    private lateinit var heroStateText: TextView
    private lateinit var btnResidualCleanup: TextView
    private lateinit var heroSubline: TextView
    private lateinit var heroStats: TextView
    private lateinit var heroProgress: View
    private lateinit var ctaButton: LinearLayout
    private lateinit var ctaIcon: ImageView
    private lateinit var ctaLabel: TextView
    private lateinit var audioTag: TextView
    private lateinit var readyCount: TextView
    private lateinit var ssidInput: EditText
    private lateinit var btDesc: TextView
    private lateinit var btBadge: TextView
    private lateinit var btnPickTarget: TextView
    private lateinit var audioDesc: TextView
    private lateinit var switchVpnCoexistence: androidx.appcompat.widget.SwitchCompat
    private lateinit var switchAlwaysOn: androidx.appcompat.widget.SwitchCompat
    private lateinit var advBody: View
    private lateinit var advChevron: ImageView
    private lateinit var shellStateText: TextView
    private lateinit var logBody: View
    private lateinit var logChevron: ImageView
    private lateinit var switchLog: androidx.appcompat.widget.SwitchCompat
    private lateinit var logText: TextView
    private lateinit var snackbar: TextView

    // ---- 英雄卡状态机（1s 轮询 SessionController 对账）----
    private var heroState: HeroState? = null
    private var connectedAt = 0L

    // 启动残留屏检查进行中（英雄卡显示「检查中」）；发现的残留暂缓清理时
    // 记在 pendingResidualDisplays，状态旁的「清理残留屏」按钮可再次发起
    private var startupCheckRunning = false
    @Volatile
    private var inputPreparation: java.util.concurrent.atomic.AtomicBoolean? = null
    private var inputPreparationDialog: androidx.appcompat.app.AlertDialog? = null
    private var pendingResidualDisplays: List<Pair<Int, String>>? = null

    // 英雄卡实时帧率：1s 轮询对 VideoSender 已发帧计数取差值
    private var lastSentFrames = 0L

    /** 免责声明倒计时截止时刻（elapsedRealtime；旋转重建后透传，不重新计时）。 */
    private var disclaimerDeadlineAt = 0L

    private var activeDisclaimer: androidx.appcompat.app.AlertDialog? = null

    /** Shizuku 授权结果监听（onDestroy 必须注销，否则跨 Activity 泄漏）。 */
    private var shizukuPermissionListener:
        rikka.shizuku.Shizuku.OnRequestPermissionResultListener? = null

    /** 用户在「请求授权」引导里点了主操作：授权成功后自动继续连接流程。 */
    private var pendingShizukuThenConnect = false

    private var automaticVisit: Long? = null
    private var autoStartedAudioService = false

    private fun withConfirmedCarWifi(onReady: () -> Unit) {
        val visit = automaticVisit
        if (visit == null) { onReady(); return }
        val deadline = SystemClock.elapsedRealtime() + 2_000L
        fun check() {
            if (isDestroyed || isFinishing || automaticVisit != visit) return
            if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) &&
                !getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked &&
                CarWifiAutoConnect.current(this, visit) && isTargetBluetoothReady() &&
                ShizukuGate.state(this) == ShizukuGate.State.READY) {
                onReady()
            } else if (CarWifiAutoConnect.enabled(this) && SystemClock.elapsedRealtime() < deadline) {
                mainHandler.postDelayed(::check, 120L)
            } else {
                automaticVisit = null
                audioGrantStep = null
                if (autoStartedAudioService && !SessionController.isSessionRunning() && !SessionController.sessionStarting.get()) {
                    CarPlayService.stop(this)
                }
                autoStartedAudioService = false
                snack("车机 Wi-Fi 或连接条件已变化，可点「启动连接」重试")
            }
        }
        check()
    }
    private val acceptCarWifi: (Long) -> Boolean = { visit ->
        if (!hasWindowFocus() || startupCheckRunning || audioGrantStep != null || inputPreparation != null ||
            activeDisclaimer?.isShowing == true || getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked ||
            needsDisclaimerAtLaunch(DisclaimerPrefs.acceptedVersion(this), DisclaimerPrefs.CURRENT_VERSION) ||
            ShizukuGate.state(this) != ShizukuGate.State.READY || !isTargetBluetoothReady()
        ) false else {
            automaticVisit = visit
            selectHomeTab(HomeTab.CONNECT)
            log("AUTO-WIFI: 已确认车机热点，按当前声音设置启动连接")
            prepareAudioAndConnect()
            true
        }
    }
    @android.annotation.SuppressLint("MissingPermission")
    private fun isTargetBluetoothReady(): Boolean {
        if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED ||
            Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.NEARBY_WIFI_DEVICES) != PackageManager.PERMISSION_GRANTED) return false
        val address = TargetDevicePrefs.get(this)?.address ?: return false
        val adapter = getSystemService(android.bluetooth.BluetoothManager::class.java).adapter ?: return false
        return runCatching { adapter.isEnabled && adapter.getRemoteDevice(address).bondState == BluetoothDevice.BOND_BONDED }.getOrDefault(false)
    }

    private val autoWifiIdentityPermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        CarWifiAutoConnect.attach(this, acceptCarWifi)
        updateCarWifiHint()
    }

    private fun updateCarWifiHint() {
        val view = findViewById<TextView>(R.id.carWifiAutoHint)
        val hint = CarWifiAutoConnect.description(this)
        if (view.text != hint) view.text = hint
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val heroTick: Runnable =
        object : Runnable {
            override fun run() {
                if (isFinishing || isDestroyed) return
                tickHero()
                CarWifiAutoConnect.retryInForeground(this@MainActivity)
                if (homeTab == HomeTab.PREFERENCES) updateCarWifiHint()
                if (homeTab == HomeTab.DIAGNOSTICS) updateVehicleLocation()
                mainHandler.postDelayed(this, 1_000L)
            }
        }

    /**
     * 挂屏注册：日志续显（含划掉界面重进时已有会话的历史日志）+ SSID 回填。
     */
    private val uiHintSinkRef: (String) -> Unit = { message ->
        runOnUiThread { if (!isFinishing && !isDestroyed) snack(message, 6_000L) }
    }

    /** 当前打开的「加入热点」确认弹窗：取消连接时联动关闭（触发流程中止）。 */
    private var wifiJoinDialog: androidx.appcompat.app.AlertDialog? = null
    private var wifiJoinDialogCurrent: (() -> Boolean)? = null

    private fun dismissStaleWifiDialog() {
        if (wifiJoinDialogCurrent?.invoke() == false) {
            wifiJoinDialog?.dismiss()
            wifiJoinDialog = null
            wifiJoinDialogCurrent = null
        }
    }

    private val logListener: (String) -> Unit = { line ->
        runOnUiThread {
            if (!isFinishing && !isDestroyed) appendConsole(line)
        }
    }

    private val ssidSink: (String) -> Unit = { ssid ->
        runOnUiThread { ssidInput.setText(ssid) }
    }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            log("BLUETOOTH_CONNECT 授权: $granted")
            if (pendingStartAfterBtPermission.getAndSet(false) && granted) {
                // 授权期间 Shizuku 可能被停掉：这里同样走前置检查
                prepareAudioAndConnect()
            }
        }

    /** 蓝牙权限授权后自动继续启动连接。 */
    private val pendingStartAfterBtPermission =
        java.util.concurrent.atomic
            .AtomicBoolean(false)

    private val widgetSettings = io.github.shaonialife.cardeck.ui.WidgetSettings(this)

    /** 车机壁纸选择（Photo Picker；无需存储权限）。选中即持久化并通知合成器换图。 */
    private val wallpaperPicker =
        registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            if (uri == null) {
                log("WALLPAPER: 未选择图片")
                return@registerForActivityResult
            }
            WallpaperStore.setFromUri(this, uri) { ok ->
                log("WALLPAPER: ${if (ok) "已保存自定义壁纸" else "保存失败"}")
                if (!isDestroyed) snack(if (ok) "壁纸已更新" else "保存失败")
            }
        }

    private enum class AudioGrantStep { CONNECT_CONSENT, MANUAL_CONSENT, CONNECT_SERVICE, MANUAL_SERVICE }
    private var audioGrantStep: AudioGrantStep? = null
    private var grantDeadline = 0L

    internal data class Id6AudioSelection(val trial: Id6AudioTrial, val mode: CompatAudioMode)
    // Keep the live session identity across Activity recreation. Process death retires the session itself.
    internal class Id6AudioConsentState : androidx.lifecycle.ViewModel() {
        var pending: Id6AudioSelection? = null
        fun take(): Id6AudioSelection? = pending.also { pending = null }
    }
    private val id6AudioConsent by lazy { androidx.lifecycle.ViewModelProvider(this)[Id6AudioConsentState::class.java] }
    private val id6ProjectionLauncher =
        activityResultRegistry.register("id6-audio-consent", this, ActivityResultContracts.StartActivityForResult()) { result ->
            val (trial, mode) = id6AudioConsent.take() ?: return@register
            if (SessionController.availableId6AudioTrial() !== trial) {
                snack("本轮试播条件已变化，请在画面稳定后重新选择")
                return@register
            }
            val data = result.data
            if (result.resultCode != RESULT_OK || data == null) {
                log("ID6-AUDIO: 用户取消声音授权，继续仅画面")
                snack("已取消试播，继续仅画面")
                return@register
            }
            try {
                CarPlayService.startId6AudioTrial(applicationContext, trial, mode, result.resultCode, data)
            } catch (error: RuntimeException) {
                log("ID6-AUDIO: 声音服务启动失败 ${error.javaClass.simpleName}")
                snack("声音服务未能启动，可重新试播")
            }
        }

    private val projectionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val waiting = audioGrantStep ?: return@registerForActivityResult
            if (waiting != AudioGrantStep.CONNECT_CONSENT && waiting != AudioGrantStep.MANUAL_CONSENT) return@registerForActivityResult
            val data = result.data
            if (result.resultCode != RESULT_OK || data == null) {
                audioGrantStep = null
                if (waiting == AudioGrantStep.CONNECT_CONSENT) automaticVisit = null
                log("MODE: 用户取消本次共享授权")
                snack(if (waiting == AudioGrantStep.CONNECT_CONSENT) "已取消本次连接" else "已取消共享授权")
                return@registerForActivityResult
            }
            withConfirmedCarWifi {
                // The service must enter its mediaProjection foreground type before consuming this one-shot result.
                CarPlayService.pendingProjectionResult = result.resultCode to data
                audioGrantStep = if (waiting == AudioGrantStep.CONNECT_CONSENT) AudioGrantStep.CONNECT_SERVICE else AudioGrantStep.MANUAL_SERVICE
                grantDeadline = SystemClock.elapsedRealtime() + 5_000L
                try {
                    CarPlayService.start(this)
                    autoStartedAudioService = waiting == AudioGrantStep.CONNECT_CONSENT && automaticVisit != null
                } catch (error: RuntimeException) {
                    CarPlayService.pendingProjectionResult = null
                    audioGrantStep = null
                    log("MODE: 无法启动声音授权服务 - ${error.javaClass.simpleName}")
                    snack("声音授权服务未能启动，请重试")
                    return@withConfirmedCarWifi
                }
                log("MODE: 系统已确认本次共享授权")
                mainHandler.post(awaitProjection)
            }
        }

    private val awaitProjection = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed) return
            val waiting = audioGrantStep
            if (waiting != AudioGrantStep.CONNECT_SERVICE && waiting != AudioGrantStep.MANUAL_SERVICE) return
            if (CarPlayService.mediaProjection == null) {
                if (SystemClock.elapsedRealtime() < grantDeadline) {
                    mainHandler.postDelayed(this, 150L)
                } else {
                    audioGrantStep = null
                    log("MODE: 声音授权服务未在 5 秒内就绪")
                    snack("声音授权未就绪，请重试")
                }
                return
            }
            audioGrantStep = null
            if (waiting == AudioGrantStep.CONNECT_SERVICE) {
                SessionController.audioEnabledForSession = true
                startConnectionNow()
            } else {
                Bg.run("audio-late-start") { SessionController.maybeStartAudioNow(applicationContext) }
            }
        }
    }

    private fun requestSoundGrant(forConnection: Boolean, wholeScreen: Boolean) {
        if (audioGrantStep != null) return
        audioGrantStep = if (forConnection) AudioGrantStep.CONNECT_CONSENT else AudioGrantStep.MANUAL_CONSENT
        val manager = getSystemService(android.media.projection.MediaProjectionManager::class.java)
        try {
            log("MODE: 请求本次共享授权 scope=" + if (wholeScreen && Build.VERSION.SDK_INT >= 34) "default_display" else "system_choice")
            projectionLauncher.launch(ConnectionAudioSettings.consentIntent(manager, wholeScreen))
        } catch (error: RuntimeException) {
            audioGrantStep = null
            log("MODE: 无法打开系统授权窗口 - ${error.javaClass.simpleName}")
            snack("无法打开系统共享窗口，请重试")
        }
    }

    private fun prepareAudioAndConnect() {
        ensureShizukuReady { withConfirmedCarWifi { ensureBluetoothReady { showAudioChoiceDialog() } } }
    }

    private fun showAudioChoiceDialog() {
        if (audioGrantStep != null) return
        if (selectedId6Target()) {
            beginWithAudio(ConnectionAudioSettings(ConnectionSound.SILENT))
            return
        }
        val settings = ConnectionAudioSettings.read(this)
        if (settings.sound != ConnectionSound.ASK) {
            log("MODE: 使用记住的连接声音 ${settings.sound.key}")
            beginWithAudio(settings)
            return
        }
        ConnectionAudioDialog.show(this, settings, editDefaults = false) { selection, remember ->
            if (remember) selection.save(this)
            beginWithAudio(selection)
        }
    }

    private fun editConnectionSound() {
        if (audioGrantStep != null) return
        automaticVisit = null
        if (showId6SoundControls()) {
            chooseId6AudioTrialMode()
            return
        }
        val authorize = if (CarPlayService.mediaProjection == null) {
            { full: Boolean -> requestSoundGrant(forConnection = false, wholeScreen = full) }
        } else null
        ConnectionAudioDialog.show(this, ConnectionAudioSettings.read(this), editDefaults = true, onAuthorize = authorize) { selection, _ ->
            selection.save(this)
            updateReadyRow()
            snack("已保存下次连接的声音设置")
        }
    }

    private fun selectedId6Target(): Boolean = BuildConfig.COMPAT_EDITION &&
        CompatAudioPrefs.forTarget(this, TargetDevicePrefs.get(this)?.address).useOnePlusId6Fixes

    private fun showId6SoundControls(): Boolean =
        SessionController.isOnePlusId6Session() || (!SessionController.isSessionRunning() && selectedId6Target())

    private fun id6AudioStatus(): String {
        val trial = SessionController.availableId6AudioTrial()
        return when {
            id6AudioConsent.pending != null || (trial != null && CarPlayService.isPreparingTrial(trial)) -> "正在等待声音授权"
            SessionController.audioSender?.isRunning == true -> "本轮正在试播"
            SessionController.hasAttemptedId6AudioTrial() -> "本轮已试播，可在下次连接时更换格式"
            trial != null -> "画面已稳定 · 点此选择格式试播"
            else -> "先连接画面，稳定后可试播"
        }
    }

    private fun chooseId6AudioTrialMode() {
        val trial = SessionController.availableId6AudioTrial()
        if (trial == null || id6AudioConsent.pending != null || CarPlayService.isPreparingTrial(trial)) {
            snack(id6AudioStatus())
            return
        }
        val profiles = SessionController.declaredId6AudioProfiles(trial)
        val preferred = SessionController.id6AudioDefaultMode(trial)
        DarkMessageDialog.show(
            activity = this,
            title = "音频播放模式",
            message = "确认车机画面和旋钮正常后，选择本轮试播格式。每次连接只试一种。",
            actions = CompatAudioMode.entries.map { mode ->
                val available = profiles.any { mode.codec == null || mode.codec == it.codec }
                val name = if (mode == CompatAudioMode.AUTO) "自动" else mode.name
                DarkMessageDialog.Action(
                    label = when {
                        available -> name
                        mode == CompatAudioMode.PCM -> "PCM（车机未声明可用档位）"
                        else -> "$name（无可用档位）"
                    },
                    emphasis = if (available && preferred == mode) DarkMessageDialog.Emphasis.PRIMARY else DarkMessageDialog.Emphasis.TEXT,
                    dismissOnClick = available,
                ) {
                    if (!available) {
                        snack("本轮车机声明与手机编码能力无匹配档位")
                        return@Action
                    }
                    if (id6AudioConsent.pending != null || SessionController.availableId6AudioTrial() !== trial || CarPlayService.isPreparingTrial(trial)) {
                        snack(id6AudioStatus())
                        return@Action
                    }
                    id6AudioConsent.pending = Id6AudioSelection(trial, mode)
                    log("ID6-AUDIO: 用户申请试播 播放模式=$name")
                    try {
                        val manager = getSystemService(android.media.projection.MediaProjectionManager::class.java)
                        id6ProjectionLauncher.launch(manager.createScreenCaptureIntent())
                    } catch (error: RuntimeException) {
                        id6AudioConsent.pending = null
                        log("ID6-AUDIO: 无法打开授权窗口 ${error.javaClass.simpleName}")
                        snack("声音授权窗口未打开，请重试")
                    }
                }
            },
        )
    }

    /** 「取消连接」确认弹窗（防误触）：中止当前连接尝试并断开蓝牙/WiFi 链路。 */
    private fun promptCancelConnecting() {
        DarkMessageDialog.show(
            activity = this,
            title = "取消连接？",
            message = "将停止当前连接尝试：蓝牙与 WiFi 链路都会断开，需重新点「启动连接」。",
            actions =
                listOf(
                    DarkMessageDialog.Action("继续连接") {},
                    DarkMessageDialog.Action("取消连接", DarkMessageDialog.Emphasis.DANGER) {
                        // 关闭仍在等待的「加入热点」确认弹窗（其 onChoice(null) 会与
                        // connectCancelled 一起让 autoJoin 流程立即中止）
                        wifiJoinDialog?.cancel()
                        wifiJoinDialog = null
                        CarWifiAutoConnect.manualAction(this)
                        SessionController.cancelConnecting(this)
                    },
                ),
        )
    }

    /**
     * 启动连接的前置检查：蓝牙权限 → 蓝牙开关 → WLAN 位置权限（仅 Android 12/12L）。
     * 任一不满足都弹窗引导（蓝牙关闭时可一键跳系统蓝牙设置），通过后回调继续。
     */
    private fun ensureBluetoothReady(onReady: () -> Unit) {
        val granted =
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED
        if (!granted) {
            pendingStartAfterBtPermission.set(true)
            permissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
            return
        }
        ensureWifiLocationReady {
            val on =
                try {
                    (getSystemService(Context.BLUETOOTH_SERVICE) as android.bluetooth.BluetoothManager)
                        .adapter
                        ?.isEnabled == true
                } catch (_: SecurityException) {
                    true
                }
            if (!on) {
                DarkMessageDialog.show(
                    activity = this,
                    title = "蓝牙未开启",
                    message = "与车机的无线配对通信依赖蓝牙。请先开启手机蓝牙，并确认已与车机配对。",
                    actions =
                        listOf(
                            DarkMessageDialog.Action("取消") {},
                            DarkMessageDialog.Action("去开启蓝牙", DarkMessageDialog.Emphasis.PRIMARY) {
                                runCatching {
                                    startActivity(
                                        android.content.Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS),
                                    )
                                }.onFailure { log("BT: 无法打开蓝牙设置，请手动开启") }
                            },
                        ),
                )
                log("BT: 蓝牙未开启——本次连接未发起")
                return@ensureWifiLocationReady
            }
            onReady()
        }
    }

    /**
     * 应用专属网络（WifiNetworkSpecifier）在 Android 12/12L 需要位置权限与位置服务；
     * 13+ 由 NEARBY_WIFI_DEVICES 接管、不再要求定位。缺权限时系统会直接
     * `requestNetwork` 失败（表现为「未能加入车机热点」，很难自查），因此前置拦截。
     */
    private fun ensureWifiLocationReady(onReady: () -> Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            onReady()
            return
        }
        val granted =
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
        if (!granted) {
            pendingStartAfterLocationPermission.set(true)
            locationPermissionLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
            return
        }
        val locationOn =
            try {
                androidx.core.location.LocationManagerCompat
                    .isLocationEnabled(getSystemService(Context.LOCATION_SERVICE) as android.location.LocationManager)
            } catch (_: Exception) {
                true
            }
        if (!locationOn) {
            DarkMessageDialog.show(
                activity = this,
                title = "需要开启位置服务",
                message =
                    "Android 12 加入车机热点（应用专属 WiFi）要求位置服务开启——系统用它判定" +
                        "可连接的 WiFi，不会记录你的位置。\n\n请打开位置服务后重试；也可以到" +
                        "WLAN 设置手动连接热点。",
                actions =
                    listOf(
                        DarkMessageDialog.Action("取消") {},
                        DarkMessageDialog.Action("去开启", DarkMessageDialog.Emphasis.PRIMARY) {
                            runCatching {
                                startActivity(
                                    android.content.Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS),
                                )
                            }.onFailure { log("WIFI: 无法打开位置服务设置，请手动开启") }
                        },
                    ),
            )
            log("WIFI: 位置服务未开启——Android 12 下应用专属网络不可用，本次连接未发起")
            return
        }
        onReady()
    }

    /** 位置权限授权后自动继续启动连接（仅 Android 12/12L）。 */
    private val pendingStartAfterLocationPermission =
        java.util.concurrent.atomic
            .AtomicBoolean(false)

    private val locationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            log("ACCESS_FINE_LOCATION 授权: $granted")
            if (pendingStartAfterLocationPermission.getAndSet(false) && granted) {
                prepareAudioAndConnect()
            }
        }

    /**
     * 「断开连接」确认弹窗（防误触）：断开会立即中断车机画面，
     * 且投屏授权随保活服务停止而失效（下次要车机侧声音需重新授权）。
     */
    private fun promptDisconnect() {
        DarkMessageDialog.show(
            activity = this,
            title = "断开连接？",
            message =
                "将停止车机推流并关闭保活服务，车机画面会立即中断。\n\n" +
                    "注意：投屏授权会随服务停止失效，下次如需车机侧声音请重新授权。",
            actions =
                listOf(
                    DarkMessageDialog.Action("取消") {},
                    DarkMessageDialog.Action("断开", DarkMessageDialog.Emphasis.DANGER) {
                        CarWifiAutoConnect.manualAction(this)
                        SessionController.disconnect(this)
                    },
                ),
        )
    }

    /**
     * 「启动连接」的硬性前置：Shizuku 必须就绪。
     *
     * 隐形屏模式的虚拟屏创建、触摸注入、窗口/显示状态读取**全部经 Shizuku shell**；
     * 未就绪时连接会走到「蓝牙已连、车机黑屏 + 触摸全丢」的半残状态，比直接拦住更糟。
     * 未就绪时按三态给出对应的可操作引导（装 / 启动 / 授权）。
     */

    /**
     * 静默补授予通知使用权（幂等；后台线程）。
     *
     * **不能只在 onCreate 试一次**：那次如果 Shizuku 未就绪就会永久跳过，
     * 用户看到的是「音乐在播、卡片却显示媒体信息未连接」——未授权时
     * `getActiveSessions()` 仍返回会话（播放状态正常）但 `metadata` 恒为 null。
     * 因此在每个「Shizuku 确认就绪」的时机都补调一次；已授权时内部直接返回，
     * 不产生额外 shell 往返。
     */
    private fun ensureNotificationAccessAsync() {
        Bg.run("notification-access") {
            if (ShizukuGate.state(this) != ShizukuGate.State.READY) {
                log("MEDIA: Shizuku 未就绪——暂无法自动授予通知使用权（就绪后会补）")
                return@run
            }
            NotificationAccess.ensureGranted(this, ::log)
        }
    }

    private fun ensureShizukuReady(onReady: () -> Unit) {
        if (startupCheckRunning) {
            snack("正在检查上次连接的残留状态，请稍候再连接")
            return
        }
        val state = ShizukuGate.state(this)
        if (state == ShizukuGate.State.READY) {
            // 基础权限与点击服务分别检查，避免显示画面后才发现无法操作。
            ensureTouchServiceReady {
                ensureNotificationAccessAsync()
                onReady()
            }
            return
        }
        log("SHIZUKU: 未就绪（$state）——已阻止本次连接")
        promptShizukuNotReady(state)
    }

    private fun ensureTouchServiceReady(onReady: () -> Unit) {
        if (isFinishing || isDestroyed) return
        if (CarInputClient.isReady()) {
            onReady()
            return
        }
        if (inputPreparation != null) return
        val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
        inputPreparation = cancelled
        inputPreparationDialog = DarkMessageDialog.show(
            activity = this,
            title = "正在准备车机操作",
            message = "正在连接手机的触控服务，通常需要几秒钟。准备完成后继续。",
            actions = listOf(DarkMessageDialog.Action("取消") { cancelled.set(true) }),
            onCancel = { cancelled.set(true) },
        )
        Bg.run("input-ready-before-connect") {
            val ready = CarInputClient.awaitReady(applicationContext, 12_000L) { cancelled.get() }
            runOnUiThread {
                if (inputPreparation !== cancelled) return@runOnUiThread
                inputPreparation = null
                inputPreparationDialog?.dismiss()
                inputPreparationDialog = null
                if (cancelled.get() || isFinishing || isDestroyed) return@runOnUiThread
                updateReadyRow()
                updateShizukuChip()
                if (ready && CarInputClient.isReady()) {
                    log("SHIZUKU: 触控服务已实际接通，继续连接")
                    onReady()
                } else {
                    log("SHIZUKU: 触控服务准备超时，本次未启动车机连接")
                    DarkMessageDialog.show(
                        activity = this,
                        title = "触控服务尚未接通",
                        message = "请打开 Shizuku，确认服务正在运行且已授权 BmwDeck，再回到这里重试。若仍未接通，请重新启动 Shizuku 后重试。",
                        actions = listOf(
                            DarkMessageDialog.Action("取消") {},
                            DarkMessageDialog.Action("重试", DarkMessageDialog.Emphasis.PRIMARY) {
                                ensureTouchServiceReady(onReady)
                            },
                        ),
                    )
                }
            }
        }
    }

    /**
     * Shizuku 未就绪引导弹窗：主操作随状态变化，附「重试检查」与「取消」。
     * 走 [DarkMessageDialog] 自绘面板——系统 AlertDialog 是浅色主题，与深色 UI 割裂。
     */
    private fun promptShizukuNotReady(state: ShizukuGate.State) {
        val guidance = ShizukuGate.guidanceOf(state)
        val actions = mutableListOf<DarkMessageDialog.Action>()
        actions += DarkMessageDialog.Action("取消") {}
        actions +=
            DarkMessageDialog.Action("重试检查") {
                prepareAudioAndConnect()
            }
        when (state) {
            ShizukuGate.State.NOT_RUNNING ->
                actions +=
                    DarkMessageDialog.Action("打开 Shizuku", DarkMessageDialog.Emphasis.PRIMARY) {
                        val intent = ShizukuGate.installedManager(this)?.let(packageManager::getLaunchIntentForPackage)
                        if (intent == null) {
                            snack("无法打开 Shizuku App——请手动打开")
                        } else {
                            runCatching { startActivity(intent) }
                                .onFailure { snack("无法打开 Shizuku App——请手动打开") }
                        }
                    }

            ShizukuGate.State.UNAUTHORIZED ->
                actions +=
                    DarkMessageDialog.Action("请求授权", DarkMessageDialog.Emphasis.PRIMARY) {
                        pendingShizukuThenConnect = true
                        ShizukuGate.requestPermission()
                        snack("请在 Shizuku 的授权窗口点「允许」——允许后会自动继续")
                    }

            // 未安装：没有可执行的主操作（不给编造的安装链接）
            ShizukuGate.State.NOT_INSTALLED, ShizukuGate.State.READY -> Unit
        }
        DarkMessageDialog.show(
            activity = this,
            title = guidance.title,
            message = guidance.message,
            actions = actions,
        )
    }

    private fun beginWithAudio(settings: ConnectionAudioSettings) {
        val enabled = settings.sound == ConnectionSound.PLAY
        SessionController.audioEnabledForSession = enabled
        // 采音选择不改变 AAC/PCM 协商和车机音频档位。
        SessionController.audioPreferCompat = false
        if (!enabled) {
            log("MODE: 本次连接仅推视频（未开启车机侧声音）")
            startConnectionNow()
            return
        }
        log("MODE: 采音方式=${AudioCaptureMode.diagnosticName}（车机声音）")
        if (CarPlayService.mediaProjection != null) {
            log("MODE: 已选择开启声音（投屏权限已就绪）")
            startConnectionNow()
            return
        }
        // 本次投屏授权控制系统采音的同意与撤销生命周期。
        log("MODE: 开启声音需要本次投屏授权，授权后自动开始连接")
        requestSoundGrant(forConnection = true, wholeScreen = settings.wholeScreen)
    }

    /** 「启动连接」主体（权限检查留在这里；会话启动交给 [SessionController]，幂等不双开）。 */
    private fun startConnectionNow() {
        runOnUiThread {
            // 兜底守卫：授权回调等延迟路径也可能走到这里，Shizuku 中途停掉时同样要拦住
            val gate = ShizukuGate.state(this)
            if (gate != ShizukuGate.State.READY) {
                log("SHIZUKU: 未就绪（$gate）——已阻止本次连接")
                promptShizukuNotReady(gate)
                return@runOnUiThread
            }
            ensureTouchServiceReady {
                if (automaticVisit == null && ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) !=
                    PackageManager.PERMISSION_GRANTED
                ) {
                    permissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
                }
                // 自动连接不会因一项可选的通知授权而打断用户或声音授权流程。
                if (automaticVisit == null && Build.VERSION.SDK_INT >= 33 &&
                    ContextCompat.checkSelfPermission(this, "android.permission.POST_NOTIFICATIONS") !=
                    PackageManager.PERMISSION_GRANTED
                ) {
                    permissionLauncher.launch("android.permission.POST_NOTIFICATIONS")
                }
                withConfirmedCarWifi {
                    val automatic = automaticVisit != null
                    automaticVisit = null
                    autoStartedAudioService = false
                    SessionController.startConnection(this, automatic)
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        automaticVisit = savedInstanceState?.takeIf { it.containsKey("targetWifiVisit") }?.getLong("targetWifiVisit")
        autoStartedAudioService = savedInstanceState?.getBoolean("autoStartedAudioService") == true
        audioGrantStep = savedInstanceState?.getString("soundGrantStep")?.let { stored ->
            AudioGrantStep.entries.firstOrNull { it.name == stored }
        }
        grantDeadline = savedInstanceState?.getLong("soundGrantDeadline") ?: 0L
        if (audioGrantStep == AudioGrantStep.CONNECT_SERVICE || audioGrantStep == AudioGrantStep.MANUAL_SERVICE) {
            mainHandler.post(awaitProjection)
        }
        io.github.shaonialife.cardeck.ui.PhoneWindowFrame.install(this, R.layout.activity_main, home = true)
        findViewById<View>(R.id.btnCarShortcuts).setOnClickListener { io.github.shaonialife.cardeck.ui.CarShortcutDialog(this).open() }
        localLyricsImport = io.github.shaonialife.cardeck.ui.LocalLyricsImport(this, savedInstanceState)
        findViewById<View>(R.id.btnLocalLyrics).setOnClickListener { localLyricsImport.open() }
        val lyricsMobileRetry = findViewById<androidx.appcompat.widget.SwitchCompat>(R.id.lyricsMobileRetrySwitch)
        lyricsMobileRetry.isChecked = io.github.shaonialife.cardeck.media.OnlineLyrics.isDirectRetryEnabled(this)
        lyricsMobileRetry.setOnCheckedChangeListener { _, enabled ->
            io.github.shaonialife.cardeck.media.OnlineLyrics.setDirectRetryEnabled(this, enabled)
        }
        findViewById<androidx.appcompat.widget.SwitchCompat>(R.id.onlineLyricsSwitch).apply {
            isChecked = io.github.shaonialife.cardeck.media.OnlineLyrics.isEnabled(this@MainActivity)
            lyricsMobileRetry.isEnabled = isChecked
            setOnCheckedChangeListener { _, enabled ->
                io.github.shaonialife.cardeck.media.OnlineLyrics.setEnabled(this@MainActivity, enabled)
                lyricsMobileRetry.isEnabled = enabled
            }
        }
        // 旋转/重建：沿用原倒计时截止时刻（onResume 据此续弹）
        disclaimerDeadlineAt = savedInstanceState?.getLong(KEY_DISCLAIMER_DEADLINE, 0L) ?: 0L

        deviceSubtitle = findViewById(R.id.deviceSubtitle)
        shizukuChip = findViewById(R.id.shizukuChip)
        shizukuDesc = findViewById(R.id.shizukuDesc)
        shizukuBadge = findViewById(R.id.shizukuBadge)
        heroStateText = findViewById(R.id.heroStateText)
        btnResidualCleanup = findViewById(R.id.btnResidualCleanup)
        btnResidualCleanup.setOnClickListener {
            pendingResidualDisplays?.let { promptResidualDisplays(it) }
        }
        heroSubline = findViewById(R.id.heroSubline)
        heroStats = findViewById(R.id.heroStats)
        findViewById<View>(R.id.btnRefreshBmwScreen).setOnClickListener { SessionController.requestBmwScreenRefresh() }
        findViewById<View>(R.id.btnRetryGt5Audio).setOnClickListener { SessionController.retryGt5Audio(this) }
        heroProgress = findViewById(R.id.heroProgress)
        ctaButton = findViewById(R.id.ctaButton)
        ctaIcon = findViewById(R.id.ctaIcon)
        ctaLabel = findViewById(R.id.ctaLabel)
        audioTag = findViewById(R.id.audioTag)
        readyCount = findViewById(R.id.readyCount)
        ssidInput = findViewById(R.id.ssidInput)
        btDesc = findViewById(R.id.btDesc)
        btBadge = findViewById(R.id.btBadge)
        btnPickTarget = findViewById(R.id.btnPickTarget)
        audioDesc = findViewById(R.id.audioDesc)
        switchVpnCoexistence = findViewById(R.id.switchVpnCoexistence)
        switchAlwaysOn = findViewById(R.id.switchAlwaysOn)
        advBody = findViewById(R.id.advBody)
        advChevron = findViewById(R.id.advChevron)
        shellStateText = findViewById(R.id.shellStateText)
        logBody = findViewById(R.id.logBody)
        logChevron = findViewById(R.id.logChevron)
        switchLog = findViewById(R.id.switchLog)
        logText = findViewById(R.id.logText)
        snackbar = findViewById(R.id.snackbar)

        deviceSubtitle.text = deviceName()
        logText.movementMethod = ScrollingMovementMethod()
        // 控制台在长页面 ScrollView 内：按下时申请父级不拦截竖向手势，否则无法手动滚动
        logText.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN ->
                    v.parent.requestDisallowInterceptTouchEvent(true)
                android.view.MotionEvent.ACTION_MOVE,
                android.view.MotionEvent.ACTION_UP,
                -> updateLogBottomButton()
            }
            false
        }
        findViewById<ImageView>(R.id.btnLogBottom).setOnClickListener {
            // 跳到底部：滚动后自动跟底也随之恢复
            scrollConsoleToBottom()
        }

        // 仅迁移恢复旧版本遗留的屏幕超时备份；本版不再为投屏改写系统超时。
        ScreenDimmer.recoverTimeout(this)
        Bg.run("legacy-audio-volume") {
            AudioSender.recoverLegacyMediaVolume(applicationContext, SessionController::appendLog)
        }

        // Shizuku 授权结果：状态行与英雄卡副标题立即刷新；若用户是被「请求授权」引导
        // 过来的（pendingShizukuThenConnect），授权成功后直接接着走音频选择，不用再点一次。
        shizukuPermissionListener =
            rikka.shizuku.Shizuku
                .OnRequestPermissionResultListener { requestCode, grantResult ->
                    if (requestCode != ShizukuGate.PERMISSION_REQUEST_CODE) return@OnRequestPermissionResultListener
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        val granted = grantResult == PackageManager.PERMISSION_GRANTED
                        log("SHIZUKU: 授权结果 granted=$granted")
                        updateReadyRow()
                        updateShizukuChip()
                        if (granted) {
                            // Shizuku 刚就绪：补一次通知使用权（改包名/重启后首次授权
                            // 的典型场景——onCreate 那次因未就绪已跳过）
                            ensureNotificationAccessAsync()
                        }
                        if (granted && pendingShizukuThenConnect) {
                            pendingShizukuThenConnect = false
                            prepareAudioAndConnect()
                        } else if (!granted) {
                            snack("未获得 Shizuku 授权——连接仍不可用")
                        }
                    }
                }.also {
                    runCatching { rikka.shizuku.Shizuku.addRequestPermissionResultListener(it) }
                }

        // 会话中枢（进程级）：登记 applicationContext + 创建会话对象；
        // 挂屏注册：日志续显 + SSID 回填
        SessionController.ensure(this)
        ScreenDimmer.logSink = { line -> SessionController.appendLog(line) }
        SessionController.logListener = logListener
        // 连接流程的重要提示（WiFi 未开启/热点加入限制等）以 Snackbar 长显
        SessionController.uiHintSink = uiHintSinkRef
        // 加入热点确认弹窗：继续自动加入 / 打开 WLAN 设置手动连。
        // 取消连接时 cancel() 联动关闭（触发 onChoice(null) → 流程检查取消标志中止）
        SessionController.dialogSink = { spec, onChoice ->
            runOnUiThread {
                if (isFinishing || isDestroyed || !spec.isCurrent()) {
                    onChoice(null)
                    return@runOnUiThread
                }
                wifiJoinDialog?.cancel()
                var answered = false
                // 取消（返回键/点外部/被 cancelConnecting 联动关闭）= null，流程据此中止；
                // 「打开 WLAN」除了回调 false，还要把用户送到系统 WLAN 页手动连。
                val dialog =
                    DarkMessageDialog.show(
                        activity = this,
                        title = spec.title,
                        message = spec.message,
                        actions =
                            listOf(
                                DarkMessageDialog.Action(spec.negative) {
                                    answered = true
                                    // 由所属连接流程决定后续动作；“保留热点”不是打开 WLAN。
                                    onChoice(if (spec.isCurrent()) false else null)
                                },
                                DarkMessageDialog.Action(
                                    spec.positive,
                                    DarkMessageDialog.Emphasis.PRIMARY,
                                ) {
                                    answered = true
                                    onChoice(if (spec.isCurrent()) true else null)
                                },
                            ),
                        onCancel = { if (!answered) onChoice(null) },
                    )
                wifiJoinDialog = dialog
                wifiJoinDialogCurrent = spec.isCurrent
                dialog.setOnDismissListener {
                    if (wifiJoinDialog === dialog) {
                        wifiJoinDialog = null
                        wifiJoinDialogCurrent = null
                    }
                }
            }
        }
        SessionController.ssidSink = ssidSink
        renderConsole(SessionController.logText())

        setUpUiControls()
        if (BuildConfig.COMPAT_EDITION) {
            findViewById<View>(R.id.btnCompatibilityProfiles).apply {
                visibility = View.VISIBLE
                setOnClickListener {
                    io.github.shaonialife.cardeck.ui.CompatAudioDialog(this@MainActivity, ::showTargetPicker, ::refreshCompatibilityLabel).open()
                }
            }
        }
        findViewById<androidx.appcompat.widget.SwitchCompat>(R.id.carWifiAutoSwitch).apply {
            isChecked = CarWifiAutoConnect.enabled(this@MainActivity)
            setOnCheckedChangeListener { _, enabled ->
                CarWifiAutoConnect.setEnabled(this@MainActivity, enabled)
                updateCarWifiHint()
                if (enabled) {
                    val needed = mutableListOf<String>()
                    if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                        needed += listOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)
                    }
                    if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED)
                        needed += Manifest.permission.BLUETOOTH_CONNECT
                    if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.NEARBY_WIFI_DEVICES) != PackageManager.PERMISSION_GRANTED)
                        needed += Manifest.permission.NEARBY_WIFI_DEVICES
                    if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                        needed += Manifest.permission.POST_NOTIFICATIONS
                    if (needed.isNotEmpty()) autoWifiIdentityPermission.launch(needed.toTypedArray())
                }
            }
        }
        updateCarWifiHint()
        onBackPressedDispatcher.addCallback(this, returnToConnection)
        HomeTab.entries.forEach { tab ->
            findViewById<View>(tab.buttonId).setOnClickListener { selectHomeTab(tab) }
        }
        setupConnectionChecklist(savedInstanceState?.getBoolean("checklistExpanded") == true)
        val savedTab = savedInstanceState?.getString("homeTab")
        selectHomeTab(HomeTab.entries.firstOrNull { it.name == savedTab } ?: HomeTab.CONNECT)
        // 以横屏启动时不会触发 onConfigurationChanged，这里按当前方向定一次排布。
        // 首次调用时 contentArea 未测量（width=0，只能退回屏宽估算），
        // 布局完成后再精确重算一次，避免英雄卡宽度与右栏让位差几个像素。
        val startLandscape =
            resources.configuration.orientation ==
                android.content.res.Configuration.ORIENTATION_LANDSCAPE
        applyContentLayout(startLandscape)
        findViewById<android.widget.FrameLayout>(R.id.contentArea).post {
            if (!isFinishing && !isDestroyed) applyContentLayout(startLandscape)
        }

        // 免责声明：未接受当前版本时强制弹（不可取消、需倒计时 + 滑到底）。
        // savedState 非空（旋转/重建）时复用原截止时刻，不重新计时。
        if (savedInstanceState == null &&
            needsDisclaimerAtLaunch(
                DisclaimerPrefs.acceptedVersion(this),
                DisclaimerPrefs.CURRENT_VERSION,
            )
        ) {
            showDisclaimer(requireAcceptance = true)
        }
    }

    /** 底部「免责声明」入口：只读重看（不限制时长、不要求滑到底）。 */
    private fun showDisclaimer(requireAcceptance: Boolean) {
        if (activeDisclaimer?.isShowing == true) return
        if (requireAcceptance && disclaimerDeadlineAt == 0L) {
            disclaimerDeadlineAt = SystemClock.elapsedRealtime() + DisclaimerDialog.COUNTDOWN_MS
        }
        activeDisclaimer =
            DisclaimerDialog
                .show(
                    activity = this,
                    requireAcceptance = requireAcceptance,
                    deadlineAt = disclaimerDeadlineAt,
                    onDecline = {
                        // 放弃使用：结束本任务并退出（不用 System.exit，保留正常生命周期收尾）。
                        // 若已有会话在跑，先正常断开，避免留下无人管理的推流与虚拟屏。
                        runCatching { SessionController.disconnect(this) }
                        finishAndRemoveTask()
                    },
                    onDismiss = { activeDisclaimer = null },
                )
    }

    /** onCreate 的 UI 初始化尾部：开关/按钮/折叠卡（会话逻辑不变，仅挂新界面）。 */
    private fun setUpUiControls() {
        val preferences = getSharedPreferences("settings", Context.MODE_PRIVATE)
        // 清理旧版本遗留的模式偏好（模式已固定为「隐形屏」启动器）
        if (preferences.contains("mode")) {
            preferences.edit().remove("mode").apply()
        }

        // ---- 免责声明（只读重看）----
        findViewById<LinearLayout>(R.id.btnDisclaimer).setOnClickListener {
            showDisclaimer(requireAcceptance = false)
        }

        // ---- Shizuku 状态行：未就绪时点它直接看引导（与「启动连接」被拦下同一套文案）----
        findViewById<LinearLayout>(R.id.rowShizuku).setOnClickListener {
            val state = ShizukuGate.state(this)
            if (state == ShizukuGate.State.READY) {
                ensureTouchServiceReady { snack("触控服务已接通") }
            } else {
                promptShizukuNotReady(state)
            }
        }

        // 只保存下次连接的偏好，避免会话中切换开关改变当前网络请求。
        switchVpnCoexistence.isChecked = VpnCoexistencePrefs.isEnabled(this)
        switchVpnCoexistence.setOnCheckedChangeListener { _, checked ->
            VpnCoexistencePrefs.setEnabled(this, checked)
            snack("详细网络日志设置已保存，下次连接生效")
        }
        if (Build.MANUFACTURER.equals("samsung", ignoreCase = true)) {
            findViewById<TextView>(R.id.vpnCoexistenceHint).setText(R.string.samsung_coexistence_hint)
            findViewById<View>(R.id.btnAppMobileData).apply {
                visibility = View.VISIBLE
                val routing = DirectMobileDataDialog(this@MainActivity)
                setOnClickListener { routing.open() }
            }
        }

        // 保留原自动暗幕偏好，不更改手机的系统超时或锁屏设置。
        ScreenDimmer.enabled =
            preferences.getBoolean("alwaysOn", true)
        switchAlwaysOn.isChecked = ScreenDimmer.enabled
        switchAlwaysOn.setOnCheckedChangeListener { _, checked ->
            ScreenDimmer.enabled = checked
            preferences.edit().putBoolean("alwaysOn", checked).apply()
            if (checked) {
                if (!android.provider.Settings.canDrawOverlays(this)) {
                    promptOverlayPermission("已开启「自动省电暗幕」。")
                } else {
                    ScreenDimmer
                        .attach(this)
                }
            }
            ScreenDimmer.applyOptions()
            log("MODE: 自动省电暗幕 ${if (checked) "开启" else "关闭"}")
        }

        // ---- 英雄卡主操作 ----
        ctaButton.setOnClickListener {
            when (heroState) {
                HeroState.CONNECTED -> promptDisconnect()
                // 前置检查：Shizuku（硬性依赖）→ 蓝牙权限/开关 → 音频选择
                HeroState.IDLE -> {
                    automaticVisit = null
                    CarWifiAutoConnect.manualAction(this)
                    prepareAudioAndConnect()
                }
                // 连接中可取消：卡在错误网络/等待回连时用户主动脱身（弹窗防误触）
                HeroState.CONNECTING -> promptCancelConnecting()
                null -> {}
            }
        }

        // ---- 连接准备 ----
        findViewById<TextView>(R.id.btnWifi).setOnClickListener {
            val ssid = ssidInput.text.toString().trim()
            // 自动加入不可用时的手动兜底：密码先进剪贴板，系统 WLAN 页粘贴即可
            val psk = SessionController.lastWifiPsk
            if (psk != null) {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("carplay-wifi", psk))
                snack("热点密码已复制（${psk.length} 位）——粘贴到密码框即可")
                log(
                    "WiFi: 热点密码已复制到剪贴板，选择 \"$ssid\" 粘贴密码；" +
                        "若提示\"无法访问互联网\"请选择保持连接",
                )
            } else {
                val appBound = SessionController.hasBoundCarWifi()
                val systemWifiPresent = runCatching {
                    val manager = getSystemService(ConnectivityManager::class.java) ?: return@runCatching null
                    manager.allNetworks.any { network ->
                        manager.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
                    }
                }.getOrNull()
                val message = when {
                    appBound -> "应用已接入车机热点，可返回查看连接进度"
                    systemWifiPresent == true -> "系统已有 Wi‑Fi 连接，应用仍在等待车机热点信息"
                    ssid.isEmpty() -> "等待车机提供热点名称，请从车机发起连接"
                    else -> "应用尚未收到车机热点密码"
                }
                snack(message)
                log("WiFi: 打开系统 WLAN · 热点框有值=${ssid.isNotEmpty()} 已收到密码=false " +
                    "系统有WiFi=$systemWifiPresent 应用绑定车机热点=$appBound")
            }
            try {
                startActivity(android.content.Intent(android.provider.Settings.ACTION_WIFI_SETTINGS))
            } catch (_: Exception) {
                log("WiFi: 无法打开WLAN设置，请手动前往 设置 > WLAN")
            }
        }

        // 目标车机选择：配对了多台车机时指定唯一目标（只向它发请求/只接受它连入）
        btnPickTarget.setOnClickListener { showTargetPicker() }

        // 这个入口编辑后续连接的默认值，也能单独发起本次系统授权。
        findViewById<View>(R.id.rowConnectionAudio).setOnClickListener { editConnectionSound() }
        findViewById<View>(R.id.btnDeskPreview).setOnClickListener {
            startActivity(Intent(this, io.github.shaonialife.cardeck.launcher.DeskPreviewActivity::class.java))
        }
        findViewById<TextView>(R.id.btnVerifiedWlan).also { button ->
            val chooser = io.github.shaonialife.cardeck.ui.PreviewWlanDialog
            button.text = chooser.label(this)
            button.setOnClickListener { chooser.show(this) { button.text = chooser.label(this) } }
        }
        findViewById<View>(R.id.btnCarPicture).setOnClickListener {
            io.github.shaonialife.cardeck.ui.CarPictureDialog.show(this)
        }
        findViewById<View>(R.id.btnAudioMark).setOnClickListener {
            io.github.shaonialife.cardeck.audio.AudioWatch.mark(this)
        }

        // ---- 车机显示 ----
        findViewById<LinearLayout>(R.id.rowDim).setOnClickListener {
            if (!android.provider.Settings.canDrawOverlays(this)) {
                promptOverlayPermission("手动省电暗幕需要此权限。")
                return@setOnClickListener
            }
            ScreenDimmer.attach(this)
            if (!ScreenDimmer
                    .isAttached()
            ) {
                snack("暗幕未就绪（连接成功后自动启用）")
                return@setOnClickListener
            }
            ScreenDimmer
                .enterDimNow()
            log("DIMMER: 手动省电暗幕（仍未锁定，点击屏幕恢复）")
        }

        widgetSettings.bind()
        findViewById<TextView>(R.id.btnWallpaperPick).setOnClickListener {
            wallpaperPicker.launch(
                androidx.activity.result.PickVisualMediaRequest(
                    androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly,
                ),
            )
        }
        findViewById<TextView>(R.id.btnWallpaperReset).setOnClickListener {
            WallpaperStore.resetToDefault(this) { ok ->
                log("WALLPAPER: ${if (ok) "已恢复随车机配色切换的默认壁纸" else "恢复失败"}")
                if (!isDestroyed) snack(if (ok) "已恢复默认壁纸" else "恢复失败")
            }
        }

        // ---- 折叠卡：高级 / 日志 ----
        bindExpandable(R.id.advHeader, advBody, advChevron)
        bindExpandable(R.id.logHeader, logBody, logChevron)

        // ---- Shell 全局状态 ----
        findViewById<View>(R.id.btnShellRefresh).setOnClickListener { refreshShellState() }
        findViewById<View>(R.id.btnShellReset).setOnClickListener { resetShellState() }
        refreshShellState(startupCheck = true)

        // ---- 日志开关（默认开；关闭后不采集、不渲染；选择持久化） ----
        var logEnabled = preferences.getBoolean("logEnabled", true)
        SessionController.logEnabled = logEnabled
        switchLog.isChecked = logEnabled
        switchLog.setOnCheckedChangeListener { _, checked ->
            logEnabled = checked
            SessionController.logEnabled = checked
            preferences.edit().putBoolean("logEnabled", checked).apply()
            renderConsole(SessionController.logText())
        }
        findViewById<ImageView>(R.id.btnClearLog).setOnClickListener {
            // 清除缓冲后必须显式重渲染：日志回调是增量追加语义，clearLog 的通知
            // 无法清 UI（见 SessionController.clearLog 注释，「点了没反应」根因）
            SessionController.clearLog()
            renderConsole(SessionController.logText())
        }
        findViewById<ImageView>(R.id.btnCopyLog).setOnClickListener {
            val text = SessionController.logText()
            if (text.isEmpty()) {
                snack("日志为空")
                return@setOnClickListener
            }
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("BmwDeck 日志", text))
            snack("已复制 ${text.length} 字符日志")
        }
        findViewById<ImageView>(R.id.btnExportLog).setOnClickListener { exportLogFile() }
        // 长按导全部历史：默认只导本次启动，历史日志量大时按需手动取
        findViewById<ImageView>(R.id.btnExportLog).setOnLongClickListener {
            exportLogFile(LogExporter.Scope.ALL)
            true
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            permissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
        }

        // 通知使用权（媒体会话枚举，音乐卡数据源）：Shizuku 就绪时可静默授予。
        // 幂等可重试——启动时不一定就绪（重启后 Shizuku 未运行、改包名后未授权），
        // 所以 Shizuku 授权成功、连接建立等时机都会再调一次。
        ensureNotificationAccessAsync()

        // ---- 车机设置（手机侧二级菜单：桌面/横屏/超采样/dock/中控地图） ----
        findViewById<LinearLayout>(R.id.btnCarSettings).setOnClickListener {
            startActivity(android.content.Intent(this, PhoneSettingsActivity::class.java))
        }

        // 注册屏幕状态观察；只在用户开启暗幕时请求覆盖手机显示的权限。
        ScreenDimmer.attach(this)
        ScreenDimmer.applyOptions()
        if (ScreenDimmer.enabled && !android.provider.Settings.canDrawOverlays(this)) {
            promptOverlayPermission("「自动省电暗幕」已开启。")
        }

        TouchRouter.logSink = { line -> log(line) }
        VirtualLauncher.logSink = { line -> log(line) }
        CarInputClient.logSink = { line -> log(line) }

        log("BmwDeck Phase 0 就绪")
        log("真车：开启蓝牙、Wi-Fi 与移动数据，与车机配对后点「启动连接」，BmwDeck 会尝试自动加入车机热点")
        log("若停在等待车机回连，请在车机「移动设备」中选择本手机的 Apple CarPlay/连接；自动加入热点失败时再手动加入")
        log("测试台：两台手机蓝牙配对 -> 备用机跑 xcertplay 无线模式 -> 点「启动连接」等待回连")
    }

    private fun bindExpandable(
        headerId: Int,
        body: View,
        chevron: ImageView,
    ) {
        val header = findViewById<View>(headerId)
        chevron.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        androidx.core.view.ViewCompat.setStateDescription(header, if (body.visibility == View.VISIBLE) "已展开" else "已收起")
        header.setOnClickListener {
            val opening = body.visibility != View.VISIBLE
            androidx.core.view.ViewCompat.setStateDescription(header, if (opening) "已展开" else "已收起")
            body.visibility = if (opening) View.VISIBLE else View.GONE
            chevron
                .animate()
                .rotation(if (opening) 180f else 0f)
                .setDuration(250L)
                .start()
        }
    }

    // ==================== 英雄卡状态机 ====================

    private fun tickHero() {
        dismissStaleWifiDialog()
        val s =
            when {
                SessionController.videoSender?.hasSentPicture == true -> HeroState.CONNECTED
                SessionController.isSessionRunning() || SessionController.sessionStarting.get() ->
                    HeroState.CONNECTING
                else -> HeroState.IDLE
            }
        if (s != heroState) {
            if (s == HeroState.CONNECTED) connectedAt = SystemClock.elapsedRealtime()
            heroState = s
            applyHeroState(s)
        }
        // 连接中：副标题跟随阶段提示（英雄卡内即可见，不必划到底部看日志）
        if (s == HeroState.CONNECTING) {
            val progress = SessionController.visibleConnectionProgress()
            heroStateText.text = progress?.stage?.title ?: "正在连接"
            heroSubline.text = progress?.summary(SystemClock.elapsedRealtime()) ?: DEFAULT_CONNECTING_HINT
        }
        // 启动残留屏检查进行中：状态与副标题临时切换为检查提示
        if (s == HeroState.IDLE && startupCheckRunning) {
            heroStateText.text = "检查中"
            heroSubline.text = "正在检查残留屏…"
            heroProgress.visibility = View.VISIBLE
        }
        if (s == HeroState.IDLE && !startupCheckRunning) {
            val gate = ShizukuGate.state(this)
            val residual = pendingResidualDisplays
            val hint = when {
                gate != ShizukuGate.State.READY -> ShizukuGate.guidanceOf(gate).title + "。点右上角服务状态查看。"
                residual != null -> "上次会话有 ${residual.size} 个虚拟屏待清理。"
                else -> "与车机蓝牙配对后，即可启动无线连接。"
            }
            if (heroSubline.text != hint) heroSubline.text = hint
        }
        updateConnectedSubline()
        updateHeroStats()
        updateAudioTag()
        val soundStatus = if (s == HeroState.CONNECTED) io.github.shaonialife.cardeck.audio.AudioWatch.status(this) else ""
        val soundVisibility = if (soundStatus.isEmpty()) View.GONE else View.VISIBLE
        findViewById<View>(R.id.btnAudioMark).visibility = soundVisibility
        findViewById<TextView>(R.id.audioHealth).apply {
            visibility = soundVisibility
            if (text.toString() != soundStatus) text = soundStatus
        }
        findViewById<View>(R.id.gt5AudioRecovery).visibility = gt5AudioRecoveryVisibility(
            BuildConfig.COMPAT_EDITION, s == HeroState.CONNECTED, SessionController::canRetryGt5Audio,
        )
        updateReadyRow()
        updateShizukuChip()
    }

    /**
     * 英雄卡统计行（仅连接时显示）：运行时分辨率 + 实际/目标帧率。
     * 实际帧率 = 1s 轮询对已发帧计数取差值；新会话计数归零时先对齐基线。
     */
    private fun updateHeroStats() {
        if (heroState != HeroState.CONNECTED) return
        val sent = SessionController.videoSender?.framesSentTotal ?: 0
        if (sent < lastSentFrames) lastSentFrames = sent
        val fps = sent - lastSentFrames
        lastSentFrames = sent
        heroStats.text =
            "分辨率 ${SessionController.activeScalePercent}% · " +
            "$fps/${SessionController.activeTargetFps} fps"
    }

    private fun applyHeroState(s: HeroState) {
        heroStateText.text =
            when (s) {
                HeroState.IDLE -> "未连接"
                HeroState.CONNECTING -> "正在连接"
                HeroState.CONNECTED -> "已连接"
            }
        heroProgress.visibility = if (s == HeroState.CONNECTING) View.VISIBLE else View.GONE
        heroStats.visibility = if (s == HeroState.CONNECTED) View.VISIBLE else View.GONE
        findViewById<View>(R.id.btnRefreshBmwScreen).visibility =
            if (s == HeroState.CONNECTED && SessionController.canRefreshBmwScreen()) View.VISIBLE else View.GONE

        when (s) {
            HeroState.IDLE -> {
                styleCta(R.drawable.phone_cta, R.color.phone_on_cta, R.drawable.ic_play, "启动连接")
                audioTag.visibility = View.GONE
            }
            HeroState.CONNECTING -> {
                styleCta(R.drawable.phone_cta, R.color.phone_on_cta, R.drawable.ic_close, "取消连接")
                audioTag.visibility = View.GONE
            }
            HeroState.CONNECTED -> {
                styleCta(R.drawable.bg_cta_outline_err, R.color.m3_error, R.drawable.ic_power, "断开连接")
                audioTag.visibility = View.VISIBLE
            }
        }

        ctaIcon.rotation = 0f
    }

    /** 英雄卡主操作按钮统一样式（三个状态仅风格/图标/文案不同）。 */
    private fun styleCta(
        bgRes: Int,
        colorRes: Int,
        iconRes: Int,
        label: String,
    ) {
        ctaButton.setBackgroundResource(bgRes)
        ctaLabel.setTextColor(getColor(colorRes))
        ctaIcon.imageTintList =
            android.content.res.ColorStateList
                .valueOf(getColor(colorRes))
        ctaIcon.setImageResource(iconRes)
        ctaLabel.text = label
        ctaButton.isEnabled = true
    }

    private fun updateConnectedSubline() {
        if (heroState != HeroState.CONNECTED) return
        val elapsed = SystemClock.elapsedRealtime() - connectedAt
        val mm = elapsed / 60_000
        val ss = elapsed % 60_000 / 1_000
        val ssid =
            ssidInput.text
                .toString()
                .trim()
                .ifEmpty { "车机热点" }
        val canReturn = SessionController.canRefreshBmwScreen()
        findViewById<View>(R.id.btnRefreshBmwScreen).visibility = if (canReturn) View.VISIBLE else View.GONE
        heroSubline.text = String.format(Locale.US, "手机已送出画面 · %s · %02d:%02d%s",
            ssid, mm, ss, sentPictureHint(elapsed, canReturn))
    }

    private fun updateAudioTag() {
        val pictureSent = heroState == HeroState.CONNECTED
        val gt5Session = BuildConfig.COMPAT_EDITION && pictureSent && SessionController.isGt5AudioSession()
        findViewById<View>(R.id.gt5MainAudioHint).visibility =
            if (gt5Session && SessionController.gt5MainAudioReturnPending()) View.VISIBLE else View.GONE
        if (!pictureSent) return
        val sender = SessionController.audioSender?.takeIf { SessionController.audioEnabledForSession }
        val status = if (gt5Session) sender?.gt5AudioStatus() ?: Gt5AudioStatus.STOPPED else null
        val on = if (gt5Session) status == Gt5AudioStatus.SENDING else SessionController.audioEnabledForSession
        val icon =
            ContextCompat.getDrawable(
                this,
                if (on) R.drawable.ic_music_small else R.drawable.ic_volume_off_small,
            )!!
        DrawableCompat.setTint(icon.mutate(), getColor(if (on) R.color.m3_ok else R.color.m3_outline))
        audioTag.setCompoundDrawablesWithIntrinsicBounds(icon, null, null, null)
        audioTag.setText(connectionAudioStatusLabel(status, on))
    }

    private fun refreshCompatibilityLabel() {
        if (BuildConfig.COMPAT_EDITION) {
            val address = TargetDevicePrefs.get(this)?.address
            val label = if (CompatAudioPrefs.isUniversal(this, address)) {
                R.string.phone_compat_profiles_universal
            } else {
                R.string.phone_compat_profiles
            }
            findViewById<TextView>(R.id.btnCompatibilityProfiles).setText(label)
        }
    }

    /**
     * 连接准备计数：Shizuku、热点 SSID 和蓝牙配对。声音共享只在需要时请求，单独显示。
     *
     * Shizuku 是**硬性前置**（未就绪时连接会被拦下），所以计入总数并单独渲染状态行。
     */
    private fun updateReadyRow() {
        refreshCompatibilityLabel()
        var ready = 0
        val shizukuState = ShizukuGate.state(this)
        val shizukuReady = shizukuState == ShizukuGate.State.READY && CarInputClient.isReady()
        if (shizukuReady) ready++
        updateShizukuRow(shizukuState)
        if (ssidInput.text
                .toString()
                .trim()
                .isNotEmpty()
        ) {
            ready++
        }
        val btGranted =
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED
        var bondedCount = -1
        if (btGranted) {
            try {
                val adapter =
                    (getSystemService(Context.BLUETOOTH_SERVICE) as android.bluetooth.BluetoothManager)
                        .adapter
                bondedCount = adapter?.bondedDevices?.size ?: -1
            } catch (_: SecurityException) {
                bondedCount = -1
            }
        }
        if (bondedCount > 0) ready++

        btBadge.visibility = if (bondedCount >= 0) View.VISIBLE else View.GONE
        if (bondedCount >= 0) {
            val target = TargetDevicePrefs.get(this)
            if (bondedCount > 0) {
                setPhoneBadge(btBadge, true)
                btBadge.text = "就绪"
                btDesc.text =
                    if (target != null) {
                        "目标「${target.name}」· 只向该设备发请求"
                    } else if (bondedCount > 1) {
                        "已配对 $bondedCount 台 · 未指定目标将逐个尝试"
                    } else {
                        "已与 $bondedCount 台设备配对 · 连接自动回连"
                    }
            } else {
                setPhoneBadge(btBadge, false)
                btBadge.text = "未配对"
                btDesc.text = "尚未配对——点「选择设备」扫描并配对车机"
            }
            // 目标设备已不在已配对列表（如系统里删了配对）时提示重选
            if (target != null && bondedCount > 0) {
                val stillBonded =
                    try {
                        (getSystemService(Context.BLUETOOTH_SERVICE) as android.bluetooth.BluetoothManager)
                            .adapter
                            ?.bondedDevices
                            ?.any { TargetDevicePrefs.matches(target, it.address) } == true
                    } catch (_: SecurityException) {
                        true
                    }
                if (!stillBonded) {
                    setPhoneBadge(btBadge, false)
                    btBadge.text = "需重选"
                    btDesc.text = "目标「${target.name}」已不在配对列表——请重新选择设备"
                }
            }
            // 弹窗内可扫描并直接配对未配对设备，因此不再只在「已有配对」时显示：
            // 一台都没配对时，这里正是用户的入口。
            btnPickTarget.visibility = View.VISIBLE
        } else {
            btnPickTarget.visibility = View.GONE
        }
        val settings = ConnectionAudioSettings.read(this)
        val sharingActive = CarPlayService.mediaProjection != null
        audioDesc.text = if (showId6SoundControls()) id6AudioStatus() else when (settings.sound) {
            ConnectionSound.SILENT -> "仅画面"
            ConnectionSound.ASK -> if (sharingActive) "本次已授权" else "每次询问"
            ConnectionSound.PLAY -> when {
                sharingActive -> "声音已授权"
                settings.wholeScreen && Build.VERSION.SDK_INT >= 34 -> "声音与整屏共享"
                else -> "车机播放声音"
            }
        }
        readyCount.text = "$ready/3"
    }

    private fun setPhoneBadge(badge: TextView, ready: Boolean) {
        badge.backgroundTintList = android.content.res.ColorStateList.valueOf(getColor(if (ready) R.color.phone_tag else R.color.phone_caution_bg))
        badge.setTextColor(getColor(if (ready) R.color.phone_ok else R.color.phone_caution))
    }

    /**
     * 「连接准备」里的 Shizuku 状态行：状态即事实源（每次对账时读一次）。
     * 未就绪时点整行直接给引导弹窗——与点「启动连接」被拦下时看到的是同一套文案。
     */
    private fun updateShizukuRow(state: ShizukuGate.State) {
        val ready = state == ShizukuGate.State.READY && CarInputClient.isReady()
        setPhoneBadge(shizukuBadge, ready)
        shizukuBadge.text = if (ready) "就绪" else "未就绪"
        shizukuDesc.text =
            when (state) {
                ShizukuGate.State.READY -> if (ready) "权限已就绪 · 触控服务已接通" else "权限已就绪 · 触控服务未接通，点此重试"
                ShizukuGate.State.NOT_RUNNING -> "尚未连接到 Shizuku——点此检查"
                ShizukuGate.State.UNAUTHORIZED -> "未授权本应用——点此请求授权"
                ShizukuGate.State.NOT_INSTALLED -> "未安装 Shizuku——点此查看说明"
            }
    }

    // ---- 目标车机选择弹窗（扫描/配对状态）----

    /** 当前打开的弹窗（扫描回调要往里加行；关闭时统一收尾）。 */
    private var targetPicker: androidx.appcompat.app.AlertDialog? = null

    private var targetPickerReceiver: BroadcastReceiver? = null

    /** 弹窗内已展示的扫描结果（按地址去重；已配对的单独进上组，不进这里）。 */
    private val scannedTargets = LinkedHashMap<String, TargetPickerEntry>()

    /** 扫描期间点过「配对」的设备地址（配对完成后自动选中为目标）。 */
    private var pendingBondAddress: String? = null
    private var guidedBond: TargetDevicePrefs.Target? = null
    private var guidedBondTimeout: Runnable? = null

    private data class TargetPickerEntry(
        val address: String,
        val name: String,
        val rssi: Int,
        val bonded: Boolean,
    )

    /** 扫描权限被拒后置位：授权回调里继续（弹窗可能已关，则忽略）。 */
    private var pendingTargetScan = false

    private val targetScanPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            log("BT-SCAN: BLUETOOTH_SCAN 授权: $granted")
            if (granted && pendingTargetScan) {
                pendingTargetScan = false
                targetPicker?.let { startTargetScan(it) }
            } else if (!granted) {
                pendingTargetScan = false
                targetPicker?.let { _ ->
                    updatePickerStatus("未授予「附近的设备」权限——无法扫描；可到系统设置授权后重开本弹窗", warn = true)
                    pickerToast("未授予「附近的设备」权限——无法扫描附近设备")
                }
            }
        }

    /**
     * 目标车机选择弹窗（2026-10-18 改版）：
     *  组 1「已配对」——直接选用（车机无线 CarPlay 的前置是系统级蓝牙配对）；
     *  组 2「附近的设备」——实时扫描（经典蓝牙 discovery），点击未配对设备即发起
     *  系统配对，配对成功后自动设为目标。
     *
     * 首行「自动（不指定）」保留原有语义：出站逐个尝试、入站来者不拒；
     * 选定后出站只连目标、入站拒绝非目标（防误连家里另一台车机）。
     * 选择立即生效（链路动态读取目标，无需重连）。
     */
    private fun showTargetPicker() {
        val adapter =
            try {
                (getSystemService(Context.BLUETOOTH_SERVICE) as android.bluetooth.BluetoothManager)
                    .adapter
            } catch (_: Exception) {
                null
            }
        if (adapter == null || !adapter.isEnabled) {
            snack("蓝牙未开启——请先开启蓝牙")
            return
        }
        val view = layoutInflater.inflate(R.layout.dialog_target_picker, null)
        val dialog =
            androidx.appcompat.app.AlertDialog
                .Builder(this)
                .setView(view)
                .create()
        targetPicker = dialog
        scannedTargets.clear()
        pendingBondAddress = null
        view.findViewById<TextView>(R.id.btnCancelPicker).setOnClickListener { dialog.dismiss() }
        view.findViewById<TextView>(R.id.btnRescan).setOnClickListener { startTargetScan(dialog) }
        renderBondedGroup(view)
        dialog.setOnDismissListener {
            cancelGuidedBond()
            stopTargetScan()
            targetPicker = null
            pendingBondAddress = null
            updateReadyRow()
        }
        dialog.setOnShowListener {
            // 面板自带圆角：窗口底色必须透明，否则四角露出方角
            dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
            val width = (resources.displayMetrics.widthPixels * PanelWindow.WIDTH_FRACTION).toInt()
            dialog.window?.setLayout(width, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        dialog.show()
        startTargetScan(dialog)
    }

    /** 渲染「已配对」组：自动行 + 每个已配对设备。 */
    private fun renderBondedGroup(view: View) {
        val list = view.findViewById<LinearLayout>(R.id.bondedList)
        val empty = view.findViewById<TextView>(R.id.bondedEmpty)
        list.removeAllViews()
        val current = TargetDevicePrefs.get(this)
        // 「自动（不指定）」是模式而非设备：单独放在两组之上，不混进「已配对」组
        view.findViewById<LinearLayout>(R.id.autoRowContainer).apply {
            removeAllViews()
            addView(
                inflateTargetRow(
                    name = "自动（不指定目标）",
                    address = "逐个尝试 · 接受任一设备连入",
                    action = if (current == null) "当前" else "选择",
                    highlighted = current == null,
                    iconTint = R.color.m3_outline,
                ) {
                    TargetDevicePrefs.set(this@MainActivity, null)
                    log("TARGET: 已取消目标指定——出站逐个尝试已配对设备，入站接受任一设备")
                    // 先关弹窗再提示（snackbar 在 Activity 窗口内，会被弹窗盖住）
                    targetPicker?.dismiss()
                    snack("已切换为自动（不指定目标）")
                },
            )
        }
        val bonded = bondedDevices()
        empty.visibility = if (bonded.isEmpty()) View.VISIBLE else View.GONE
        bonded.forEach { device ->
            val address = device.address
            val name = deviceDisplayName(device)
            val isCurrent = current != null && TargetDevicePrefs.matches(current, address)
            list.addView(
                inflateTargetRow(
                    name = name,
                    address = address,
                    action = if (isCurrent) "当前" else "选择",
                    highlighted = isCurrent,
                    iconTint = R.color.m3_primary,
                ) {
                    setTarget(device, name, closePicker = true)
                },
            )
        }
    }

    /** 单个设备行（两组共用；highlighted 时名称用主色）。 */
    private fun inflateTargetRow(
        name: String,
        address: String,
        action: String,
        highlighted: Boolean,
        iconTint: Int,
        onClick: () -> Unit,
    ): View {
        val row = layoutInflater.inflate(R.layout.item_target_device, null)
        row.background =
            ContextCompat.getDrawable(
                this@MainActivity,
                if (highlighted) R.drawable.bg_bt_device_row_current else R.drawable.bg_bt_device_row,
            )
        row.findViewById<TextView>(R.id.devName).apply {
            text = name
            setTextColor(getColor(if (highlighted) R.color.m3_primary else R.color.m3_on_surface))
        }
        row.findViewById<TextView>(R.id.devAddr).text = address
        row.findViewById<TextView>(R.id.devAction).apply {
            // 「当前」= 实心绿胶囊 + 对勾 + 深色字；「选择/配对」= 描边胶囊 + 青色字。
            // 只靠色相区分不够（青 #7EDCE6 vs 绿 #7BD8A5 小字号下难辨），改用形态差异。
            if (highlighted) {
                text = "✓ $action"
                setTextColor(getColor(R.color.m3_surface))
                background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_pill_current)
            } else {
                text = action
                setTextColor(getColor(R.color.m3_primary))
                background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_tbtn)
            }
            // 实心/描边切换后 padding 由 drawable 决定，不需要重设
            setPadding(paddingLeft, paddingTop, paddingRight, paddingBottom)
        }
        row.findViewById<ImageView>(R.id.devIcon).setColorFilter(getColor(iconTint))
        row.setOnClickListener { onClick() }
        return row
    }

    /**
     * 开始扫描附近设备：注册 ACTION_FOUND / ACTION_BOND_STATE_CHANGED 后 startDiscovery。
     * 发现结果按地址去重、排除已配对设备（它们在上一组）；点「配对」调 createBond()。
     */
    private fun startTargetScan(dialog: androidx.appcompat.app.AlertDialog) {
        if (guidedBond != null) {
            pickerNotice("请先在手机和车机上完成本次蓝牙配对")
            return
        }
        val adapter =
            try {
                (getSystemService(Context.BLUETOOTH_SERVICE) as android.bluetooth.BluetoothManager)
                    .adapter
            } catch (_: Exception) {
                null
            } ?: return
        val granted =
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) ==
                PackageManager.PERMISSION_GRANTED
        if (!granted) {
            pendingTargetScan = true
            updatePickerStatus("需要「附近的设备」权限才能扫描…", warn = true)
            targetScanPermissionLauncher.launch(Manifest.permission.BLUETOOTH_SCAN)
            return
        }
        val scannedList = dialog.findViewById<LinearLayout>(R.id.scannedList) ?: return
        // 已配对的地址集合：扫描结果里剔掉（避免同一设备在两处出现）
        val bondedAddresses =
            bondedDevices()
                .map { it.address }
                .toSet()
        scannedTargets.clear()
        scannedList.removeAllViews()
        updatePickerStatus("正在扫描附近的蓝牙设备…")
        stopTargetScan()
        val receiver =
            object : BroadcastReceiver() {
                override fun onReceive(
                    context: Context,
                    intent: Intent,
                ) {
                    when (intent.action) {
                        BluetoothDevice.ACTION_FOUND -> {
                            @Suppress("DEPRECATION")
                            val device =
                                intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                                    ?: return
                            val rssi = intent.getShortExtra(BluetoothDevice.EXTRA_RSSI, 0).toInt()
                            onTargetFound(dialog, device, rssi, bondedAddresses)
                        }

                        BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                            val device =
                                intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                                    ?: return
                            val state = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_NONE)
                            onBondStateChanged(dialog, device, state)
                        }
                    }
                }
            }
        targetPickerReceiver = receiver
        val filter =
            IntentFilter().apply {
                addAction(BluetoothDevice.ACTION_FOUND)
                addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
            }
        // 系统（蓝牙栈）发出的广播：必须用 EXPORTED 才能在部分 ROM 上收到
        ContextCompat.registerReceiver(this, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        val started =
            try {
                adapter.startDiscovery()
            } catch (_: SecurityException) {
                false
            }
        if (!started) {
            updatePickerStatus("扫描启动失败——请确认蓝牙已开启后点「重新扫描」", warn = true)
        } else {
            log("BT-SCAN: 开始扫描附近蓝牙设备")
        }
    }

    /** 扫描到一台设备：已配对→忽略；新设备→加一行（点「配对」发起系统配对）。 */
    private fun onTargetFound(
        dialog: androidx.appcompat.app.AlertDialog,
        device: BluetoothDevice,
        rssi: Int,
        bondedAddresses: Set<String>,
    ) {
        val address =
            try {
                device.address
            } catch (_: SecurityException) {
                return
            }
        if (address in bondedAddresses || scannedTargets.containsKey(address)) return
        val name = deviceDisplayName(device)
        scannedTargets[address] = TargetPickerEntry(address, name, rssi, bonded = false)
        val list = dialog.findViewById<LinearLayout>(R.id.scannedList) ?: return
        // 扫描仍在继续：状态行保留并计数，用户知道还可以继续等其它设备。
        // 刻意不走 updatePickerStatus——它会把列表滚到状态行，发现新设备时抢滚动位置。
        dialog.findViewById<TextView>(R.id.scanStatus)?.apply {
            text = "继续扫描中…已发现 ${scannedTargets.size} 台未配对设备"
            setTextColor(getColor(R.color.m3_mono_dim))
            visibility = View.VISIBLE
        }
        list.addView(
            inflateTargetRow(
                name = name,
                address = "$address · ${rssi}dBm",
                action = if (IqooId7BluetoothCompat.enabled(this, TargetDevicePrefs.Target(address, name))) "配对并连接" else "配对",
                highlighted = false,
                iconTint = R.color.m3_amber,
            ) {
                beginBond(device)
            },
        )
    }

    /** 点击未配对设备：先停扫描（扫描期间配对易失败），再 createBond()。 */
    private fun beginBond(device: BluetoothDevice) {
        if (pendingBondAddress != null) return
        val address =
            try {
                device.address
            } catch (_: SecurityException) {
                return
            }
        stopDiscoveryOnly()
        val name = deviceDisplayName(device)
        val target = TargetDevicePrefs.Target(address, name)
        if (IqooId7BluetoothCompat.enabled(this, target)) {
            if (SessionController.isSessionRunning() || SessionController.sessionStarting.get()) {
                pickerNotice("请先结束当前连接，再重新配对")
                return
            }
            if (ShizukuGate.state(this) != ShizukuGate.State.READY || !CarInputClient.isReady()) {
                pickerNotice("请在连接准备中启动 Shizuku 和触控服务")
                return
            }
            if (!SessionController.startFirstCarPlayPairing(this, target)) {
                pickerNotice("CarPlay 蓝牙监听启动失败，请检查蓝牙后重试")
                return
            }
            guidedBond = target
            targetPicker?.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            guidedBondTimeout = Runnable {
                if (guidedBond !== target) return@Runnable
                cancelGuidedBond()
                log("BT-PAIR: 等待首次配对确认超时")
                pickerNotice("请回到车机 Apple CarPlay 搜索页面，再尝试配对")
            }.also { mainHandler.postDelayed(it, 90_000L) }
        }
        pendingBondAddress = address
        val ok =
            try {
                device.createBond()
            } catch (error: SecurityException) {
                log("BT-PAIR: 配对「$name」失败 - 缺少权限：${error.message}")
                false
            }
        if (ok) {
            log("BT-PAIR: 已发起与「$name」($address) 的配对——请在系统弹窗确认")
            pickerNotice("正在配对「$name」：请在系统弹窗确认")
        } else {
            pendingBondAddress = null
            val wasGuided = guidedBond != null
            cancelGuidedBond()
            log("BT-PAIR: 配对「$name」($address) 发起失败（设备可能已配对或蓝牙忙）")
            pickerNotice(
                if (wasGuided) "无法发起配对，请确认车机停在 Apple CarPlay 搜索页面后重试"
                else "无法发起配对——请在系统蓝牙设置中手动配对",
            )
        }
    }

    private fun takeGuidedBond(): TargetDevicePrefs.Target? {
        val target = guidedBond ?: return null
        guidedBond = null
        guidedBondTimeout?.let { mainHandler.removeCallbacks(it) }
        guidedBondTimeout = null
        targetPicker?.window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        return target
    }

    private fun cancelGuidedBond() {
        val target = takeGuidedBond() ?: return
        pendingBondAddress = null
        SessionController.cancelFirstCarPlayPairing(this, target)
    }

    /**
     * 弹窗打开期间的提示。
     *
     * 弹窗是**独立窗口**（更高层级 + 全屏遮罩），Activity 里的 snackbar 必然被它盖住
     * ——用户只能看到底部一条被压暗的色块（2026-10-18 反馈）。系统 Toast 属更高窗口层，
     * 能浮在弹窗之上；同时更新弹窗内的状态行（滚动到可见位置）作为长期可见的说明。
     */
    private fun pickerNotice(message: String) {
        pickerToast(message)
        updatePickerStatus(message, warn = true)
    }

    /**
     * 弹窗打开期间的系统 Toast。系统 Toast 属更高窗口层，能浮在弹窗之上；
     * Activity 内的 snackbar 会被弹窗（独立窗口 + 遮罩）完全盖住。
     */
    private fun pickerToast(message: String) {
        android.widget.Toast
            .makeText(this, message, android.widget.Toast.LENGTH_SHORT)
            .show()
    }

    /** 更新弹窗内的状态行并滚动到可见位置（`scanStatus` 在「附近的设备」标题下）。 */
    private fun updatePickerStatus(
        message: String,
        warn: Boolean = false,
    ) {
        val dialog = targetPicker ?: return
        val status = dialog.findViewById<TextView>(R.id.scanStatus) ?: return
        status.text = message
        status.setTextColor(getColor(if (warn) R.color.m3_amber else R.color.m3_mono_dim))
        status.visibility = View.VISIBLE
        // 状态行在视口外才滚动（用户在浏览上面的已配对列表时不该被抢走位置）。
        status.post {
            val scroll = dialog.findViewById<android.widget.ScrollView>(R.id.pickerScroll) ?: return@post
            val content = scroll.getChildAt(0) ?: return@post
            val top = offsetWithin(status, content)
            val bottom = top + status.height
            val visibleTop = scroll.scrollY
            val visibleBottom = visibleTop + scroll.height
            if (top < visibleTop || bottom > visibleBottom) {
                val y = top - (12 * resources.displayMetrics.density).toInt()
                scroll.smoothScrollTo(0, y.coerceAtLeast(0))
            }
        }
    }

    /** view 相对 ancestor 的内容偏移（沿父链累加 top；ancestor 必须是其祖先）。 */
    private fun offsetWithin(
        view: View,
        ancestor: View,
    ): Int {
        var current: View? = view
        var y = 0
        while (current != null && current !== ancestor) {
            y += current.top
            current = current.parent as? View
        }
        return y
    }

    /** 配对状态变化：成功后设为目标并关弹窗；失败给出提示。 */
    private fun onBondStateChanged(
        dialog: androidx.appcompat.app.AlertDialog,
        device: BluetoothDevice,
        state: Int,
    ) {
        val address =
            try {
                device.address
            } catch (_: SecurityException) {
                return
            }
        if (address != pendingBondAddress) return
        when (state) {
            BluetoothDevice.BOND_BONDED -> {
                pendingBondAddress = null
                val name = deviceDisplayName(device)
                log("BT-PAIR: ✓ 已与「$name」($address) 完成配对——自动设为目标")
                val firstPairing = takeGuidedBond()
                // 先关弹窗再提示：snackbar 在 Activity 窗口内，弹窗未关时会被盖住
                dialog.dismiss()
                setTarget(device, name)
                if (firstPairing != null) {
                    if (SessionController.completeFirstCarPlayPairing(firstPairing)) {
                        log("BT-PAIR: 首次配对已完成，继续使用配对前开启的 CarPlay 监听")
                        snack("已完成蓝牙配对，等待车机启动 CarPlay")
                    } else {
                        SessionController.cancelFirstCarPlayPairing(this, firstPairing)
                        snack("蓝牙已配对，请点「启动连接」继续")
                    }
                    return
                }
                // 「只配对、不连接」：系统/车机在配对完成后常会自动建立 HFP/A2DP
                // 连接，而奥迪实测这种「已连接」状态会让车机拒绝 CarPlay。立即与
                // 1.5s 后各断一次（车机侧重连通常在这两个时间点之间发生）。
                val app = applicationContext
                val preserveProfiles = XiaomiBluetoothProfileCompat.enabled(app, address)
                Bg.run("bt-pair-only") {
                    repeat(2) { attempt ->
                        val selected = TargetDevicePrefs.get(app)
                        if (selected == null || !TargetDevicePrefs.matches(selected, address)) return@run
                        if (preserveProfiles || CompatAudioPrefs.isUniversal(app, address) ||
                            BuildConfig.COMPAT_EDITION && CompatAudioPrefs.forTarget(app, address).useOnePlusId6Fixes) {
                            log("BT-COMPAT: 配对完成，保留当前通话和媒体蓝牙")
                            return@run
                        }
                        val dropped = BtProfiles.disconnect(app, device)
                        if (dropped.isNotEmpty()) {
                            log(
                                "BT-PAIR: 已断开配对后自动建立的 ${dropped.joinToString("/")} 连接" +
                                    "（保持仅配对，避免车机拒绝 CarPlay）",
                            )
                        }
                        if (attempt == 0) {
                            try {
                                Thread.sleep(1_500)
                            } catch (_: InterruptedException) {
                                return@run
                            }
                        }
                    }
                }
            }

            BluetoothDevice.BOND_NONE -> {
                pendingBondAddress = null
                val wasGuided = guidedBond != null
                cancelGuidedBond()
                log("BT-PAIR: 与 $address 配对未完成（用户取消或失败）")
                if (wasGuided) {
                    pickerNotice("配对未完成，请回到车机 Apple CarPlay 页面后重试")
                    return
                }
                // 弹窗仍开着：用 Toast（浮在弹窗之上）+ 弹窗内状态行，不用被遮挡的 snackbar
                pickerNotice("配对未完成——可再点「配对」重试，或到系统蓝牙设置手动配对")
            }
            // BOND_BONDING：继续等（系统确认框未应答）
        }
    }

    /**
     * 设为出站目标；正在进行的连接在下一轮尝试/下一次连入时切换。
     *
     * @param closePicker true = 先关闭设备选择弹窗再提示（snackbar 属 Activity 窗口，
     *   弹窗开着时必被盖住——见 pickerNotice 注释）。
     */
    private fun setTarget(
        device: BluetoothDevice,
        name: String,
        closePicker: Boolean = false,
    ) {
        if (closePicker) targetPicker?.dismiss()
        val previous = TargetDevicePrefs.get(this)
        TargetDevicePrefs.set(this, TargetDevicePrefs.Target(device.address, name))
        log(
            "TARGET: 目标车机已设为「$name」(${device.address})" +
                "——出站只连该设备、入站拒绝其它设备" +
                if (previous != null && previous.address != device.address) {
                    "（原目标「${previous.name}」）"
                } else {
                    ""
                },
        )
        snack("目标已设为「$name」——只向该设备发请求")
        updateReadyRow()
    }

    /** 停掉扫描并注销监听（弹窗关闭/重扫时调用）。 */
    private fun stopTargetScan() {
        stopDiscoveryOnly()
        targetPickerReceiver?.let {
            runCatching { unregisterReceiver(it) }
            targetPickerReceiver = null
        }
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun stopDiscoveryOnly() {
        // 调用点均已先确认 BLUETOOTH_SCAN 已授予（扫描流程入口），且此处整体捕获异常
        try {
            (getSystemService(Context.BLUETOOTH_SERVICE) as android.bluetooth.BluetoothManager)
                .adapter
                ?.cancelDiscovery()
        } catch (_: Exception) {
        }
    }

    private fun bondedDevices(): List<BluetoothDevice> =
        try {
            (getSystemService(Context.BLUETOOTH_SERVICE) as android.bluetooth.BluetoothManager)
                .adapter
                ?.bondedDevices
                ?.toList()
                .orEmpty()
        } catch (_: SecurityException) {
            emptyList()
        }

    /** 设备展示名（无名称时退回地址）；读名需要 BLUETOOTH_CONNECT，异常时用地址。 */
    private fun deviceDisplayName(device: BluetoothDevice): String =
        try {
            device.name?.takeIf { it.isNotBlank() } ?: device.address
        } catch (_: SecurityException) {
            try {
                device.address
            } catch (_: SecurityException) {
                "未知设备"
            }
        }

    /** 设备营销名（ro.product.marketname），取不到时退回 Build.MODEL。 */
    private fun deviceName(): String =
        try {
            val sp = Class.forName("android.os.SystemProperties")
            val get = sp.getMethod("get", String::class.java)
            (get.invoke(null, "ro.product.marketname") as? String)
                ?.takeIf { it.isNotBlank() } ?: Build.MODEL
        } catch (_: Exception) {
            Build.MODEL
        }

    private fun updateShizukuChip() {
        val gateReady = ShizukuGate.state(this) == ShizukuGate.State.READY
        val ready = gateReady && CarInputClient.isReady()
        val status = if (ready) "触控已连接" else if (gateReady) "触控待连接" else "服务未就绪"
        shizukuChip.text = status
        shizukuChip.contentDescription = "Shizuku · $status，查看服务状态"
        shizukuChip.compoundDrawables.getOrNull(0)?.let {
            DrawableCompat.setTint(
                it.mutate(),
                getColor(if (ready) R.color.m3_ok_dot else R.color.m3_amber),
            )
        }
    }

    // ==================== 通用 UI 工具 ====================

    private fun log(message: String) {
        // 写入进程级缓冲（logcat + 文件 + 挂屏渲染均由 SessionController 统一处理）
        SessionController.appendLog(message)
    }

    /** Shell 查询/执行（仅后台线程调用；两个诊断面板共用，勿再各写局部函数）。 */
    private fun shExec(
        cmd: String,
        timeoutMs: Long = 4_000L,
    ): Shell.Result =
        Shell
            .exec(cmd, timeoutMs)

    private fun sh(cmd: String): String = shExec(cmd).output

    /**
     * 导出日志到「下载/BmwDeck/」并弹窗告知位置。
     *
     * 默认只导**本次进程启动之后**的日志（历史轮次对排查是噪音，动辄几百 KB）；
     * 长按导出按钮导全部历史（[LogExporter.Scope.ALL]）。
     * 为什么必须弹窗而不是 snack：snack 只在页面底部浮 2.4s，用户点了导出后
     * 往往正在看日志区、根本注意不到；且失败时也必须有明确反馈（写文件可能因
     * 存储满/媒体库异常失败）。
     */
    private val logExportInProgress = java.util.concurrent.atomic.AtomicBoolean(false)

    private fun exportLogFile(scope: LogExporter.Scope = LogExporter.Scope.CURRENT_SESSION) {
        if (!logExportInProgress.compareAndSet(false, true)) {
            snack("正在采集声音诊断并导出，请稍候…")
            return
        }
        snack("正在采集声音诊断并导出日志，请稍候…")
        Bg.run("export-log") {
            try {
                val diagnostics =
                    runCatching { io.github.shaonialife.cardeck.media.AudioDiagnostics.collect(applicationContext) }
                        .getOrElse { "AUDIO-DIAG: unavailable=${it.javaClass.simpleName}" }
                val location = vehicleLocationSummary().replace('\n', ' ')
                val result =
                    runCatching { LogExporter.export(applicationContext, SessionController.logText(), scope, "$diagnostics\nCAR-GPS: $location") }
                        .getOrNull()
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (result == null) {
                        snack("导出失败——请检查存储空间后重试", 4_000L)
                        return@runOnUiThread
                    }
                    log("日志已导出（${scope.label}）: ${result.displayPath}（${result.bytes} 字节）")
                    val scopeNote =
                        if (scope == LogExporter.Scope.CURRENT_SESSION) {
                            "仅含本次 App 启动之后的日志。需要更早的历史，请长按导出按钮。"
                        } else {
                            "包含历史日志（文件上限 2MB，超出时只保留最近一段）。"
                        }
                    DarkMessageDialog.show(
                        this,
                        title = "日志已导出",
                        message =
                            "文件位置：\n${result.displayPath}\n\n" +
                                "大小：${formatBytes(result.bytes)}\n$scopeNote\n\n" +
                                "可在「文件管理 → 下载 → BmwDeck」中找到，也可直接分享给开发者排查问题。",
                        actions =
                            listOf(
                                DarkMessageDialog.Action("打开文件", DarkMessageDialog.Emphasis.PRIMARY) {
                                    openExportedFile(result.uri, result.displayPath)
                                },
                                DarkMessageDialog.Action("打开文件夹") {
                                    openExportFolder(result.displayPath)
                                },
                                DarkMessageDialog.Action("分享文件") {
                                    shareExportedFile(result.uri)
                                },
                                DarkMessageDialog.Action("关闭", onClick = {}),
                            ),
                    )
                }
            } finally {
                logExportInProgress.set(false)
            }
        }
    }

    /** 人类可读大小：<1KB 显示字节（整数除法会显示成误导性的「0 KB」）。 */
    private fun formatBytes(bytes: Long): String =
        when {
            bytes < 1024 -> "$bytes 字节"
            bytes < 1024 * 1024 -> "${bytes / 1024} KB"
            else -> String.format(Locale.US, "%.1f MB", bytes / 1024.0 / 1024.0)
        }

    /**
     * 打开系统文件管理器并定位到导出目录（DocumentsUI 的 document URI 可直达子目录）。
     *
     * 为什么优先**显式组件**：荣耀 ROM 的隐式 ACTION_VIEW + directory 会被 resolver
     * 乱匹配（2026-10-18 实测弹出了「网易云音乐」默认项）；同一条 intent 用
     * `am start` 却正确落到 DocumentsUI。显式指定 FilesActivity 可跳过 resolver，
     * 失败再逐级回退（别的 ROM 组件名可能不同 → 隐式 → 外部存储根 → 文字指引）。
     */
    private fun openExportFolder(displayPath: String) {
        val folder = displayPath.substringBeforeLast('/')
        val relative = folder.removePrefix("/storage/emulated/0/")
        val dirUri =
            Uri.parse(
                "content://com.android.externalstorage.documents/document/" +
                    "primary%3A" + Uri.encode(relative).replace("/", "%2F"),
            )
        val explicit =
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(dirUri, "vnd.android.document/directory")
                component =
                    android.content.ComponentName(
                        "com.android.documentsui",
                        "com.android.documentsui.files.FilesActivity",
                    )
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        val implicit =
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(dirUri, "vnd.android.document/directory")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        val storageRoot =
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(
                    Uri.parse("content://com.android.externalstorage.documents/root/primary"),
                    "vnd.android.document/directory",
                )
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        for (intent in listOf(explicit, implicit, storageRoot)) {
            if (runCatching { startActivity(intent) }.isSuccess) {
                if (intent !== explicit) snack("请按路径打开：$folder", 5_000L)
                return
            }
        }
        snack("请到「文件管理 → 下载 → BmwDeck」查看", 5_000L)
    }

    /** 用系统默认应用打开（多数 ROM 会落到文件管理器 / 文本查看器预览）。 */
    private fun openExportedFile(
        uri: Uri,
        displayPath: String,
    ) {
        val view =
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "text/plain")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        if (runCatching { startActivity(view) }.isSuccess) return
        // 无文本查看器时退到「文件管理器」：DocumentsUI 的内部存储根（用户按路径进 下载/BmwDeck）
        val storageRoot =
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(
                    Uri.parse("content://com.android.externalstorage.documents/root/primary"),
                    "vnd.android.document/root",
                )
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        if (runCatching { startActivity(storageRoot) }.isSuccess) {
            snack("请按路径打开：$displayPath", 5_000L)
            return
        }
        snack("没有可打开文件的应用——请到文件管理器中按上述路径查找", 5_000L)
    }

    /** 分享日志文件（微信/QQ/邮件等），内容 URI 带临时读权限。 */
    private fun shareExportedFile(uri: Uri) {
        val send =
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        runCatching { startActivity(Intent.createChooser(send, "分享日志文件")) }
            .onFailure { snack("没有可分享的应用") }
    }

    private fun updateLogBottomButton() {
        findViewById<ImageView>(R.id.btnLogBottom)?.visibility =
            if (consoleAtBottom()) View.INVISIBLE else View.VISIBLE
    }

    /** 日志内容最大滚动偏移。 */
    private fun consoleMaxScroll(): Int {
        val layout = logText.layout ?: return 0
        return (
            layout.getLineBottom(layout.lineCount - 1) +
                logText.paddingBottom - logText.height
        ).coerceAtLeast(0)
    }

    /** 是否已在底部（40px 容差：吸收行高舍入，避免永远差几像素判不到底）。 */
    private fun consoleAtBottom(): Boolean = consoleMaxScroll() - logText.scrollY <= 40

    private fun scrollConsoleToBottom() {
        // +16px 过冲补齐舍入差（控制台深色底，过冲不可见；View 不钳制但视觉无感）
        logText.scrollTo(0, consoleMaxScroll() + 16)
        logText.post { updateLogBottomButton() }
    }

    private fun renderConsole(text: String) {
        // 改文本前已在底部（或用户上翻阅读中）：决定本次是否自动跟底
        val follow = consoleAtBottom()
        logText.text =
            if (SessionController.logEnabled) text else "日志采集已关闭（打开「监听日志」开关恢复）"
        logText.post {
            if (follow) scrollConsoleToBottom() else updateLogBottomButton()
        }
    }

    /**
     * 增量追加一行日志（SessionController 逐行直送；此前每行全量 toString + setText
     * 整段文本，高频日志下 UI/GC 双重放大）。超限时从进程缓冲全量对账一次完成裁剪。
     */
    private fun appendConsole(line: String) {
        val follow = consoleAtBottom()
        if (logText.text.length > 44_000) {
            renderConsole(SessionController.logText())
            return
        }
        logText.append(line)
        logText.post {
            if (follow) scrollConsoleToBottom() else updateLogBottomButton()
        }
    }

    private var snackRunnable: Runnable? = null

    /** 自绘 M3 Snackbar（底部反色胶囊，替代 Toast）。 */
    private fun snack(
        message: String,
        durationMs: Long = 2_400L,
    ) {
        snackbar.text = message
        snackbar.visibility = View.VISIBLE
        snackbar.translationY = snackbar.height + 60f
        snackbar
            .animate()
            .translationY(0f)
            .setDuration(260L)
            .start()
        snackRunnable?.let { mainHandler.removeCallbacks(it) }
        snackRunnable =
            Runnable {
                snackbar
                    .animate()
                    .translationY(snackbar.height + 60f)
                    .setDuration(260L)
                    .withEndAction { snackbar.visibility = View.GONE }
                    .start()
            }.also { mainHandler.postDelayed(it, durationMs) }
    }

    /**
     * 解析 dumpsys display 中的 CarPlay 虚拟屏：返回 (displayId, 名称)。
     * 注意 uniqueId 形如 virtual:com.android.shell,2000,CarPlayDock,36——尾数 36 是
     * 代次计数器而非显示屏 ID；真实 ID 在 "displayId=39, uniqueId='…'" 段里。
     */
    private fun parseCarPlayDisplays(dump: String): List<Pair<Int, String>> =
        Regex("displayId=(\\d+), uniqueId='[^']*CarPlay(Dock|AppHi|App|Map)")
            .findAll(dump)
            .map { it.groupValues[1].toInt() to "CarPlay${it.groupValues[2]}" }
            .distinctBy { it.first }
            .toList()

    /** 读取 shell 全局状态（后台线程 + UI 回填）。[startupCheck] 时顺带做残留虚拟屏检测。 */
    private fun refreshShellState(startupCheck: Boolean = false) {
        if (startupCheck) {
            startupCheckRunning = true
            tickHero()
        }
        shellStateText.text = "读取中…"
        Bg.run("shell-state") {
            if (ShizukuGate
                    .state(this) !=
                ShizukuGate.State.READY
            ) {
                runOnUiThread {
                    startupCheckRunning = false
                    if (heroState == HeroState.IDLE) applyHeroState(HeroState.IDLE)
                    shellStateText.text = "Shizuku 未就绪——shell 状态读取需要 Shizuku"
                }
                return@run
            }

            val letterbox =
                Regex("Aspect ratio:\\s*([0-9.]+)")
                    .find(sh("cmd window get-letterbox-style"))
                    ?.groupValues
                    ?.get(1) ?: "?"
            val forceResizable = sh("settings get global force_resizable_activities").ifBlank { "null" }
            val overlay = sh("settings get global overlay_display_devices").ifBlank { "null" }
            val wmSize = sh("wm size").replace("\n", " / ").ifBlank { "?" }
            val wmDensity = sh("wm density").replace("\n", " / ").ifBlank { "?" }
            val carDisplays = parseCarPlayDisplays(sh("dumpsys display"))
            val displays = carDisplays.joinToString(", ") { "${it.second}(${it.first})" }
            val timeout = sh("settings get system screen_off_timeout").ifBlank { "?" }
            val text =
                buildString {
                    appendLine("letterbox 宽高比: $letterbox  （1.05=会话调优生效；0.0=系统默认）")
                    appendLine("force_resizable: $forceResizable  （平板模式实验；默认 null/0）")
                    appendLine("overlay_display_devices: $overlay  （叠加屏实验残留；应为 null）")
                    appendLine("wm size: $wmSize")
                    appendLine("wm density: $wmDensity")
                    appendLine("CarPlay 虚拟屏: " + displays.trim().replace("\n", ", ").ifEmpty { "无" })
                    appendLine("screen_off_timeout: $timeout  （系统设置）")
                }
            runOnUiThread { shellStateText.text = text.trim() }
            if (startupCheck) {
                var residual = carDisplays.filter { it.first !in currentSessionDisplayIds() }
                if (residual.isNotEmpty()) {
                    log(
                        "SHELL: 启动检测到 ${residual.size} 个残留虚拟屏: " +
                            residual.joinToString(", ") { "${it.second}(${it.first})" },
                    )
                    // 残留屏 = 上次会话异常退出（进程被杀）：横屏覆盖的会话末复原
                    // 也没执行——一并清理，避免应用在手机侧残留横屏状态
                    runCatching {
                        val reset =
                            AppOrientationCompat
                                .resetAll(applicationContext, recoverLegacy = true)
                        if (reset > 0) log("ORIENTATION: 残留会话的横屏覆盖已复原 $reset 个")
                    }
                    // 先自动清理一轮（含旧版本 UserService 进程回收——其持有的屏跨进程
                    // 无法 release，只有进程回收能释放；重装 APK 后 Shizuku 按版本复用的
                    // 旧进程正是「点清理释放 0/N」的根因，2026-10-16）。清不掉的再问用户。
                    val released = releaseDisplays(residual.map { it.first })
                    log("SHELL: 启动残留自动清理（释放 $released/${residual.size}）")
                    if (released > 0) {
                        residual =
                            parseCarPlayDisplays(sh("dumpsys display"))
                                .filter { it.first !in currentSessionDisplayIds() }
                    }
                }
                runOnUiThread {
                    startupCheckRunning = false
                    if (residual.isNotEmpty()) {
                        // 用户「暂不」时保留 pending，状态旁的按钮可再次发起清理
                        pendingResidualDisplays = residual
                        updateResidualChip()
                        if (heroState == HeroState.IDLE) applyHeroState(HeroState.IDLE)
                        promptResidualDisplays(residual)
                        // 保留清理记录，用户切到诊断页即可查看。
                        findViewById<View>(R.id.logBody).visibility = View.VISIBLE
                        androidx.core.view.ViewCompat.setStateDescription(findViewById(R.id.logHeader), "已展开")
                        findViewById<ImageView>(R.id.logChevron)
                            .animate()
                            .rotation(180f)
                            .setDuration(250L)
                            .start()
                    } else if (heroState == HeroState.IDLE) {
                        // 无残留：恢复「未连接」默认状态展示
                        applyHeroState(HeroState.IDLE)
                    }
                }
            }

            // 预绑定 UserService：预热触摸注入，并触发旧版本残留进程回收（绑定回调内含
            // reapStaleUserServices——重装 APK 后 Shizuku 不回收的旧进程，其持有的虚拟屏
            // 只有进程回收能释放）。**必须晚于上方残留扫描**：回收会让旧进程的虚拟屏立即
            // 消失，若先于扫描发生，残留清单可能变空 → resetAll（强制横屏复原）被跳过。
            CarInputClient.ensure(this)
        }
    }

    /** 当前会话持有的虚拟屏（不参与残留清理）。 */
    private fun currentSessionDisplayIds(): Set<Int> =
        buildSet {
            val launcher = VirtualLauncher
            listOf(
                launcher.dockDisplayId,
                launcher.appDisplayId,
                launcher.mapDisplayId,
                launcher.gridDisplayId,
            ).forEach { if (it >= 0) add(it) }
        }

    /** 启动检测到残留 CarPlay 虚拟屏：询问是否立即清理（上次会话异常退出遗留）。 */
    private fun promptResidualDisplays(residual: List<Pair<Int, String>>) {
        if (isFinishing || isDestroyed) return
        val names = residual.joinToString("\n") { "· ${it.second}（displayId=${it.first}）" }
        DarkMessageDialog.show(
            activity = this,
            title = "检测到残留虚拟屏",
            message =
                "发现 ${residual.size} 个上次会话遗留的 CarPlay 虚拟屏：\n$names\n\n" +
                    "残留屏会持续占用显示资源，并可能影响下次连接。是否立即清理？",
            actions =
                listOf(
                    DarkMessageDialog.Action("暂不") {},
                    DarkMessageDialog.Action("清理", DarkMessageDialog.Emphasis.PRIMARY) {
                        pendingResidualDisplays = null
                        updateResidualChip()
                        if (heroState == HeroState.IDLE) applyHeroState(HeroState.IDLE)
                        Bg.run("residual-cleanup") {
                            val released = releaseDisplays(residual.map { it.first })
                            log("SHELL: 残留虚拟屏清理完成（释放 $released/${residual.size}）")
                            runOnUiThread {
                                snack("已释放 $released/${residual.size} 个残留屏")
                                refreshShellState()
                            }
                        }
                    },
                ),
            onCancel = {
                // 返回键/点外部关闭 = 暂不：保留英雄卡的「清理残留屏」入口
                updateResidualChip()
            },
        )
    }

    /** 英雄卡状态旁的「清理残留屏」按钮显隐（有待清理残留时出现）。 */
    private fun updateResidualChip() {
        btnResidualCleanup.visibility =
            if (pendingResidualDisplays != null) View.VISIBLE else View.GONE
    }

    /** 释放指定虚拟屏（CarInputClient 懒绑定 + 3 秒短等）。后台线程调用，返回成功数。 */
    private fun releaseDisplays(ids: List<Int>): Int {
        if (ids.isEmpty()) return 0
        var svc = CarInputClient.service
        if (svc == null) {
            CarInputClient
                .ensure(this)
            val deadline = SystemClock.uptimeMillis() + 3_000L
            while (svc == null && SystemClock.uptimeMillis() < deadline) {
                Thread.sleep(150)
                svc = CarInputClient.service
            }
        }
        val bound = svc ?: return 0
        ids.forEach { runCatching { bound.releaseDisplay(it) } }
        // 未直接释放的屏极可能由旧版本 UserService 进程持有（releaseDisplay 只查本进程
        // map，跨进程无法释放——重装 APK 后 Shizuku 不回收旧进程的已知问题）。
        // 回收旧进程让其随进程销毁释放，再以实际扫描结果复核（进程回收是异步的）。
        CarInputClient.reapStaleUserServices()
        val deadline = SystemClock.uptimeMillis() + 2_000L
        while (true) {
            val alive = parseCarPlayDisplays(sh("dumpsys display")).map { it.first }.toSet()
            val gone = ids.count { it !in alive }
            if (gone >= ids.size || SystemClock.uptimeMillis() >= deadline) return gone
            Thread.sleep(200)
        }
    }

    /** 一键把 shell 全局状态复位为系统默认值（含残留虚拟屏释放，保留当前会话屏）。 */
    private fun resetShellState() {
        shellStateText.text = "复位中…"
        Bg.run("shell-reset") {
            if (ShizukuGate
                    .state(this) !=
                ShizukuGate.State.READY
            ) {
                runOnUiThread { shellStateText.text = "Shizuku 未就绪——shell 复位需要 Shizuku" }
                return@run
            }

            fun sh(cmd: String) =
                Shell
                    .exec(cmd, 5_000L)
            val steps =
                listOf(
                    "letterbox 宽高比" to "cmd window reset-letterbox-style aspectRatio",
                    "overlay 叠加屏" to "settings delete global overlay_display_devices",
                    "force_resizable" to "settings delete global force_resizable_activities",
                    "wm size" to "wm size reset",
                    "wm density" to "wm density reset",
                )
            val results =
                steps.map { (name, cmd) ->
                    val r = sh(cmd)
                    if (r.ok) "✓ $name" else "✗ $name（${r.output.take(40)}）"
                }
            // 残留虚拟屏释放：保留当前会话的各屏，其余 CarPlay* 屏逐一释放
            val ids =
                parseCarPlayDisplays(sh("dumpsys display").output)
                    .map { it.first }
                    .filter { it !in currentSessionDisplayIds() }
                    .toList()
            val released = releaseDisplays(ids)
            val summary = results.joinToString("；") + "；残留屏释放 $released/${ids.size}"
            log("SHELL-RESET: $summary")
            runOnUiThread {
                shellStateText.text = getString(R.string.reset_screen_result, results.joinToString("\n"), released, ids.size)
                refreshShellState()
            }
        }
    }

    /** 悬浮窗权限请求：先弹说明弹窗，用户确认后再跳系统设置。 */
    private fun promptOverlayPermission(reason: String) {
        if (android.provider.Settings.canDrawOverlays(this)) return
        DarkMessageDialog.show(
            activity = this,
            title = "需要「显示在其他应用上层」权限",
            message =
                "$reason\n\n" +
                    "用途：连接期间用黑色暗幕降低手机显示亮度。" +
                    "手机仍保持解锁，不读取其他应用内容；点击手机屏幕立即恢复。",
            actions =
                listOf(
                    DarkMessageDialog.Action("暂不") {
                        log("DIMMER: 用户暂未授权悬浮窗（暗幕暂不可用）")
                    },
                    DarkMessageDialog.Action("去授权", DarkMessageDialog.Emphasis.PRIMARY) {
                        try {
                            startActivity(
                                android.content.Intent(
                                    android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    android.net.Uri.parse("package:$packageName"),
                                ),
                            )
                        } catch (_: Exception) {
                            log("DIMMER: 无法打开授权页，请手动前往 设置>应用>特殊权限>显示在其他应用上层")
                        }
                    },
                ),
        )
    }

    override fun onResume() {
        super.onResume()
        CarWifiAutoConnect.attach(this, acceptCarWifi)
        updateCarWifiHint()
        mainHandler.post(heroTick)
        // 旋转/重建后尚未接受：用原截止时刻续弹（不重新等 10 秒）
        if (needsDisclaimerAtLaunch(
                DisclaimerPrefs.acceptedVersion(this),
                DisclaimerPrefs.CURRENT_VERSION,
            ) &&
            activeDisclaimer?.isShowing != true
        ) {
            showDisclaimer(requireAcceptance = true)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        localLyricsImport.save(outState)
        outState.putString("homeTab", homeTab.name)
        outState.putBoolean("checklistExpanded", findViewById<View>(R.id.readyBody).visibility == View.VISIBLE)
        automaticVisit?.let { outState.putLong("targetWifiVisit", it) }
        outState.putBoolean("autoStartedAudioService", autoStartedAudioService)
        outState.putString("soundGrantStep", audioGrantStep?.name)
        outState.putLong("soundGrantDeadline", grantDeadline)
        outState.putLong(KEY_DISCLAIMER_DEADLINE, disclaimerDeadlineAt)
    }

    /**
     * 旋转（已声明 configChanges，Activity 不重建）：视图与所有内存状态原样保留。
     * 需要处理两件事：
     * 1. **内容区切成双栏**——横屏屏高只有 ~300dp，英雄卡单独就占满整屏，
     *    其余内容全被挤到屏幕外（用户实测「要滑动才能看到」）；
     * 2. **重算弹窗窗口**——它们按旧方向的屏宽算过（92%），不重算会只占中间一半。
     */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (isFinishing || isDestroyed) return
        applyContentLayout(landscape = newConfig.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE)
        PanelWindow.resizeShowing(this)
        // 目标车机弹窗不走 DarkMessageDialog，单独重算
        targetPicker?.window?.let {
            val width = (resources.displayMetrics.widthPixels * PanelWindow.WIDTH_FRACTION).toInt()
            it.setLayout(width, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
        }
    }

    private fun vehicleLocationSummary(): String = SessionController.currentClient?.vehicleLocationSummary()
        ?: io.github.shaonialife.cardeck.iap2.VehicleLocationObservation.DISCONNECTED

    private fun updateVehicleLocation() {
        val status = findViewById<TextView>(R.id.vehicleLocationStatus)
        val summary = vehicleLocationSummary()
        if (status.text != summary) status.text = summary
    }

    private fun selectHomeTab(tab: HomeTab) {
        if (tab != homeTab) {
            currentFocus?.let { focused ->
                if (focused is android.widget.EditText) {
                    getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                        .hideSoftInputFromWindow(focused.windowToken, 0)
                    focused.clearFocus()
                }
            }
        }
        homeTab = tab
        if (tab == HomeTab.DIAGNOSTICS) updateVehicleLocation()
        HomeTab.entries.forEach { item ->
            val selected = item == tab
            findViewById<View>(item.buttonId).isSelected = selected
            findViewById<View>(item.pageId).visibility = if (selected) View.VISIBLE else View.GONE
        }
        returnToConnection.isEnabled = tab != HomeTab.CONNECT
        findViewById<android.widget.ScrollView>(R.id.mainScroll).scrollTo(0, 0)
    }

    private fun setupConnectionChecklist(initiallyExpanded: Boolean) {
        val header = findViewById<View>(R.id.readyHeader)
        val body = findViewById<View>(R.id.readyBody)
        val arrow = findViewById<ImageView>(R.id.readyChevron)
        fun expand(show: Boolean) {
            body.visibility = if (show) View.VISIBLE else View.GONE
            arrow.rotation = if (show) 180f else 0f
            androidx.core.view.ViewCompat.setStateDescription(header, if (show) "已展开" else "已收起")
        }
        expand(initiallyExpanded)
        header.setOnClickListener { expand(body.visibility != View.VISIBLE) }
        shizukuChip.setOnClickListener { findViewById<View>(R.id.rowShizuku).performClick() }
    }

    /** Both sides of the connection spread stay in the scroll area on short landscape windows. */
    private fun applyContentLayout(landscape: Boolean) {
        val config = resources.configuration
        val split = landscape && config.screenWidthDp >= 620 && config.fontScale < 1.5f
        val density = resources.displayMetrics.density
        val row = findViewById<LinearLayout>(R.id.contentRow)
        row.orientation = if (split) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        for ((id, weight) in listOf(R.id.heroCard to 1.1f, R.id.detailColumn to 1f)) {
            val view = findViewById<View>(id)
            view.layoutParams = (view.layoutParams as LinearLayout.LayoutParams).apply {
                this.weight = if (split) weight else 0f
                width = if (split) 0 else android.view.ViewGroup.LayoutParams.MATCH_PARENT
            }
        }
        val scene = findViewById<View>(R.id.vehicleScene)
        val sceneHeightDp = if (landscape) 98 else (config.screenWidthDp / 2.5f).toInt().coerceIn(130, 205)
        scene.layoutParams = scene.layoutParams.apply { height = (sceneHeightDp * density).toInt() }
    }

    override fun onPause() {
        CarWifiAutoConnect.detach(acceptCarWifi)
        super.onPause()
        mainHandler.removeCallbacks(heroTick)
    }

    override fun onDestroy() {
        cancelGuidedBond()
        super.onDestroy()
        mainHandler.removeCallbacks(awaitProjection)
        wifiJoinDialog?.cancel()
        wifiJoinDialog = null
        wifiJoinDialogCurrent = null
        inputPreparation?.set(true)
        inputPreparation = null
        inputPreparationDialog?.dismiss()
        inputPreparationDialog = null
        // 强制声明不得随 Activity 销毁残留窗口（旋转时 Activity 重建，onResume 会续弹）
        runCatching { activeDisclaimer?.dismiss() }
        activeDisclaimer = null
        shizukuPermissionListener?.let {
            runCatching { rikka.shizuku.Shizuku.removeRequestPermissionResultListener(it) }
        }
        shizukuPermissionListener = null
        pendingShizukuThenConnect = false
        // 蓝牙扫描/配对监听随界面销毁收尾：Activity 退出后不再需要（也避免广播泄漏）
        runCatching { stopTargetScan() }
        targetPicker = null
        // 只解绑"挂屏"，不动会话——连接由前台服务保活、对象归 SessionController 持有；
        // 显式断开请用「断开连接」按钮（任意实例都能断到真管线）。
        if (SessionController.logListener === logListener) SessionController.logListener = null
        if (SessionController.uiHintSink === uiHintSinkRef) SessionController.uiHintSink = null
        SessionController.dialogSink = null
        if (SessionController.ssidSink === ssidSink) SessionController.ssidSink = null
    }
}
