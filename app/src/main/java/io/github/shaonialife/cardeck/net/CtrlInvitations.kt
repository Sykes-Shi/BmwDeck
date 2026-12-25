package io.github.shaonialife.cardeck.net

import java.net.Inet4Address

/** One connection lifetime. An acknowledged BMW request can open only one pairing attempt. */
internal class CtrlInvitations {
    private data class Receipt(val timeMs: Long, val localAddress: String?, val receiver: Long?, val peer: Inet4Address?)

    @Volatile var count = 0
        private set
    private var pending: Receipt? = null

    @Synchronized
    fun acknowledge(nowMs: Long, localAddress: String?, receiverId: String?, peer: Inet4Address? = null): Int {
        pending = Receipt(nowMs, localAddress?.substringBefore('%'), receiverId?.toLongOrNull(), peer)
        return ++count
    }

    /** Peek without consuming. A Wi-Fi handoff must still check the socket's local address
     * against the target network. A reconnect also requires an invitation after the stream ended. */
    @Synchronized
    fun localAddress(nowMs: Long, selectedReceiver: Long, afterCount: Int = 0): String? =
        if (count > afterCount) recent(nowMs, selectedReceiver)?.localAddress else null

    private fun Receipt.isFresh(nowMs: Long, selectedReceiver: Long?): Boolean {
        // Bluetooth credentials and the WLAN callback arrived 11.3s after the same MGU's
        // invitation. Use the longer handoff window only for an explicitly selected receiver.
        val maxAgeMs = if (selectedReceiver != null) 15_000L else 10_000L
        return nowMs - timeMs in 0L..maxAgeMs
    }

    private fun recent(nowMs: Long, selectedReceiver: Long?): Receipt? = pending?.takeIf {
        it.isFresh(nowMs, selectedReceiver) && (selectedReceiver == null || it.receiver == selectedReceiver)
    }

    @Synchronized
    fun take(nowMs: Long, carAddresses: Set<String>, selectedReceiver: Long?, afterCount: Int = 0): Boolean {
        if (count <= afterCount || recent(nowMs, selectedReceiver)?.localAddress !in carAddresses) return false
        pending = null
        return true
    }

    /** The same advertisement can outlive several RFCOMM sessions. Count also separates events
     * which share one millisecond. This does not consume or change ordinary invitation handling. */
    internal class Round(val since: Long, val floor: Int)
    private var activeRound: Round? = null

    @Synchronized
    fun beginRound(nowMs: Long) = Round(nowMs, count).also { activeRound = it }

    @Synchronized
    fun currentRound(round: Round?) = round != null && activeRound === round

    internal class Witness(
        val round: Round,
        val number: Int,
        val local: String,
        val peer: Inet4Address,
        val receivedAt: Long,
    )

    @Synchronized
    fun witness(nowMs: Long, receiver: Long, round: Round): Witness? {
        if (!currentRound(round) || count <= round.floor) return null
        val receipt = recent(nowMs, receiver)?.takeIf { it.timeMs >= round.since } ?: return null
        return Witness(round, count, receipt.localAddress ?: return null, receipt.peer ?: return null, receipt.timeMs)
    }

    @Synchronized
    fun consumeWitness(nowMs: Long, receiver: Long, expected: Witness): Boolean {
        val receipt = recent(nowMs, receiver) ?: return false
        if (!currentRound(expected.round) || count != expected.number ||
            receipt.localAddress != expected.local || receipt.peer != expected.peer) return false
        pending = null
        return true
    }

    /** Comparison results only. Null means the corresponding evidence was unavailable. */
    @Synchronized
    fun describePending(
        nowMs: Long,
        localAddresses: Set<String>,
        selectedReceiver: Long?,
        discoveredPeer: Inet4Address?,
        boundNetwork: Long?,
        discoveredNetwork: Long?,
    ): String {
        val receipt = pending ?: return if (count == 0) "invite=none" else "invite=consumed"
        val receiverMatch = selectedReceiver?.let { it == receipt.receiver }
        val localMatch = receipt.localAddress?.takeIf { localAddresses.isNotEmpty() }?.let { it in localAddresses }
        val peerMatch = discoveredPeer?.let { peer -> receipt.peer?.let { it == peer } }
        val networkMatch = boundNetwork?.let { bound -> discoveredNetwork?.let { it == bound } }
        return "invite=pending fresh=${receipt.isFresh(nowMs, selectedReceiver)} receiverMatch=$receiverMatch " +
            "localMatch=$localMatch peerMatch=$peerMatch discoveryNetworkMatch=$networkMatch"
    }

    /** Initial pairing only. Android must have resolved this peer on the bound car Network. */
    @Synchronized
    fun takeFromDiscoveredReceiver(
        nowMs: Long,
        selectedReceiver: Long,
        discoveredPeer: Inet4Address,
        boundNetwork: Long?,
        discoveredNetwork: Long?,
    ): Boolean {
        if (boundNetwork == null || discoveredNetwork != boundNetwork ||
            recent(nowMs, selectedReceiver)?.peer != discoveredPeer
        ) return false
        pending = null
        return true
    }
}
