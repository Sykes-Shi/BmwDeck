package io.github.shaonialife.cardeck.bt

/** Gives a fresh car invitation priority during one owned Wi-Fi recovery window. */
internal class IqooId7RecoveryWindow(
    private val ssid: String,
    private val peerAddress: String?,
    val deadlineMillis: Long,
    private val isCurrent: () -> Boolean,
) {
    fun defersEndpoint(ssid: String, peerAddress: String?, nowMillis: Long): Boolean {
        if (!isLive(nowMillis)) return false
        val fromSelectedPeer = this.peerAddress != null && peerAddress != null &&
            this.peerAddress.equals(peerAddress, ignoreCase = true)
        return !fromSelectedPeer || ssid.isBlank() || ssid == this.ssid
    }

    fun defersWifi(ssid: String, nowMillis: Long): Boolean =
        ssid == this.ssid && isLive(nowMillis)

    private fun isLive(nowMillis: Long): Boolean =
        nowMillis < deadlineMillis && isCurrent()
}
