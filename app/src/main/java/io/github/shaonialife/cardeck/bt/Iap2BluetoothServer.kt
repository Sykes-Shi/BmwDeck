package io.github.shaonialife.cardeck.bt

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import io.github.shaonialife.cardeck.iap2.Iap2SenderSession
import io.github.shaonialife.cardeck.transport.Iap2LinkChannel
import io.github.shaonialife.cardeck.transport.StreamDuplexStream
import java.io.IOException
import java.util.UUID

/**
 * 手机侧（iPhone 角色）的 iAP2 蓝牙 RFCOMM 监听。
 *
 * 真实无线 CarPlay 里 iPhone 配对后监听这个 SDP 服务等待车机回连；
 * 测试台上 DiPlay/xcertplay 会扫描已配对的 PHONE_SMART 设备并主动连入。
 *
 * 连入后：链路协商（marker/同步/ACK）→ 完整发送端 bring-up（Phase 1），
 * 成功时回调 [onEndpoint] 交出热点 SSID/密码与 AirPlay 端点。
 */
class Iap2BluetoothServer(
    private val context: Context,
    private val log: (String) -> Unit,
    private val onEndpoint: (Iap2SenderSession.CarPlayEndpoint) -> Unit = {},
    /** 0x5703 一到即触发（绑 WiFi + 广播 _carplay-ctrl），真车 0x4301 的前置条件。 */
    private val onWifiCredentials: (Iap2SenderSession.WifiConfiguration) -> Unit = {},
    /** Phase 1 之后车机补发 0x4301（CarPlay 窗口晚开）时交给主控热更新端点。 */
    private val onEndpointUpdate: (Iap2SenderSession.CarPlayEndpoint) -> Unit = {},
    /** 目标车机（动态读取：拒绝非目标设备的连入；null=来者不拒）。 */
    private val targetProvider: () -> TargetDevicePrefs.Target? = { null },
) {
    companion object {
        /**
         * iPhone 的 iAP2 服务 UUID（Oligo Security 公布；与 xcertplay
         * CarPlayController.IAP2_IPHONE_UUID 一致）。配件端是 …decacaff。
         */
        val IPHONE_IAP2_UUID: UUID = UUID.fromString("00000000-deca-fade-deca-deafdecacafe")
        private const val SDP_NAME = "iAP2"
        private const val SESSION_TIMEOUT_MILLIS = 60_000L
    }

    private val listeners = BluetoothListenerOwner<BluetoothServerSocket>()
    private val channelLock = Any()

    @Volatile
    private var activeChannel: Iap2LinkChannel? = null
    internal val hasControlChannel: Boolean get() = activeChannel != null
    internal val phoneIdentityHint get() = activeChannel?.takeIf { it.isAlive }?.phoneIdentityHint

    val isRunning: Boolean get() = listeners.isRunning

    fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED

    @Synchronized
    internal fun start(
        diagnostics: K90ProMaxG01Id7Diagnostics? = null,
        selectedRun: SelectedBluetoothRun? = null,
    ): Boolean {
        return startListening(diagnostics, selectedRun).also { diagnostics?.listenerResult(it) }
    }

    private fun startListening(diagnostics: K90ProMaxG01Id7Diagnostics?, selectedRun: SelectedBluetoothRun?): Boolean {
        if (listeners.isActive) return true
        if (!hasPermission()) {
            log("BT: 缺少 BLUETOOTH_CONNECT 权限")
            return false
        }
        val adapter =
            try {
                context.getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter
            } catch (_: Exception) {
                null
            }
        if (adapter == null || !adapter.isEnabled) {
            log("BT: 蓝牙不可用或未开启")
            return false
        }
        // Freeze both the selected peer and the opt-in for this start. Later setting changes
        // apply to the next start; a target change still invalidates any pending recovery.
        val targetAddress = targetProvider()?.address
        if (selectedRun != null && !selectedRun.matches(targetAddress)) return false
        val recoveryEnabled = selectedRun != null || XiaomiBluetoothProfileCompat.enabled(context, targetAddress)
        val openListener = { adapter.listenUsingRfcommWithServiceRecord(SDP_NAME, IPHONE_IAP2_UUID) }
        return try {
            val run = listeners.start(targetAddress, recoveryEnabled, openListener) ?: return false
            log("BT: 监听 $SDP_NAME，等待接收端回连… run=${run.id} recoverOnce=$recoveryEnabled")
            Thread({ acceptLoop(run, openListener, diagnostics, selectedRun) }, "iap2-bt-accept").apply {
                isDaemon = true
                start()
            }
            true
        } catch (error: IOException) {
            log("BT: 监听失败 phase=listen ${error.javaClass.simpleName} - ${error.message}")
            false
        }
    }

    @SuppressLint("MissingPermission")
    private fun acceptLoop(
        run: BluetoothListenerOwner.Run<BluetoothServerSocket>,
        openListener: () -> BluetoothServerSocket,
        diagnostics: K90ProMaxG01Id7Diagnostics?,
        selectedRun: SelectedBluetoothRun?,
    ) {
        try {
            while (listeners.isCurrent(run)) {
                val socket: BluetoothSocket =
                    try {
                        listeners.socket(run)?.accept() ?: break
                    } catch (error: IOException) {
                        if (!listeners.isCurrent(run)) break
                        log("BT: accept 失败 run=${run.id} phase=accept ${error.javaClass.simpleName} - ${error.message}")
                        val recovered = try {
                            listeners.recover(run, {
                                targetProvider()?.address?.takeIf { selectedRun == null || selectedRun.matches(it) }
                            }, openListener)
                        } catch (reopenError: IOException) {
                            log("BT: 监听恢复失败 run=${run.id} phase=listen ${reopenError.javaClass.simpleName} - ${reopenError.message}")
                            break
                        }
                        log("BT: 监听恢复 run=${run.id} result=$recovered limit=1")
                        if (recovered == BluetoothListenerOwner.Recovery.REOPENED) continue
                        break
                    }
                if (!listeners.isCurrent(run)) {
                    runCatching { socket.close() }
                    break
                }
                val peerName =
                    try {
                        socket.remoteDevice?.name
                    } catch (_: SecurityException) {
                        null
                    } ?: "unknown"
                // 指定了目标车机时拒绝其它设备的连入（用户配对了多台车机：非目标车机
                // 的控制器也会周期回连，放行会抢占/误建会话）。地址比对，大小写不敏感。
                val target = targetProvider()
                val peerAddress =
                    try {
                        socket.remoteDevice?.address
                    } catch (_: SecurityException) {
                        null
                    }
                if (target != null && !TargetDevicePrefs.matches(target, peerAddress)) {
                    log(
                        "BT: 忽略非目标设备连入 name=$peerName addr=${peerAddress ?: "?"}" +
                            "（当前目标：「${target.name}」）",
                    )
                    runCatching { socket.close() }
                    continue
                }
                // Claim synchronously: a completed outbound connect must not publish an overlapping handshake.
                if (selectedRun != null && !selectedRun.claim(peerAddress, socket)) {
                    runCatching { socket.close() }
                    continue
                }
                diagnostics?.inboundAccepted(target?.address, peerAddress)
                log("BT: 接收端已连入 name=$peerName，开始 iAP2 发送端会话")
                Thread({
                    try {
                        if (listeners.isCurrent(run)) runSession(socket, run, selectedRun)
                    } catch (error: IOException) {
                        if (listeners.isCurrent(run)) log("SESSION 失败: ${error.message}")
                    } finally {
                        selectedRun?.release(socket)
                        runCatching { socket.close() }
                    }
                }, "iap2-bt-session").apply {
                    isDaemon = true
                    start()
                }
            }
        } finally {
            listeners.finish(run)
        }
    }

    private fun runSession(
        socket: BluetoothSocket,
        run: BluetoothListenerOwner.Run<BluetoothServerSocket>,
        selectedRun: SelectedBluetoothRun?,
    ) {
        val stream =
            StreamDuplexStream(socket.inputStream, socket.outputStream) {
                runCatching { socket.close() }
            }
        val channel = Iap2LinkChannel(stream, name = "iap2-bt") { line -> log(line) }
        try {
            synchronized(channelLock) {
                if (!listeners.isCurrent(run) || (selectedRun != null && !selectedRun.owns(socket))) return
                activeChannel = channel
                BtSessionGate.inboundActive = true
            }
            val peerAddress = runCatching { socket.remoteDevice.address }.getOrNull()
            channel.runSenderSession(context, SESSION_TIMEOUT_MILLIS, log, onEndpoint, onWifiCredentials, onEndpointUpdate, peerAddress) {
                selectedRun == null || (selectedRun.owns(socket) && activeChannel === channel)
            }
        } finally {
            synchronized(channelLock) {
                if (activeChannel === channel) {
                    activeChannel = null
                    BtSessionGate.inboundActive = false
                }
            }
            channel.close()
            log("SESSION 结束（BT 监听运行中=$isRunning）")
        }
    }

    /** 主动结束当前 BT 控制会话（不影响监听）。用于 AirPlay 配对前复现控制通道退役状态。 */
    fun detachCurrentSession() {
        val detached = synchronized(channelLock) {
            activeChannel.also {
                activeChannel = null
                BtSessionGate.inboundActive = false
            }
        }
        detached?.let { channel ->
            channel.close()
            log("BT: 已主动断开当前控制会话（模拟 tunnel handoff 后的退役）")
        }
    }

    fun stop() {
        listeners.stop()
        log("BT: 监听已停止")
    }
}
