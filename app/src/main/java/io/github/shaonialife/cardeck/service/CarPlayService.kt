package io.github.shaonialife.cardeck.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjection
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import io.github.shaonialife.cardeck.MainActivity
import io.github.shaonialife.cardeck.SessionController
import io.github.shaonialife.cardeck.audio.CompatAudioMode
import io.github.shaonialife.cardeck.audio.Id6AudioTrial
import io.github.shaonialife.cardeck.util.Bg
import io.github.shaonialife.cardeck.util.DebugFileLog
import java.util.concurrent.atomic.AtomicReference

/**
 * 前台保活服务：连接建立期间以 connectedDevice 类型常驻，
 * 防止 app 退到后台后被系统/MagicOS 省电策略杀死导致断连。
 * 连接逻辑仍运行在 MainActivity 派生的线程里——本服务负责保住进程。
 */
class CarPlayService : Service() {
    private var wakeLock: android.os.PowerManager.WakeLock? = null
    private var wifiLock: android.net.wifi.WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    /**
     * 息屏保活：CPU 唤醒锁维持编码/协议线程与 TCP 存活探测的响应；
     * WiFi 低延迟锁阻止无线进入激进省电（否则接收端 20s 内判死拆链）。
     */
    private fun acquireLocks() {
        if (wakeLock?.isHeld == true && wifiLock?.isHeld == true) return
        val power = getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
        wakeLock =
            power.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "CarPlaySender:session").apply {
                setReferenceCounted(false)
                acquire()
            }
        val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager
        wifiLock =
            wifi
                .createWifiLock(
                    android.net.wifi.WifiManager.WIFI_MODE_FULL_LOW_LATENCY,
                    "CarPlaySender:wifi",
                ).apply {
                    setReferenceCounted(false)
                    acquire()
                }
    }

    private fun releaseLocks() {
        runCatching { wakeLock?.release() }
        wakeLock = null
        runCatching { wifiLock?.release() }
        wifiLock = null
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        // 必须显式指定类型为 connectedDevice：
        // 2 参 startForeground 会拾取 manifest 声明的全部类型（含 mediaProjection），
        // 而 Android 14 启动 mediaProjection 类型要求 AppOps PROJECT_MEDIA（用户当次授权才有效）——
        // 重启/授权过期后直接 SecurityException 崩溃（2026-10-09 实测踩坑）。
        androidx.core.app.ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            buildNotification(),
            android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
        )
        acquireLocks()
        // 授权结果在（用户刚确认投屏）时：升级前台类型再创建投影（try/catch 兜底不崩）
        val result = pendingProjectionResult
        if (intent?.action == ID6_AUDIO_CONSENT) {
            val trial = pendingId6Audio.get()
            if (trial != null && trial.id == intent.getStringExtra("requestId") &&
                SessionController.availableId6AudioTrial() === trial.session
            ) {
                consumeId6AudioGrant(trial)
            } else {
                if (trial?.id == intent.getStringExtra("requestId")) pendingId6Audio.compareAndSet(trial, null)
                if (mediaProjection != null) upgradeToProjection()
                if (!SessionController.isSessionRunning() && !SessionController.sessionStarting.get()) {
                    stopSelfResult(startId)
                    return START_NOT_STICKY
                }
            }
        } else if (result != null) {
            pendingProjectionResult = null
            upgradeToProjection()
            takeProjection(result.first, result.second)
        } else if (mediaProjection != null) {
            upgradeToProjection()
        }
        return START_STICKY
    }

    private fun consumeId6AudioGrant(grant: Id6AudioGrant) {
        if (!upgradeToProjection()) {
            pendingId6Audio.compareAndSet(grant, null)
            SessionController.uiHintSink?.invoke("声音服务未就绪，可重新选择格式试播")
            return
        }
        val projection = takeProjection(grant.code, grant.data)
        if (projection == null) {
            pendingId6Audio.compareAndSet(grant, null)
            SessionController.uiHintSink?.invoke("声音授权未就绪，可重新选择格式试播")
            return
        }
        val app = applicationContext
        Bg.run("id6-sound-trial") {
            try {
                if (!SessionController.startId6AudioTrial(app, grant.session, projection, grant.mode)) {
                    runCatching { projection.stop() }
                }
            } finally {
                pendingId6Audio.compareAndSet(grant, null)
            }
        }
    }

    private fun takeProjection(code: Int, data: Intent): MediaProjection? =
        try {
            val manager =
                getSystemService(Context.MEDIA_PROJECTION_SERVICE) as android.media.projection.MediaProjectionManager
            val projection = manager.getMediaProjection(code, data)
            // Android 14+：createVirtualDisplay 前必须注册回调（资源管理强制）
            projection?.registerCallback(
                object : android.media.projection.MediaProjection.Callback() {
                    override fun onStop() {
                        // 旧授权的迟到回调不能撤掉新授权；各 AudioSender 自行停止所属采音。
                        if (mediaProjection === projection) mediaProjection = null
                        // 关键诊断：授权丢失会导致音频/镜像不可用（此前只写 logcat，HKS 加密看不到）
                        fileLog("SVC: MediaProjection 被系统停止（onStop）——音频/镜像需重新授权")
                    }
                },
                android.os.Handler(android.os.Looper.getMainLooper()),
            )
            mediaProjection = projection
            if (projection != null) {
                fileLog("SVC: MediaProjection 就绪（投影创建成功）")
            } else {
                fileLog("SVC: getMediaProjection 返回 null（授权结果已失效？）")
            }
            projection
        } catch (error: Exception) {
            fileLog("SVC: getMediaProjection 失败 - ${error.message ?: error.javaClass.simpleName}")
            null
        }

    private fun upgradeToProjection(): Boolean =
        try {
            androidx.core.app.ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                buildNotification(),
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
            )
            true
        } catch (error: Exception) {
            fileLog("SVC: 升级 mediaProjection FGS 类型失败 - ${error.message}")
            false
        }

    override fun onDestroy() {
        SessionController.stopVpnCoexistence()
        releaseLocks()
        // Explicitly retire the current grant on all supported Android versions.
        val projection = mediaProjection
        mediaProjection = null
        projection?.let { runCatching { it.stop() } }
        fileLog("SVC: 保活服务停止，本次声音共享授权已结束")
        super.onDestroy()
    }

    /** 投影生命周期等关键事件：logcat + 文件双写（HKS 环境下文件是唯一可读通道）。 */
    private fun fileLog(message: String) {
        android.util.Log.i("CarPlayService", message)
        DebugFileLog
            .append(this, message)
    }

    companion object {
        private const val CHANNEL_ID = "carplay_connection"
        private const val NOTIFICATION_ID = 1
        private const val ID6_AUDIO_CONSENT = "id6_audio_consent"
        private data class Id6AudioGrant(
            val session: Id6AudioTrial,
            val mode: CompatAudioMode,
            val code: Int,
            val data: Intent,
            val id: String = java.util.UUID.randomUUID().toString(),
        )
        private val pendingId6Audio = AtomicReference<Id6AudioGrant?>()

        internal fun isPreparingTrial(trial: Id6AudioTrial): Boolean = pendingId6Audio.get()?.session === trial

        internal fun startId6AudioTrial(context: Context, trial: Id6AudioTrial, mode: CompatAudioMode, code: Int, data: Intent) {
            val grant = Id6AudioGrant(trial, mode, code, data)
            val previous = pendingId6Audio.get()
            if (previous?.session === trial || !pendingId6Audio.compareAndSet(previous, grant)) return
            try {
                context.startForegroundService(
                    Intent(context, CarPlayService::class.java).setAction(ID6_AUDIO_CONSENT).putExtra("requestId", grant.id),
                )
            } catch (error: RuntimeException) {
                pendingId6Audio.compareAndSet(grant, null)
                throw error
            }
        }

        /** 镜像模式：授权后由 MainActivity 写入；服务重声明 FGS 类型后方可创建虚拟屏。 */
        @Volatile
        var mediaProjection: android.media.projection.MediaProjection? = null

        /** 授权结果暂存：由服务在前台类型升级后调用 getMediaProjection（Android 14+ 顺序要求）。 */
        @Volatile
        var pendingProjectionResult: Pair<Int, Intent>? = null

        fun start(context: Context) {
            context.startForegroundService(Intent(context, CarPlayService::class.java))
        }

        fun stop(context: Context) {
            pendingId6Audio.set(null)
            context.stopService(Intent(context, CarPlayService::class.java))
        }
    }

    private fun buildNotification(): Notification {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "BmwDeck 连接",
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = "保持与车机的连接"
                    setShowBadge(false)
                },
            )
        }
        // 点击通知 → 打开 App 主界面（此前缺 setContentIntent，点击无反应）
        val contentIntent =
            android.app.PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                },
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE,
            )
        return NotificationCompat
            .Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("BmwDeck 运行中")
            .setContentText("正在保持与车机的连接，点开应用可查看日志")
            .setContentIntent(contentIntent)
            .setAutoCancel(false)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }
}
