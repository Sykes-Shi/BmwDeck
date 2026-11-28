package io.github.shaonialife.cardeck.net

import java.security.MessageDigest
import java.util.Locale

/** A duplicate SSID must not trigger an attempt on another access point. */
internal data class CarWifiIdentity private constructor(val ssid: String, val bssid: String) {
    fun fingerprint(target: String): String {
        val value = target.uppercase(Locale.ROOT) + "\u0000" + bssid + "\u0000" + ssid
        return MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(Locale.ROOT, it) }
    }

    companion object {
        private val mac = Regex("(?i)[0-9a-f]{2}(:[0-9a-f]{2}){5}")

        fun from(ssid: String?, address: String?): CarWifiIdentity? {
            val name = ssid?.removeSurrounding("\"") ?: return null
            val ap = address?.lowercase(Locale.ROOT) ?: return null
            if (name.isBlank() || name == "<unknown ssid>" || !mac.matches(ap) ||
                ap in setOf("00:00:00:00:00:00", "02:00:00:00:00:00", "ff:ff:ff:ff:ff:ff")) return null
            return CarWifiIdentity(name, ap)
        }
    }
}

/** A location-redacted callback is not a disconnect. These handles only suppress repeat visits;
 * a fresh, unredacted identity is still required to start a connection. */
internal class CarWifiAssociation<N> {
    private val known = mutableSetOf<N>()
    val present get() = known.isNotEmpty()
    fun observe(network: N, matches: Boolean?) {
        when (matches) {
            true -> known.add(network)
            false -> known.remove(network)
            null -> Unit
        }
    }
    fun retain(current: Set<N>) { known.retainAll(current) }
    fun clear() { known.clear() }
    fun stamps(boot: Int, handle: (N) -> Long): Set<String> =
        if (boot < 0) emptySet() else known.mapTo(mutableSetOf()) { "$boot/${handle(it)}" }
}

internal data class CarWifiProof<N>(val network: N, val ssid: String, val target: String) {
    fun fingerprint(identity: CarWifiIdentity?, selected: String?, current: N?, pictureSent: Boolean): String? {
        if (!pictureSent || network != current || target != selected || identity == null || identity.ssid != ssid) return null
        return identity.fingerprint(target)
    }
}

/** Main-thread state. Multiple Android Network handles can refer to one physical association. */
internal class CarWifiVisit {
    var used = false
        private set
    var notified = false
        private set
    var generation = java.util.UUID.randomUUID().leastSignificantBits
        private set
    enum class Action { NONE, CONSUME, FOREGROUND, NOTIFY }
    fun next(sessionActive: Boolean, foreground: Boolean): Action = when {
        used -> Action.NONE
        sessionActive -> Action.CONSUME
        foreground -> Action.FOREGROUND
        notified -> Action.NONE
        else -> Action.NOTIFY
    }

    fun consume() { used = true }
    fun markNotified() { notified = true }
    fun left() { used = false; notified = false; generation++ }
}
