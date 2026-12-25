package io.github.shaonialife.cardeck.bt

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import io.github.shaonialife.cardeck.iap2.Iap2SenderSession
import io.github.shaonialife.cardeck.transport.Iap2LinkChannel
import io.github.shaonialife.cardeck.transport.StreamDuplexStream
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/**
 * 手机侧（iPhone 角色）**主动连接车机**的无线 iAP2 RFCOMM 客户端 —— 真车阶段新增。
 *
 * 真无线 CarPlay 建链方向（对照 carplay-wifi-extractor client 模式，已在真车验证）：
 * 手机与车机完成系统级蓝牙配对后，由**手机主动连入**车机 SDP 广播的配件端服务
 * （UUID 00000000-deca-fade-deca-deafdecacaff，奥迪 MIB3 SDP 实测存在）；
 * 车机从不主动回连手机（测试台 DiPlay 会回连，那是接收端的测试行为）。
 *
 * 连上后复用与测试台完全相同的发送端 bring-up（[Iap2SenderSession]），
 * 成功时回调 [onEndpoint] 交出热点凭据与 AirPlay 端点。
 */
class Iap2BluetoothClient(
    private val context: Context,
    private val log: (String) -> Unit,
    private val onEndpoint: (Iap2SenderSession.CarPlayEndpoint) -> Unit = {},
    /** 0x5703 一到即触发（绑 WiFi + 广播 _carplay-ctrl），真车 0x4301 的前置条件。 */
    private val onWifiCredentials: (Iap2SenderSession.WifiConfiguration) -> Unit = {},
    /** Phase 1 之后车机补发 0x4301（CarPlay 窗口晚开）时交给主控热更新端点。 */
    private val onEndpointUpdate: (Iap2SenderSession.CarPlayEndpoint) -> Unit = {},
    /** 目标车机（动态读取：选择后无需重启链路，下一轮尝试即生效）。 */
    private val targetProvider: () -> TargetDevicePrefs.Target? = { null },
) {
    companion object {
        /**
         * 配件端（车机）无线 iAP2 服务 UUID。
         * 手机端 UUID 是 …cafe（xcertplay IAP2_IPHONE_UUID），配件端是 …caff。
         */
        val ACCESSORY_IAP2_UUID: UUID = UUID.fromString("00000000-deca-fade-deca-deafdecacaff")

        private const val ID6_CALLBACK_WINDOW_MILLIS = 30_000L
        private const val ID6_FIRST_INPUT_TIMEOUT_MILLIS = 12_000L
        private const val SESSION_TIMEOUT_MILLIS = 90_000L
        private const val RETRY_DELAY_MILLIS = 3_000L
        private const val FAILURE_LOG_THROTTLE_MILLIS = 15_000L

        /** 「蓝牙已连接→已断开」日志节流（车机可能反复自动重连，避免刷屏）。 */
        private const val PROFILE_LOG_THROTTLE_MILLIS = 15_000L

        /** SDP 服务探测等待窗（fetchUuidsWithSdp → ACTION_UUID 广播）。 */
        private const val SDP_PROBE_TIMEOUT_MILLIS = 2_500L
    }

    private var thread: Thread? = null
    private val socketLock = Any()
    private val currentSocket = AtomicReference<BluetoothSocket?>(null)

    /**
     * 客户端线程世代号：start()/stop() 都会递增。卡在阻塞 connect() 里的线程被
     * stop() 解除阻塞后（关闭 connecting socket），会因世代不符直接退出——
     * 防止「stop 后线程残活、用户再次启动时新旧两代并发连车机」
     * （2026-10-11 实测：多个僵尸线程并发 RFCOMM 会让车机频繁拆链）。
     */
    private val generation =
        java.util.concurrent.atomic
            .AtomicLong(0)

    @Volatile
    private var activeChannel: Iap2LinkChannel? = null
    internal val hasControlChannel: Boolean get() = activeChannel != null
    internal val phoneIdentityHint get() = activeChannel?.takeIf { it.isAlive }?.phoneIdentityHint

    @Volatile
    private var running = false

    /** 目标设备不在已配对列表的提示节流（避免每 3 秒刷屏）。 */
    private var lastTargetMissingLogAt = 0L

    @SuppressLint("MissingPermission")
    private fun hasCachedIap2Service(device: BluetoothDevice): Boolean =
        runCatching { advertisesAccessoryIap2(device.uuids) { it.uuid } }.getOrDefault(false)

    /**
     * 缓存缺失时主动刷新 SDP。广播只用来唤醒等待，结果以系统记录的实际 UUID 为准。
     */
    @SuppressLint("MissingPermission")
    private fun refreshIap2Service(device: BluetoothDevice): Boolean {
        val latch = java.util.concurrent.CountDownLatch(1)
        val receiver =
            object : android.content.BroadcastReceiver() {
                override fun onReceive(
                    receiverContext: Context,
                    intent: android.content.Intent,
                ) {
                    @Suppress("DEPRECATION")
                    val hit = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                    if (hit?.address == device.address) latch.countDown()
                }
            }
        val started =
            runCatching {
                ContextCompat.registerReceiver(
                    context,
                    receiver,
                    android.content.IntentFilter(BluetoothDevice.ACTION_UUID),
                    ContextCompat.RECEIVER_EXPORTED,
                )
                device.fetchUuidsWithSdp()
            }.getOrDefault(false)
        if (started) {
            try {
                latch.await(SDP_PROBE_TIMEOUT_MILLIS, java.util.concurrent.TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        runCatching { context.unregisterReceiver(receiver) }
        return hasCachedIap2Service(device)
    }

    /** 「蓝牙已连接→已断开」日志节流时间戳。 */
    private var lastProfileLogAt = 0L

    val isRunning: Boolean get() = running

    fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED

    @Synchronized
    internal fun start(
        id6TargetAddress: String? = null,
        waitForCallback: Boolean = false,
        inboundWaitMillis: Long = 0L,
        diagnostics: K90ProMaxG01Id7Diagnostics? = null,
        selectedRun: SelectedBluetoothRun? = null,
    ): Boolean {
        if (running) return true
        if (!hasPermission()) {
            log("BT-C: 缺少 BLUETOOTH_CONNECT 权限")
            return false
        }
        val adapter =
            try {
                context.getSystemService(BluetoothManager::class.java)?.adapter
            } catch (_: Exception) {
                null
            }
        if (adapter == null || !adapter.isEnabled) {
            log("BT-C: 蓝牙不可用或未开启")
            return false
        }
        running = true
        val myGeneration = generation.incrementAndGet()
        val target = targetProvider()
        log(
            "BT-C: 启动——将主动连入车机的无线 iAP2 服务（…caff）" +
                if (target != null) {
                    "，目标：「${target.name}」${target.address}（只连该设备）"
                } else {
                    "（未指定目标：依次尝试全部候选设备，可在「连接准备」中指定）"
                },
        )
        val id6Target = target?.takeIf { TargetDevicePrefs.matches(it, id6TargetAddress) }
        val iqooTarget = target?.takeIf { IqooId7BluetoothCompat.enabled(context, it) }
        val preservedTarget = id6Target ?: iqooTarget ?: target?.takeIf {
            XiaomiBluetoothProfileCompat.enabled(context, it.address)
        }
        val callbackWaitMillis = when {
            selectedRun != null -> selectedRun.callbackWaitMillis(waitForCallback)
            id6Target != null && waitForCallback -> ID6_CALLBACK_WINDOW_MILLIS
            iqooTarget != null -> inboundWaitMillis
            else -> 0L
        }
        if (callbackWaitMillis > 0L) {
            log("BT-C: 先等车机回连 ${callbackWaitMillis / 1_000} 秒，期间暂停主动探测和连接")
        }
        Thread({
            if (callbackWaitMillis > 0L) {
                try {
                    Thread.sleep(callbackWaitMillis)
                } catch (_: InterruptedException) {
                    return@Thread
                }
            }
            if (!running || generation.get() != myGeneration) return@Thread
            connectLoop(myGeneration, preservedTarget, id6Target, diagnostics, selectedRun)
        }, "iap2-bt-client").apply {
            isDaemon = true
            thread = this
            start()
        }
        return true
    }

    @SuppressLint("MissingPermission")
    private fun connectLoop(
        myGeneration: Long,
        preservedTarget: TargetDevicePrefs.Target?,
        id6Target: TargetDevicePrefs.Target?,
        diagnostics: K90ProMaxG01Id7Diagnostics?,
        selectedRun: SelectedBluetoothRun?,
    ) {
        val adapter =
            try {
                context.getSystemService(BluetoothManager::class.java)?.adapter
            } catch (_: Exception) {
                null
            } ?: return
        var lastFailureLogAt = 0L
        var lastDiagnosticAt: Long? = null
        var diagnosticAttempt = 0
        var announcedFallback = false
        val autoCandidates = AutoBluetoothCandidates()
        val skipped = mutableSetOf<String>()
        while (running && generation.get() == myGeneration) {
            // 静默降噪（2026-10-10 用户实测后启用）——会话期间完全静默，不产生任何连接尝试/日志：
            //  - inboundActive：接收端正在连我们（两条 RFCOMM 会互相踩；Audi 实测双会话混乱）
            //  - sessionActive：CarPlay 会话已建立（已拿到端点）——与其它接收端的连接尝试全部暂停
            //    典型场景：连着 Redmi/DiPlay 时不再无脑探测车机 Audi（消除日志噪音与蓝牙churn）；
            //    会话结束（任一端 BT 会话终结 / 手动断开）时自动恢复。
            if (BtSessionGate.inboundActive || BtSessionGate.sessionActive) {
                sleepQuietly(2_000)
                continue
            }
            if (selectedRun != null && !selectedRun.matches(targetProvider()?.address)) return
            val candidates = candidateDevices(adapter)
            if (candidates.isEmpty()) {
                log("BT-C: 没有已配对的蓝牙设备——请先在系统设置里与车机完成蓝牙配对")
                sleepQuietly(RETRY_DELAY_MILLIS * 3)
                continue
            }
            var connected: BluetoothSocket? = null
            for (device in candidates) {
                if (!running || generation.get() != myGeneration) return
                val name =
                    try {
                        device.name
                    } catch (_: SecurityException) {
                        null
                    } ?: device.address
                if (selectedRun != null && !selectedRun.canDial(device.address)) continue
                val selected = targetProvider()
                if (selected != null && !TargetDevicePrefs.matches(selected, device.address)) continue
                if (selected == null) {
                    val skip = autoCandidates.skipReason(
                        device.address,
                        runCatching { device.bluetoothClass?.deviceClass }.getOrNull(),
                        cached = { hasCachedIap2Service(device) },
                        refresh = { refreshIap2Service(device) },
                    )
                    if (skip != null) {
                        if (skipped.add(device.address)) log("BT-C: 跳过「$name」（${skip.label}，保留音频连接）")
                        continue
                    }
                    // SDP 可以阻塞 2.5 秒。此时另一辆车可能已回连，或用户刚选定了目标。
                    if (!running || generation.get() != myGeneration) return
                    if (BtSessionGate.inboundActive || BtSessionGate.sessionActive || targetProvider() != null) break
                }
                runCatching { adapter.cancelDiscovery() }
                // selected was checked against the actual device above; also require the startup target.
                val keepProfiles = selectedRun != null || (preservedTarget != null && TargetDevicePrefs.matches(preservedTarget, selected?.address))
                var profilesDisconnected = false
                if (keepProfiles) {
                    diagnosticAttempt++
                    if (diagnosticAttempt == 1) log("BT-DIAG: profiles_preserved 保留普通蓝牙通话和媒体连接")
                } else {
                    val dropped = BtProfiles.disconnect(context, device)
                    profilesDisconnected = dropped.isNotEmpty()
                    if (profilesDisconnected) {
                        val now = android.os.SystemClock.uptimeMillis()
                        if (now - lastProfileLogAt > PROFILE_LOG_THROTTLE_MILLIS) {
                            lastProfileLogAt = now
                            val left = BtProfiles.stillConnected(context, device.address)
                            log(
                                "BT-C: $name 处于蓝牙已连接状态（${dropped.joinToString("/")}）——已断开" +
                                    if (left.isEmpty()) "" else "（仍有 ${left.joinToString("/")} 在线）",
                            )
                            log("BT-C: 车机在「蓝牙已连接」状态下不接受 CarPlay——保持仅配对")
                        }
                    }
                }
                if ((id6Target != null || selectedRun != null) && (BtSessionGate.inboundActive || BtSessionGate.sessionActive)) break
                if (selectedRun != null) {
                    if (!selectedRun.canDial(device.address)) break
                    if (!announcedFallback) {
                        announcedFallback = true
                        val tag = if (diagnostics != null) "BT-K90-G01" else "BT-通用"
                        log("$tag: 开始主动连接已选车机，保留通话与媒体蓝牙")
                    }
                }
                val socket = tryConnect(device, myGeneration) { stage, error, elapsedMs ->
                    if (diagnostics != null && running && generation.get() == myGeneration) {
                        diagnostics.outboundFailed(selected?.address, device.address, stage, elapsedMs, profilesDisconnected, error)
                    }
                    val last = lastDiagnosticAt
                    val now = SystemClock.uptimeMillis()
                    if (keepProfiles && running && generation.get() == myGeneration &&
                        (last == null || now - last > FAILURE_LOG_THROTTLE_MILLIS)
                    ) {
                        lastDiagnosticAt = now
                        log(
                            "BT-DIAG: outbound_failed attempt=$diagnosticAttempt stage=$stage elapsedMs=$elapsedMs " +
                                describeRfcommFailure(error),
                        )
                    }
                }
                if (socket != null) {
                    log("BT-C: ✓ 已连入 $name 的无线 iAP2 服务（RFCOMM 建立）")
                    connected = socket
                    break
                } else if (!keepProfiles) {
                    val now = android.os.SystemClock.uptimeMillis()
                    if (now - lastFailureLogAt > FAILURE_LOG_THROTTLE_MILLIS) {
                        lastFailureLogAt = now
                        log("BT-C: 连接 $name 失败（车机未就绪或不在无线配对窗口），3 秒后重试…")
                    }
                }
            }
            val socket = connected
            if (socket == null) {
                sleepQuietly(RETRY_DELAY_MILLIS)
                continue
            }
            if (selectedRun != null && (BtSessionGate.sessionActive || BtSessionGate.inboundActive ||
                    !selectedRun.claim(socket.remoteDevice.address, socket))) {
                currentSocket.compareAndSet(socket, null)
                runCatching { socket.close() }
                sleepQuietly(RETRY_DELAY_MILLIS)
                continue
            }
            val id6Peer = id6Target?.let { TargetDevicePrefs.matches(it, socket.remoteDevice.address) } == true
            val ownsPeer = {
                running && generation.get() == myGeneration && (selectedRun == null || selectedRun.owns(socket)) && (!id6Peer ||
                    (id6Target != null && TargetDevicePrefs.matches(id6Target, targetProvider()?.address) &&
                        !BtSessionGate.inboundActive && !BtSessionGate.sessionActive))
            }
            try {
                if (ownsPeer()) {
                    diagnostics?.outboundConnected(targetProvider()?.address, socket.remoteDevice.address)
                    runSession(socket, myGeneration, ownsPeer, id6Peer, selectedRun)
                } else {
                    currentSocket.compareAndSet(socket, null)
                    runCatching { socket.close() }
                }
            } finally {
                selectedRun?.release(socket)
            }
            sleepQuietly(RETRY_DELAY_MILLIS)
        }
        log("BT-C: 客户端已停止")
    }

    /**
     * 候选设备：优先 SDP 缓存里带配件端 UUID 的已配对设备；
     * 其它设备仍排在后面接受 SDP 探测，避免耳机缓存了同名服务而车机的缓存尚未就绪。
     * 指定了目标车机时**只返回该设备**（用户配对了多台车机时避免误连）。
     */
    @SuppressLint("MissingPermission")
    private fun candidateDevices(adapter: android.bluetooth.BluetoothAdapter): List<BluetoothDevice> {
        val bonded =
            try {
                adapter.bondedDevices?.toList().orEmpty()
            } catch (_: SecurityException) {
                emptyList()
            }
        targetProvider()?.let { target ->
            // 目标策略：地址命中即唯一候选——不再按 SDP 缓存过滤（缓存可能缺失，
            // 而用户显式指定就该尝试）；目标不在已配对列表时给一次提示并空转等待。
            val hit = bonded.filter { TargetDevicePrefs.matches(target, it.address) }
            if (hit.isEmpty()) {
                val now = android.os.SystemClock.uptimeMillis()
                if (now - lastTargetMissingLogAt > FAILURE_LOG_THROTTLE_MILLIS) {
                    lastTargetMissingLogAt = now
                    log(
                        "BT-C: 目标设备「${target.name}」(${target.address}) 不在已配对列表" +
                            "——请到系统蓝牙设置完成配对，或在「连接准备」改选目标",
                    )
                }
                return emptyList()
            }
            return hit
        }
        val (withService, remaining) = bonded.partition(::hasCachedIap2Service)
        return withService + remaining
    }

    @SuppressLint("MissingPermission")
    private fun tryConnect(
        device: BluetoothDevice,
        myGeneration: Long,
        onFailure: (stage: String, error: IOException, elapsedMs: Long) -> Unit,
    ): BluetoothSocket? {
        val createStartedAt = SystemClock.elapsedRealtime()
        val socket =
            try {
                device.createRfcommSocketToServiceRecord(ACCESSORY_IAP2_UUID)
            } catch (error: IOException) {
                onFailure("create_socket", error, SystemClock.elapsedRealtime() - createStartedAt)
                return null
            }
        // 连接前就登记：connect() 是阻塞调用（SDP 查询 + 建链最长可达数十秒），
        // stop() 只有能拿到 socket 引用才能 close() 打断它，否则线程会滞留。
        synchronized(socketLock) {
            if (!running || generation.get() != myGeneration) {
                runCatching { socket.close() }
                return null
            }
            currentSocket.set(socket)
        }
        val connectStartedAt = SystemClock.elapsedRealtime()
        return try {
            socket.connect()
            socket
        } catch (error: IOException) {
            val elapsedMs = SystemClock.elapsedRealtime() - connectStartedAt
            currentSocket.compareAndSet(socket, null)
            runCatching { socket.close() }
            onFailure("connect_socket", error, elapsedMs)
            null
        }
    }

    @SuppressLint("MissingPermission")
    private fun runSession(socket: BluetoothSocket, myGeneration: Long, ownsPeer: () -> Boolean, id6Peer: Boolean, selectedRun: SelectedBluetoothRun?) {
        val stream = try {
            StreamDuplexStream(socket.inputStream, socket.outputStream) { runCatching { socket.close() } }
        } catch (error: IOException) {
            currentSocket.compareAndSet(socket, null)
            runCatching { socket.close() }
            log("BT-C: RFCOMM 流已关闭：${error.javaClass.simpleName}")
            return
        }
        val channel = Iap2LinkChannel(stream, name = "iap2-bt-car") { line -> log(line) }
        try {
            synchronized(socketLock) {
                if (!ownsPeer() || currentSocket.get() !== socket || (selectedRun != null && BtSessionGate.sessionActive)) return
                activeChannel = channel
            }
            if (id6Peer) {
                val received = channel.awaitPeerInput(ID6_FIRST_INPUT_TIMEOUT_MILLIS)
                if (!ownsPeer() || currentSocket.get() !== socket) return
                if (!received) {
                    val result = if (channel.isAlive) "timeout" else "closed"
                    log("BT-C: iAP2 stage=first_input result=$result limitMs=$ID6_FIRST_INPUT_TIMEOUT_MILLIS，释放主动连接")
                    return
                }
                log("BT-C: iAP2 stage=first_input result=received")
            }
            val peerAddress = runCatching { socket.remoteDevice.address }.getOrNull()
            channel.runSenderSession(context, SESSION_TIMEOUT_MILLIS, log, onEndpoint, onWifiCredentials, onEndpointUpdate, peerAddress) {
                selectedRun == null || (ownsPeer() && currentSocket.get() === socket)
            }
        } catch (error: IOException) {
            if (generation.get() == myGeneration) log("BT-C: SESSION 失败 - ${error.message}")
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            synchronized(socketLock) {
                if (activeChannel === channel) activeChannel = null
                currentSocket.compareAndSet(socket, null)
            }
            runCatching { socket.close() }
            channel.close()
            if (generation.get() == myGeneration) log("BT-C: 本轮手机主动连接已结束")
        }
    }

    fun detachCurrentSession() {
        val (socket, channel) = synchronized(socketLock) {
            val old = currentSocket.getAndSet(null) to activeChannel
            activeChannel = null
            old
        }
        channel?.let {
            it.close()
            log("BT-C: 已主动断开当前控制会话")
        }
        socket?.let { runCatching { it.close() } }
    }

    @Synchronized
    fun stop() {
        val (socket, channel) = synchronized(socketLock) {
            running = false
            generation.incrementAndGet()
            val old = currentSocket.getAndSet(null) to activeChannel
            activeChannel = null
            old
        }
        socket?.let { runCatching { it.close() } }
        channel?.let { runCatching { it.close() } }
        thread?.interrupt()
        thread = null
        log("BT-C: 已停止")
    }

    private fun sleepQuietly(millis: Long) {
        try {
            Thread.sleep(millis)
        } catch (_: InterruptedException) {
        }
    }
}

/**
 * 入站会话门闸：车机主动连入的 iAP2 会话活跃期间，出站客户端暂停连接尝试。
 * 目的：车机通常只有单条无线 iAP2 上下文，双向同时建链会让双方互相干扰。
 */
object BtSessionGate {
    /** 入站（车机主动连入）的 iAP2 会话活跃：出站暂停，避免两条 RFCOMM 互相踩。 */
    @Volatile
    var inboundActive: Boolean = false

    /**
     * CarPlay 会话已建立（任一路径成功拿到端点后置位，由 SessionController 维护）：
     * 暂停一切出站连接尝试（静默降噪）——典型表现为连着 DiPlay 时不再探测 Audi。
     * 会话结束/手动断开时由 SessionController 清除。
     */
    @Volatile
    var sessionActive: Boolean = false
}
