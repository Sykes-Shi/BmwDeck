package io.github.shaonialife.cardeck.net

import io.github.shaonialife.cardeck.projectionHistoryKey
import java.net.Inet4Address

/** Only local facts and current protocol input. Never infer a receiver from an SSID or a gateway. */
internal object WlanEvidence {
    fun sameCar(selected: String?, start: String?, peer: String?) =
        projectionHistoryKey(selected) != null && selected.equals(start, true) && selected.equals(peer, true)

    fun early58(model: String?, manufacturer: String?, carPlay: Boolean, accepts: Boolean?, sends: Boolean?) =
        carPlay && accepts == true && sends == true && manufacturer?.trim().equals("BMW Group", true) &&
            (model?.trim().equals("MGU-58-K", true) || model?.trim().equals("MGU-58-O", true))

    fun <N> network(visible: Map<N, CarWifiIdentity>, target: String, saved: String?): N? {
        if (projectionHistoryKey(target) == null || saved == null) return null
        return visible.entries.singleOrNull { it.value.fingerprint(target) == saved }?.key
    }

    // Parse literals in memory. Never resolve a name from a remote field.
    private fun ipv4(s: String): Long? {
        val bytes = s.split('.')
        if (bytes.size != 4) return null
        var n = 0L
        for (b in bytes) {
            val v = b.toIntOrNull()?.takeIf { it in 0..255 && it.toString() == b } ?: return null
            n = (n shl 8) or v.toLong()
        }
        return n
    }

    /** Require one actual, unambiguous RFC1918 destination on the interface that received the invitation. */
    fun onLink(local: String, prefix: Int, peer: String): Boolean {
        val a = ipv4(local) ?: return false
        val b = ipv4(peer) ?: return false
        val min = when {
            b ushr 24 == 10L -> 8
            b ushr 20 == 0xac1L -> 12
            b ushr 16 == 0xc0a8L -> 16
            else -> return false
        }
        if (prefix !in min..30 || a == b) return false
        val mask = (1L shl (32 - prefix)) - 1
        return (a or mask) == (b or mask) && (b and mask) in 1 until mask && (a and mask) in 1 until mask
    }

    fun endpointMatches(addresses: List<String>, port: Int, peer: Inet4Address) =
        port in 1..65535 && addresses.singleOrNull() == peer.hostAddress
}
