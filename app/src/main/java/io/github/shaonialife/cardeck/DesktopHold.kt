package io.github.shaonialife.cardeck

/** One desktop lease. All operations serialized by the session's wifiBindLock. */
internal class DesktopHold<N : Any, T : Any> {
    private class Entry<N, T>(
        val value: T, val epoch: Any, val network: N, val ssid: String, val receiver: Long, val until: Long,
    ) {
        val key = Any()
    }

    private var entry: Entry<N, T>? = null
    val key: Any? get() = entry?.key
    val network: N? get() = entry?.network

    fun park(
        value: T, unexpected: Boolean, sent: Long, epoch: Any, network: N, ssid: String, receiver: Long,
        until: Long, suspendOutput: () -> Boolean,
    ): Any? {
        if (entry != null || !unexpected || sent <= 0 || ssid.isBlank() || !suspendOutput()) return null
        return Entry(value, epoch, network, ssid, receiver, until).also { entry = it }.key
    }

    fun claim(key: Any?, epoch: Any, network: N?, ssid: String?, receiver: Long?, now: Long): T? {
        val held = entry ?: return null
        if (held.epoch !== epoch || held.network != network || held.ssid != ssid ||
            held.receiver != receiver || now >= held.until) return null
        return discard(key)
    }

    fun discard(key: Any?): T? {
        val held = entry ?: return null
        if (held.key !== key) return null
        entry = null
        return held.value
    }
}

internal fun desktopPeerMatches(receiver: Long?, ssid: String, peer: String?, endpointSsid: String): Boolean =
    receiver != null && ssid.isNotBlank() && ssid == endpointSsid &&
        peer?.replace(":", "")?.takeIf { it.length == 12 }?.toLongOrNull(16) == receiver
