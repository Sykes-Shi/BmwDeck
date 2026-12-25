package io.github.shaonialife.cardeck.shizuku

import io.github.shaonialife.cardeck.shizuku.ShizukuGate.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShizukuProbeTest {
    @Test fun liveServiceChecksAuthorizationWithoutLookingUpAPackage() {
        fun check(allowed: Boolean) = ShizukuGate.probe({ true }, { allowed }, { error("queried packages") })
        assertEquals(State.READY, check(true))
        assertEquals(State.UNAUTHORIZED, check(false))
    }

    @Test fun onlyAnUnavailableServiceNeedsThePackageFallback() {
        val noPermissionCheck = { error("no binder") }
        assertEquals(State.NOT_INSTALLED, ShizukuGate.probe({ false }, noPermissionCheck, { false }))
        assertEquals(State.NOT_RUNNING, ShizukuGate.probe({ false }, noPermissionCheck, { true }))
        assertEquals(State.NOT_RUNNING, ShizukuGate.probe({ error("died") }, noPermissionCheck, { true }))
    }

    @Test fun binderDeathDuringPermissionCheckNeverGrantsAccess() {
        assertEquals(State.NOT_RUNNING, ShizukuGate.probe({ true }, { error("died") }, { false }))
    }

    @Test fun knownPermissionOwnerTakesPrecedenceAndUnknownPackagesCannotBeLaunched() {
        val official = "moe.shizuku.privileged.api"
        val sui = "moe.shizuku.privilegedapi"
        val plus = "af.shizuku.plus.api"
        val foreign = "other.manager"
        assertEquals(plus, ShizukuGate.knownManager(plus) { true })
        assertEquals(official, ShizukuGate.knownManager(foreign) { true })
        assertEquals(sui, ShizukuGate.knownManager(null) { it == sui })
        assertNull(ShizukuGate.knownManager(foreign) { it == foreign })
        assertNull(ShizukuGate.knownManager(plus) { false })
    }
}
