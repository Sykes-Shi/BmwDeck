package io.github.shaonialife.cardeck.bt

/** Shared only by the secure listener and dialler started for this explicitly selected vehicle. */
internal class UniversalBluetoothRun(
    private val address: String,
    private val isCurrent: () -> Boolean,
) {
    fun callbackWaitMillis(listening: Boolean): Long = if (listening) 8_000L else 0L

    private var owner: Any? = null

    fun matches(peer: String?): Boolean =
        !peer.isNullOrBlank() && address.equals(peer, ignoreCase = true) && isCurrent()

    @Synchronized
    fun canDial(peer: String?): Boolean = owner == null && matches(peer)

    /** An accepted inbound socket can win while Android's outbound connect is still blocked. */
    @Synchronized
    fun claim(peer: String?, socket: Any): Boolean {
        if (owner != null || !matches(peer)) return false
        owner = socket
        return true
    }

    @Synchronized
    fun owns(socket: Any): Boolean = owner === socket && isCurrent()

    @Synchronized
    fun release(socket: Any) {
        if (owner === socket) owner = null
    }
}
