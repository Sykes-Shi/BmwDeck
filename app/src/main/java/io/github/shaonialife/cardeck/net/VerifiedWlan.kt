package io.github.shaonialife.cardeck.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.os.SystemClock
import io.github.shaonialife.cardeck.SessionController
import io.github.shaonialife.cardeck.bt.TargetDevicePrefs
import io.github.shaonialife.cardeck.projectionHistoryKey

/** Opt-in only. Observe the user's current Wi-Fi. Never scan, join, change settings or remember credentials. */
internal object VerifiedWlan {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("verified_wlan_69", Context.MODE_PRIVATE)
    private fun target(ctx: Context) = TargetDevicePrefs.get(ctx)?.address
    fun enabled(ctx: Context) = prefs(ctx).getBoolean("wlan", false)
    fun earlyEnabled(ctx: Context) = prefs(ctx).getBoolean("early58", false)

    @Synchronized
    fun setEnabled(ctx: Context, enabled: Boolean) {
        val edit = prefs(ctx).edit().putBoolean("wlan", enabled)
        if (enabled) edit.putBoolean("early58", false) else {
            stop()
            edit.clear().putBoolean("early58", earlyEnabled(ctx))
        }
        edit.apply()
    }

    @Synchronized
    fun setEarlyEnabled(ctx: Context, enabled: Boolean) {
        if (enabled) setEnabled(ctx, false)
        prefs(ctx).edit().putBoolean("early58", enabled).apply()
    }

    fun description(ctx: Context): String {
        if (!enabled(ctx)) return "默认关闭。仅核对手机已连接的本车 WLAN，不自动加入热点。开启后需先正常投屏一次。"
        val selected = projectionHistoryKey(target(ctx)) ?: return "请先选定一辆车，再按原方式连接。"
        if (!location(ctx)) return "系统未提供完整 WLAN 身份，仍按常规连接。识别需要精确位置权限和定位开关。"
        return if (prefs(ctx).contains(selected)) "已记住本车 WLAN。仅在当前蓝牙端点与本车新邀请吻合时复用。关闭会清除试验记录。"
            else "请先正常连接并送出画面，记录本车 WLAN 指纹。关闭会清除试验记录。"
    }

    private fun location(ctx: Context) = runCatching { CarWifiAutoConnect.locationAllowed(ctx) }.getOrDefault(false)

    private class Watch(val app: android.app.Application, val car: String) :
        ConnectivityManager.NetworkCallback(ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO) {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val visible = mutableMapOf<Network, CarWifiIdentity>()
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            synchronized(VerifiedWlan) {
                if (active !== this) return
                val info = capabilities.transportInfo as? WifiInfo
                val id = CarWifiIdentity.from(info?.ssid, info?.bssid)
                if (id == null || !wifi(capabilities)) visible.remove(network) else visible[network] = id
            }
        }
        override fun onLost(network: Network) {
            synchronized(VerifiedWlan) { visible.remove(network) }
        }
    }

    private fun wifi(c: NetworkCapabilities?) = c != null && c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
        c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
        !c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)

    private var active: Watch? = null

    @Synchronized
    fun stop() {
        val previous = active ?: return
        active = null
        runCatching { previous.cm.unregisterNetworkCallback(previous) }
    }

    @Synchronized
    fun begin(ctx: Context, selected: String?) {
        stop()
        if (!enabled(ctx) || !WlanEvidence.sameCar(target(ctx), selected, selected) || !location(ctx)) return
        val app = ctx.applicationContext as? android.app.Application ?: return
        val watch = Watch(app, selected ?: return)
        val request = NetworkRequest.Builder().clearCapabilities().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build()
        active = watch
        runCatching { watch.cm.registerNetworkCallback(request, watch) }.onFailure {
            active = null
            SessionController.appendLog("WLAN69: watch=unavailable")
        }
    }

    @Synchronized
    fun pictureSent(network: Network, ssid: String, selected: String, stillCurrent: () -> Boolean) {
        val watch = active ?: return
        val ctx = watch.app
        if (!enabled(ctx) || !location(ctx) || !WlanEvidence.sameCar(target(ctx), watch.car, selected)) return
        val key = projectionHistoryKey(selected) ?: return
        val proof = CarWifiProof(network, ssid, selected)
        val fingerprint = proof.fingerprint(watch.visible[network], watch.car, SessionController.projectionWifi(), stillCurrent()) ?: return
        if (!stillCurrent()) return
        prefs(ctx).edit().putString(key, fingerprint).apply()
        SessionController.appendLog("WLAN69: learned=true selected=true firstPicture=true")
    }

    internal class Pass(
        val owner: Any, val network: Network, val identity: CarWifiIdentity,
        private val receiver: Long, private val invitations: CtrlInvitations, val witness: CtrlInvitations.Witness,
    ) {
        val ssid get() = identity.ssid
        fun fresh() = invitations.currentRound(witness.round) && SystemClock.elapsedRealtime() - witness.receivedAt in 0L..15_000L
        fun take() = invitations.consumeWitness(SystemClock.elapsedRealtime(), receiver, witness)
    }

    private fun known(watch: Watch): Network? {
        val key = projectionHistoryKey(watch.car) ?: return null
        if (!WlanEvidence.sameCar(target(watch.app), watch.car, watch.car) || !location(watch.app)) return null
        return WlanEvidence.network(watch.visible, watch.car, prefs(watch.app).getString(key, null))
    }

    @Synchronized
    fun missing(ctx: Context, alive: Boolean, invitations: CtrlInvitations?, round: CtrlInvitations.Round?): String {
        val watch = active
        val network = watch?.let { known(it) }
        val receiver = watch?.car?.replace(":", "")?.toLongOrNull(16)
        val invitation = if (receiver != null && invitations != null && round != null)
            invitations.witness(SystemClock.elapsedRealtime(), receiver, round) else null
        val onNetwork = invitation != null && network != null && local(watch, network, invitation)
        SessionController.appendLog("WLAN69: btLive=$alive verified=${network != null} freshInvite=$onNetwork endpoint=false")
        return when {
            !alive -> "蓝牙在收到热点信息前已断开，请在车机重新选择这部手机。"
            !location(ctx) -> "热点信息未到，系统未提供 WLAN 身份。请在车机重新选择本手机。"
            network == null -> "未核实已连接的本车 WLAN，请在车机选择本手机的 CarPlay。"
            !onNetwork -> "已识别本车 WLAN，尚无本车新邀请，请在车机重新选择这部手机。"
            else -> "已收到本车 WLAN 邀请，尚缺本轮投屏地址，请在车机重新选择这部手机。"
        }
    }

    private fun local(watch: Watch, network: Network, invite: CtrlInvitations.Witness): Boolean = runCatching {
        wifi(watch.cm.getNetworkCapabilities(network)) &&
            watch.cm.getLinkProperties(network)?.linkAddresses?.any {
                it.address.hostAddress == invite.local &&
                    WlanEvidence.onLink(invite.local, it.prefixLength, invite.peer.hostAddress ?: "")
            } == true
    }.getOrDefault(false)

    @Synchronized
    fun candidate(
        selected: String?, peer: String?, addresses: List<String>, port: Int,
        invitations: CtrlInvitations?, round: CtrlInvitations.Round?,
    ): Pass? {
        if (round == null) return null
        val watch = active ?: return null
        if (!WlanEvidence.sameCar(selected, watch.car, peer)) return null
        val network = known(watch) ?: return null
        val id = watch.visible[network] ?: return null
        val receiver = watch.car.replace(":", "").toLongOrNull(16) ?: return null
        val invite = invitations?.witness(SystemClock.elapsedRealtime(), receiver, round) ?: return null
        if (!WlanEvidence.endpointMatches(addresses, port, invite.peer) || !local(watch, network, invite)) return null
        return Pass(watch, network, id, receiver, invitations, invite)
    }

    @Synchronized
    fun current(pass: Pass): Boolean {
        val watch = active ?: return false
        return watch === pass.owner && known(watch) == pass.network && watch.visible[pass.network] == pass.identity &&
            local(watch, pass.network, pass.witness)
    }
}
