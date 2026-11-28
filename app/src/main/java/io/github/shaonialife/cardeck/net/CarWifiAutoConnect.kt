package io.github.shaonialife.cardeck.net

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import io.github.shaonialife.cardeck.MainActivity
import io.github.shaonialife.cardeck.SessionController
import io.github.shaonialife.cardeck.bt.TargetDevicePrefs

/** Passively observe already associated WLANs. Never request a network, scan, or open a background activity. */
internal object CarWifiAutoConnect {
    private const val PREF = "car_wifi_auto"
    private const val CHANNEL = "car_wifi_arrival"
    private const val NOTICE = 6060
    private val main = Handler(Looper.getMainLooper())
    private var callback: ConnectivityManager.NetworkCallback? = null
    private val visible = mutableMapOf<Network, CarWifiIdentity?>()
    private val association = CarWifiAssociation<Network>()
    private val visit = CarWifiVisit()
    private var wasHere = false
    private var learner: CarWifiProof<Network>? = null
    private var bluetoothVisit: String? = null
    private var foreground: ((Long) -> Boolean)? = null
    private var visitPrefs: android.content.SharedPreferences? = null
    private val resetVisit = Runnable {
        if (!wasHere && !association.present) {
            visit.left()
            visitPrefs?.edit()?.remove("manualStop")?.apply()
        }
    }
    private fun currentStamps(ctx: Context): Set<String> {
        val boot = android.provider.Settings.Global.getInt(ctx.contentResolver, android.provider.Settings.Global.BOOT_COUNT, -1)
        return association.stamps(boot) { it.networkHandle }
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
    fun enabled(ctx: Context) = prefs(ctx).getBoolean("enabled", false)
    private fun target(ctx: Context) = TargetDevicePrefs.get(ctx)?.address
    private fun busy() = SessionController.sessionStarting.get() || SessionController.isSessionRunning()
    private fun trusted(ctx: Context) = prefs(ctx).getString("fingerprint", null)

    /** Earlier builds wrote this pair only after the first picture on the selected vehicle network. */
    fun hasProjectionHistory(ctx: Context, address: String): Boolean {
        val saved = prefs(ctx)
        return address.equals(saved.getString("target", null), ignoreCase = true) && saved.getString("fingerprint", null) != null
    }

    private fun confirmed(ctx: Context): Boolean {
        if (!locationAllowed(ctx)) return false
        val id = target(ctx) ?: return false
        val saved = trusted(ctx) ?: return false
        return visible.values.filterNotNull().any { it.fingerprint(id) == saved }
    }

    fun current(ctx: Context, token: Long) = enabled(ctx) && token == visit.generation && confirmed(ctx)

    fun description(ctx: Context): String = when {
        !enabled(ctx) -> "连上已验证的车机 Wi-Fi 后自动发起连接。"
        ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED ->
            "请在系统的 BmwDeck 权限中允许「使用时的精确位置」，以识别车机 Wi-Fi。"
        !ctx.getSystemService(android.location.LocationManager::class.java).isLocationEnabled ->
            "请打开手机定位开关，再回到 BmwDeck 识别车机 Wi-Fi。"
        ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED ||
            Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(Manifest.permission.NEARBY_WIFI_DEVICES) != PackageManager.PERMISSION_GRANTED ->
            "请在系统的 BmwDeck 权限中允许「附近设备」，再连接目标车机。"
        target(ctx) == null -> "请先在「连接 → 连接准备」指定这辆车，再手动投屏一次。"
        prefs(ctx).getString("target", null) != target(ctx) || trusted(ctx) == null ->
            "请手动连接并投屏一次，记住这辆车的 Wi-Fi。"
        else -> "已记住车机 Wi-Fi。打开 BmwDeck 时自动连接。应用在后台时，连上目标车机蓝牙可收到提醒。"
    }

    fun setEnabled(ctx: Context, enabled: Boolean) {
        val app = ctx.applicationContext
        prefs(app).edit().putBoolean("enabled", enabled).apply()
        val state = if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        app.packageManager.setComponentEnabledSetting(ComponentName(app, CarWifiArrivalReceiver::class.java), state, PackageManager.DONT_KILL_APP)
        if (enabled) start(app) else {
            callback?.let { runCatching { app.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) } }
            callback = null
            visible.clear()
            association.clear()
            prefs(app).edit().remove("manualStop").apply()
            learner = null
            wasHere = false
            main.removeCallbacks(resetVisit)
            visit.left()
            bluetoothVisit = null
            cancelNotice(app)
        }
    }

    fun start(ctx: Context) {
        val app = ctx.applicationContext
        if (!enabled(app) || callback != null || !locationAllowed(app)) return
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val listener = object : ConnectivityManager.NetworkCallback(ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO) {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                if (callback !== this) return
                val info = caps.transportInfo as? WifiInfo
                val identity = CarWifiIdentity.from(info?.ssid, info?.bssid)
                val fresh = network !in visible
                if (!fresh && visible[network] == identity) return
                visible[network] = identity
                evaluate(app)
            }
            override fun onLost(network: Network) {
                if (callback !== this) return
                visible.remove(network)
                association.observe(network, false)
                if (learner?.network == network) learner = null
                evaluate(app)
            }
        }
        val request = NetworkRequest.Builder().clearCapabilities().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build()
        callback = listener
        runCatching { cm.registerNetworkCallback(request, listener, main) }.onFailure {
            callback = null
            SessionController.appendLog("AUTO-WIFI: Android 未允许监听 Wi-Fi，本次可手动连接")
        }
    }

    /** Called after RECORD and the first successfully written picture on this particular transport. */
    fun pictureSent(ctx: Context, network: Network, ssid: String, selectedTarget: String, stillCurrent: () -> Boolean) {
        main.post {
            if (!enabled(ctx) || !stillCurrent() || selectedTarget != target(ctx) || SessionController.projectionWifi() != network) return@post
            learner = CarWifiProof(network, ssid, selectedTarget)
            evaluate(ctx)
        }
    }

    fun locationAllowed(ctx: Context) = ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED &&
        ctx.getSystemService(android.location.LocationManager::class.java).isLocationEnabled

    fun attach(ctx: Context, handler: (Long) -> Boolean) {
        foreground = handler
        if (!enabled(ctx)) return
        // A background callback may have redacted identity. Re-register in the visible activity and
        // wait for a fresh location-aware capability snapshot before acting on this arrival.
        callback?.let { runCatching { ctx.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) } }
        callback = null
        visible.clear()
        @Suppress("DEPRECATION")
        val current = ctx.getSystemService(ConnectivityManager::class.java).allNetworks.toSet()
        association.retain(current)
        evaluate(ctx)
        start(ctx)
    }
    fun detach(handler: (Long) -> Boolean) { if (foreground === handler) foreground = null }

    fun retryInForeground(ctx: Context) {
        if (wasHere && !visit.used) evaluate(ctx)
    }

    fun evaluate(ctx: Context) {
        if (!enabled(ctx)) return
        learner?.let { proof ->
            val fp = proof.fingerprint(visible[proof.network], target(ctx), SessionController.projectionWifi(),
                SessionController.videoSender?.hasSentPicture == true)
            if (fp != null && locationAllowed(ctx)) {
                prefs(ctx).edit().putString("fingerprint", fp).putString("target", proof.target).apply()
                learner = null
                visit.consume()
                SessionController.appendLog("AUTO-WIFI: 已记住本次成功投屏的车机热点")
            }
        }
        val selectedTarget = target(ctx)
        val fingerprint = trusted(ctx)
        visible.forEach { (network, identity) ->
            association.observe(network, identity?.let { selectedTarget != null && it.fingerprint(selectedTarget) == fingerprint })
        }
        val here = confirmed(ctx)
        if (!here) {
            // Android can redact an association while the phone is locked. Never act on that
            // snapshot, and do not re-arm a cancelled attempt until the actual network departs.
            if (association.present) return
            if (wasHere) {
                visitPrefs = prefs(ctx)
                main.removeCallbacks(resetVisit)
                main.postDelayed(resetVisit, 3_000L)
                cancelNotice(ctx)
            }
            wasHere = false
            return
        }
        main.removeCallbacks(resetVisit)
        wasHere = true
        val previousStop = prefs(ctx).getStringSet("manualStop", null)
        if (!visit.used && !previousStop.isNullOrEmpty() && currentStamps(ctx).any(previousStop::contains)) visit.consume()
        val screen = foreground
        when (visit.next(busy(), screen != null)) {
            CarWifiVisit.Action.CONSUME -> { visit.consume(); cancelNotice(ctx) }
            CarWifiVisit.Action.FOREGROUND -> if (screen?.invoke(visit.generation) == true) { visit.consume(); cancelNotice(ctx) }
            CarWifiVisit.Action.NOTIFY -> if (notify(ctx, "已连上车机 Wi-Fi", "点此打开 BmwDeck，继续连接。")) visit.markNotified()
            CarWifiVisit.Action.NONE -> Unit
        }
    }

    fun manualAction(ctx: Context) {
        if (enabled(ctx) && (wasHere || association.present || confirmed(ctx))) {
            visit.consume()
            val stamps = currentStamps(ctx)
            if (stamps.isNotEmpty()) prefs(ctx).edit().putStringSet("manualStop", stamps).apply()
        }
        cancelNotice(ctx)
    }

    fun bluetoothEvent(ctx: Context, address: String, connected: Boolean) {
        if (!enabled(ctx) || !address.equals(target(ctx), true) || prefs(ctx).getString("target", null) != target(ctx) ||
            trusted(ctx) == null) return
        if (!connected) {
            bluetoothVisit = null
            if (!confirmed(ctx)) cancelNotice(ctx)
            return
        }
        if (bluetoothVisit == address) return
        bluetoothVisit = address
        if (!busy() && !association.present && !confirmed(ctx) && foreground == null)
            notify(ctx, "已连上目标车机蓝牙", "若车机还未开启热点，可点此打开 BmwDeck，再点「启动连接」。")
    }

    private fun notify(ctx: Context, title: String, text: String): Boolean {
        if (Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false
        val manager = ctx.getSystemService(NotificationManager::class.java)
        if (!manager.areNotificationsEnabled()) return false
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "车机连接提醒", NotificationManager.IMPORTANCE_DEFAULT))
        if (manager.getNotificationChannel(CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE) return false
        val open = PendingIntent.getActivity(ctx, NOTICE, Intent(ctx, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val note = Notification.Builder(ctx, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(title).setContentText(text).setOnlyAlertOnce(true).setAutoCancel(true).setContentIntent(open).build()
        return runCatching { manager.notify(NOTICE, note) }.isSuccess
    }
    private fun cancelNotice(ctx: Context) { ctx.getSystemService(NotificationManager::class.java).cancel(NOTICE) }
}

class CarWifiArrivalReceiver : BroadcastReceiver() {
    @android.annotation.SuppressLint("MissingPermission")
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action != BluetoothDevice.ACTION_ACL_CONNECTED && action != BluetoothDevice.ACTION_ACL_DISCONNECTED) return
        if (context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) return
        @Suppress("DEPRECATION")
        val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE) ?: return
        if (device.bondState != BluetoothDevice.BOND_BONDED) return
        CarWifiAutoConnect.bluetoothEvent(context, device.address, action == BluetoothDevice.ACTION_ACL_CONNECTED)
    }
}
