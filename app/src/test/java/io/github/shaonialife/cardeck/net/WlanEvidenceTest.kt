package io.github.shaonialife.cardeck.net

import java.net.Inet4Address
import java.net.InetAddress
import org.junit.Assert.*
import org.junit.Test

class WlanEvidenceTest {
    private val car = "12:34:56:AB:CD:01"
    private val other = "12:34:56:AB:CD:02"
    private val id = checkNotNull(CarWifiIdentity.from("Test-Car", "42:00:00:00:01:01"))
    private val peer = InetAddress.getByAddress(byteArrayOf(10, 20, 1, 1)) as Inet4Address

    @Test fun requiresExplicitSelectionAndMatchingRfcomm() {
        assertTrue(WlanEvidence.sameCar(car, car.lowercase(), car))
        assertFalse(WlanEvidence.sameCar(null, car, car))
        assertFalse(WlanEvidence.sameCar(car, other, car))
        assertFalse(WlanEvidence.sameCar(car, car, other))
        assertFalse(WlanEvidence.sameCar(car, car, null))
        val placeholder = "02:00:00:00:00:00"
        assertFalse(WlanEvidence.sameCar(placeholder, placeholder, placeholder))
    }

    @Test fun earlyGreetingRequiresExactIdentityAndTwoWayCarPlay() {
        fun allows(model: String, vendor: String = "BMW Group", cp: Boolean = true, rx: Boolean? = true, tx: Boolean? = true) =
            WlanEvidence.early58(model, vendor, cp, rx, tx)
        assertTrue(allows("MGU-58-K"))
        assertTrue(allows("MGU-58-O"))
        for (model in listOf("MGU-58-K2", "MGU-58-0", "MGU-35-P", "MGU-24-P", "MGU-50-P", "MGU-86-BMW"))
            assertFalse(allows(model))
        assertFalse(allows("MGU-58-O", "Other BMW Group"))
        assertFalse(allows("MGU-58-O", cp = false))
        assertFalse(allows("MGU-58-O", rx = null))
        assertFalse(allows("MGU-58-O", tx = false))
    }

    @Test fun priorFirstPictureAndOneExactNetworkRequired() {
        val proof = CarWifiProof(8, "Test-Car", car)
        val saved = proof.fingerprint(id, car, 8, true)
        assertNotNull(saved)
        assertNull(proof.fingerprint(id, car, 8, false))
        assertNull(proof.fingerprint(id, car, 7, true))
        val sameName = checkNotNull(CarWifiIdentity.from(id.ssid, "42:00:00:00:01:03"))
        val renamed = checkNotNull(CarWifiIdentity.from("Other", id.bssid))
        assertNull(WlanEvidence.network(mapOf(8 to id), car, null))
        assertNull(WlanEvidence.network(mapOf(8 to id), other, saved))
        assertNull(WlanEvidence.network(mapOf(8 to sameName, 9 to renamed), car, saved))
        assertNull(WlanEvidence.network(mapOf(8 to id, 9 to id), car, saved))
        assertEquals(11, WlanEvidence.network(mapOf(11 to id, 9 to sameName), car, saved))
    }

    @Test fun currentInvitationIsSingleUseAndBoundToItsSpecificReceipt() {
        val i = CtrlInvitations()
        val round = i.beginRound(80L)
        i.acknowledge(100L, "10.20.1.2", "11", peer)
        assertNull(i.witness(100L, 12L, round))
        assertNull(i.witness(15_101L, 11L, round))
        val old = checkNotNull(i.witness(101L, 11L, round))
        i.acknowledge(105L, "10.20.1.2", "11", peer)
        assertFalse(i.consumeWitness(106L, 11L, old))
        val current = checkNotNull(i.witness(108L, 11L, round))
        assertTrue(i.consumeWitness(109L, 11L, current))
        assertFalse(i.consumeWitness(110L, 11L, current))
    }

    @Test fun sameConnectionDifferentRfcommCannotRecycleAPendingInvitation() {
        val i = CtrlInvitations()
        val first = i.beginRound(99L)
        i.acknowledge(100L, "10.20.1.2", "11", peer)
        val w = checkNotNull(i.witness(100L, 11L, first))
        val second = i.beginRound(100L)
        assertNull(i.witness(101L, 11L, second))
        assertNull(i.witness(101L, 11L, first))
        assertFalse(i.consumeWitness(102L, 11L, w))
        i.acknowledge(99L, "10.20.1.2", "11", peer)
        assertNull(i.witness(103L, 11L, second))
        i.acknowledge(104L, "10.20.1.2", "11", peer)
        assertNotNull(i.witness(105L, 11L, second))
        val next = CtrlInvitations()
        next.beginRound(99L)
        repeat(4) { next.acknowledge(104L, "10.20.1.2", "11", peer) }
        assertNull(next.witness(105L, 11L, second))
        assertNull(i.witness(105L, 11L, first))
        // Passive diagnostics must not spend the ordinary invitation.
        assertTrue(i.take(105L, setOf("10.20.1.2"), 11L))
    }

    @Test fun expiredOrIncompleteReceiptCannotBeUsed() {
        val i = CtrlInvitations()
        val round = i.beginRound(0L)
        i.acknowledge(1L, "10.20.1.2", "11")
        assertNull(i.witness(10L, 11L, round))
        i.acknowledge(2L, null, "11", peer)
        assertNull(i.witness(10L, 11L, round))
        i.acknowledge(3L, "10.20.1.2", "11", peer)
        val w = checkNotNull(i.witness(10L, 11L, round))
        assertFalse(i.consumeWitness(15_004L, 11L, w))
    }

    @Test fun endpointMustIncludeOneCurrentMatchingPeerAndRealPort() {
        assertTrue(WlanEvidence.endpointMatches(listOf("10.20.1.1"), 7000, peer))
        assertFalse(WlanEvidence.endpointMatches(emptyList(), 7000, peer))
        assertFalse(WlanEvidence.endpointMatches(listOf("10.20.1.2"), 7000, peer))
        assertFalse(WlanEvidence.endpointMatches(listOf("10.20.1.1", "10.20.1.3"), 7000, peer))
        assertFalse(WlanEvidence.endpointMatches(listOf("10.20.1.1"), 0, peer))
        assertFalse(WlanEvidence.endpointMatches(listOf("10.20.1.1"), 65536, peer))
    }

    @Test fun anInvitationForOneEndpointDoesNotAuthorizeAnother() {
        val endpoint = io.github.shaonialife.cardeck.iap2.Iap2SenderSession.CarPlayEndpoint(
            ssid = "Test-Car", passphrase = "", channel = 0, securityType = 0, airPlayPort = 7123,
            deviceIdentifier = null, publicKey = null, sourceVersion = null, ipAddresses = listOf("10.20.1.1"),
        )
        val client = io.github.shaonialife.cardeck.airplay.AirPlayClient(endpoint, log = {}, pinEndpoint = true)
        assertFalse(client.updateEndpoint(endpoint.copy(airPlayPort = 7000), "late"))
        assertFalse(client.updateEndpoint(endpoint.copy(ipAddresses = listOf("10.20.1.3")), "cache"))
        assertSame(endpoint, client.currentEndpoint)
    }

    @Test fun privateUnicastOnTheReceivingInterfaceOnly() {
        assertTrue(WlanEvidence.onLink("10.20.1.2", 24, "10.20.1.1"))
        assertTrue(WlanEvidence.onLink("192.168.33.2", 28, "192.168.33.1"))
        assertTrue(WlanEvidence.onLink("172.18.1.2", 22, "172.18.1.1"))
        assertFalse(WlanEvidence.onLink("172.32.1.2", 24, "172.32.1.1"))
        assertFalse(WlanEvidence.onLink("192.168.33.2", 28, "192.168.33.24"))
        assertFalse(WlanEvidence.onLink("192.168.33.2", 8, "192.168.33.1"))
        for (host in listOf("10.20.2.1","10.20.1.2","10.20.1.0","10.20.1.255","127.0.0.1","receiver.local",
                "0.0.0.0","224.0.0.1","10.20.1.003","::1","10.20.1.299",""))
            assertFalse(host, WlanEvidence.onLink("10.20.1.2", 24, host))
    }
}
