package io.github.shaonialife.cardeck.bt

import android.os.Build
import android.os.SystemClock
import io.github.shaonialife.cardeck.BuildConfig
import io.github.shaonialife.cardeck.audio.CompatAudioProfile
import io.github.shaonialife.cardeck.audio.HeadUnitProfile
import io.github.shaonialife.cardeck.audio.PhoneProfile
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Diagnostic events for the owner-selected G01 and K90 Pro Max profile. */
internal class K90ProMaxG01Id7Diagnostics(
    private val address: String,
    private val run: Long,
    private val now: () -> Long,
    private val isCurrent: () -> Boolean,
    private val log: (String) -> Unit,
) {
    private val startedAt = now()
    private val firstOutboundFailure = AtomicBoolean()
    private val firstOutboundConnection = AtomicBoolean()
    private val firstInboundConnection = AtomicBoolean()

    fun listenerResult(listening: Boolean) {
        if (isCurrent()) logEvent("listen", if (listening) "active" else "unavailable")
    }

    fun inboundAccepted(selected: String?, peer: String?) {
        if (ownsPeer(selected, peer) && firstInboundConnection.compareAndSet(false, true)) {
            logEvent("accept", "connected")
        }
    }

    fun outboundConnected(selected: String?, peer: String) {
        if (ownsPeer(selected, peer) && firstOutboundConnection.compareAndSet(false, true)) {
            logEvent("connect_socket", "connected")
        }
    }

    fun outboundFailed(
        selected: String?,
        peer: String,
        stage: String,
        elapsedMs: Long,
        profilesDisconnected: Boolean,
        error: IOException,
    ) {
        if (ownsPeer(selected, peer) && firstOutboundFailure.compareAndSet(false, true)) {
            logEvent(
                stage,
                "failed",
                " elapsedMs=$elapsedMs profilesDisconnected=$profilesDisconnected ${describeRfcommFailure(error)}",
            )
        }
    }

    private fun ownsPeer(selected: String?, peer: String?): Boolean =
        address.equals(selected, ignoreCase = true) && address.equals(peer, ignoreCase = true) && isCurrent()

    private fun logEvent(stage: String, result: String, details: String = "") {
        runCatching {
            log("K90-G01-DIAG: run=$run atMs=${now() - startedAt} stage=$stage result=$result$details")
        }
    }

    companion object {
        private val runs = AtomicLong()

        fun enabled(profile: CompatAudioProfile?, address: String?): Boolean =
            profile != null && !address.isNullOrBlank() &&
                matches(BuildConfig.COMPAT_EDITION, Build.MANUFACTURER, Build.MODEL, profile, address)

        fun start(
            address: String,
            automatic: Boolean,
            isCurrent: () -> Boolean,
            log: (String) -> Unit,
        ): K90ProMaxG01Id7Diagnostics {
            val diagnostics = K90ProMaxG01Id7Diagnostics(address, runs.incrementAndGet(), SystemClock::elapsedRealtime, isCurrent, log)
            val origin = if (automatic) "automatic" else "manual"
            val version = " origin=$origin version=${BuildConfig.VERSION_NAME} build=${BuildConfig.VERSION_CODE}"
            if (isCurrent()) diagnostics.logEvent("start", "selected", version)
            return diagnostics
        }

        internal fun matches(
            compatEdition: Boolean,
            manufacturer: String,
            model: String,
            profile: CompatAudioProfile?,
            address: String?,
        ): Boolean =
            compatEdition && !address.isNullOrBlank() &&
                manufacturer.equals("Xiaomi", ignoreCase = true) && model.equals("25102RKBEC", ignoreCase = true) &&
                profile?.forPeer(address)?.let {
                    !it.universal && it.head == HeadUnitProfile.BMW_G01_ID7 && it.phone == PhoneProfile.REDMI_K90_PRO_MAX
                } == true
    }
}
