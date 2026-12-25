package io.github.shaonialife.cardeck

import org.junit.Assert.*
import org.junit.Test

class DesktopHoldTest {
    private val hold = DesktopHold<String, Any>()
    private val screen = Any()
    private val epoch = Any()
    private fun park(unexpected: Boolean = true, sent: Long = 5, ready: () -> Boolean = { true }) =
        hold.park(screen, unexpected, sent, epoch, "net", "car", 7, 50000, ready)

    @Test fun selectedReceiverAloneIsNotEvidenceOfTheActivePeer() {
        val address = 0x0270000000A1L
        assertTrue(desktopPeerMatches(address, "car", "02:70:00:00:00:a1", "car"))
        assertFalse(desktopPeerMatches(address, "car", "02:70:00:00:00:a2", "car"))
        assertFalse(desktopPeerMatches(address, "car", null, "car"))
        assertFalse(desktopPeerMatches(address, "car", "02:70:00:00:00:a1", "other"))
        assertFalse(desktopPeerMatches(null, "car", null, "car"))
    }

    @Test fun resumeOnceWithFreshInvite() {
        val key = park()
        assertNotNull(key)
        assertSame(screen, hold.claim(key, epoch, "net", "car", 7, 49999))
        assertNull(hold.claim(key, epoch, "net", "car", 7, 49999))
        assertNull(hold.discard(key))
    }

    @Test fun manualOrNoFramesNeverSuspends() {
        assertNull(park(unexpected = false) { error("suspend") })
        assertNull(park(sent = 0) { error("suspend") })
        assertNull(park { false })
        assertNull(hold.key)
    }

    @Test fun leaseBoundToNetworkEpochAndReceiver() {
        val key = park()
        assertNull(hold.claim(key, epoch, "other", "car", 7, 1))
        assertNull(hold.claim(key, epoch, "net", "other", 7, 1))
        assertNull(hold.claim(key, epoch, "net", "car", 8, 1))
        assertNull(hold.claim(key, Any(), "net", "car", 7, 1))
        assertNull(hold.claim(null, epoch, "net", "car", 7, 1))
        assertNull(hold.claim(key, epoch, "net", "car", 7, 50000))
        assertSame(screen, hold.discard(key))
    }

    @Test fun oldExpiryAndForeignInvitationCannotClaimNewDesktop() {
        val old = park()
        assertNull(park { error("overwrite") })
        assertSame(screen, hold.discard(old))
        val fresh = park()
        assertNull(hold.discard(old))
        assertNull(hold.claim(old, epoch, "net", "car", 7, 1))
        assertSame(screen, hold.discard(fresh))
        assertNull(hold.network)
    }
}
