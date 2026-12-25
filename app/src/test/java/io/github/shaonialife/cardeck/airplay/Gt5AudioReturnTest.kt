package io.github.shaonialife.cardeck.airplay

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Gt5AudioReturnTest {
    private val grant = AudioReturnGuard()

    private fun resource(action: Int, id: String = "music") = mapOf(
        "resources" to listOf(mapOf("resourceID" to 2, "transferType" to action, "borrowID" to id)),
    )

    private fun event(params: Map<*, *>, accepted: Boolean = true) {
        if (grant.changing(params)) grant.replied(accepted)
    }

    private fun call(active: Boolean) = mapOf("appStateID" to 2, "state" to active)
    private fun speech(active: Boolean) = mapOf("appStateID" to 1, "speechMode" to if (active) 1 else -1)

    @Test fun unrelatedAckCannotConfirmFailedReturnOrUntake() {
        for ((begin, end) in listOf(3 to 4, 1 to 2)) {
            assertTrue(grant.changing(resource(begin)))
            assertFalse(grant.available)
            assertTrue(grant.mainAudioRequestPending)
            grant.replied(false)
            event(resource(end), accepted = false)
            event(mapOf("appStates" to listOf(call(false))))
            event(resource(4, "other"))
            assertTrue(grant.mainAudioRequestPending)
            assertFalse(grant.available)
            event(resource(end))
            assertFalse(grant.mainAudioRequestPending)
            assertTrue(grant.available)
        }
    }

    @Test fun rejectedCallAndSpeechEndsNeedTheirOwnAcknowledgement() {
        for (active in listOf(call(true), speech(true))) {
            event(mapOf("appStates" to listOf(active)))
            val end = mapOf("appStates" to listOf(call(false), speech(false)))
            event(end, accepted = false)
            event(resource(4, "unrelated"))
            assertFalse(grant.available)
            assertFalse(grant.mainAudioRequestPending)
            event(end)
            assertTrue(grant.available)
        }
    }

    @Test fun mixedBatchRetainsNewLoanAndRejectedReturnIndependently() {
        event(resource(3, "old"))
        val mixed = resource(4, "old").getValue("resources") + resource(3, "new").getValue("resources")
        event(mapOf("resources" to mixed), accepted = false)
        event(resource(4, "new"))
        assertTrue(grant.mainAudioRequestPending)
        assertFalse(grant.available)
        event(resource(4, "old"))
        assertTrue(grant.available)
    }

    @Test fun contradictoryRowsInOneBatchCannotReleaseNewHoldsInEitherOrder() {
        val audio = resource(3).getValue("resources") + resource(4).getValue("resources")
        val states = listOf(call(true), call(false), speech(true), speech(false))
        for (reverse in listOf(false, true)) {
            event(mapOf("resources" to if (reverse) audio.reversed() else audio,
                "appStates" to if (reverse) states.reversed() else states))
            assertTrue(grant.mainAudioRequestPending)
            event(resource(4))
            assertFalse(grant.available)
            event(mapOf("appStates" to listOf(call(false))))
            assertFalse(grant.available)
            event(mapOf("appStates" to listOf(speech(false))))
            assertTrue(grant.available)
        }
    }

    @Test fun recordedIdc23TrackNeedsNoAdditionalOwnershipAnnouncement() {
        assertTrue(grant.available)
        event(mapOf("resources" to listOf(mapOf("resourceID" to 1, "transferType" to 1))), accepted = false)
        assertTrue(grant.available)
    }

    @Test fun nestedAudioLoansAndPhoneCallMustAllBeReturned() {
        event(resource(3, "phone"))
        event(resource(3, "speech"))
        event(mapOf("appStates" to listOf(mapOf("appStateID" to 2, "state" to true))))
        event(resource(4, "phone"))
        assertFalse(grant.available)
        event(resource(4, "speech"))
        assertFalse(grant.available)
        val end = mapOf("appStates" to listOf(mapOf("appStateID" to 2, "state" to false)))
        assertTrue(grant.changing(end))
        assertFalse(grant.available)
        grant.replied(false)
        assertFalse(grant.available)
        event(end)
        assertTrue(grant.available)
    }

    @Test fun takenAudioSurvivesUnrelatedReturnsAndUnknownBorrowStaysHeld() {
        event(resource(1))
        event(resource(4, "other"))
        assertFalse(grant.available)
        event(resource(2))
        assertTrue(grant.available)
        event(resource(3, ""))
        event(resource(4, ""))
        assertFalse(grant.available)
    }

    @Test fun speechBlocksUntilExplicitEndAndAck() {
        event(mapOf("appStates" to listOf(mapOf("appStateID" to 1, "speechMode" to 1))))
        assertFalse(grant.available)
        assertFalse(grant.mainAudioRequestPending)
        event(mapOf("appStates" to listOf(mapOf("appStateID" to 1, "speechMode" to -1))))
        assertTrue(grant.available)
    }

    @Test fun gt5RecordedTraceKeepsMainAudioNoticeUntilMatchingAcknowledgedReturn() {
        assertFalse(grant.mainAudioRequestPending)
        event(resource(3, "media01"))
        assertTrue(grant.mainAudioRequestPending)
        for (action in listOf(3, 4, 3, 4)) {
            event(mapOf("resources" to listOf(mapOf("resourceID" to 1, "transferType" to action, "borrowID" to "screen"))))
        }
        event(resource(4, "different"))
        assertTrue(grant.mainAudioRequestPending)
        assertFalse(grant.available)

        val returnAudio = resource(4, "media01")
        assertTrue(grant.changing(returnAudio))
        assertTrue(grant.mainAudioRequestPending)
        grant.replied(false)
        assertTrue(grant.mainAudioRequestPending)
        assertFalse(grant.available)
        event(returnAudio)
        assertFalse(grant.mainAudioRequestPending)
        assertTrue(grant.available)
    }
}
