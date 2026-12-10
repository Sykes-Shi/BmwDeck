package io.github.shaonialife.cardeck.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhoneBixbyResumeTest {
    private val now = 1_796_634_067_000L
    private val resume = "1796634066.432 bixby 0 43 -1"
    private val front = "1796634066.420 place 0 43 0"

    private fun read(vararg lines: String) = confirmedPhoneBixbyResume(lines.joinToString("\n"), 0, now - 6_000L, now)

    @Test fun matchesSamePhoneTaskEvenAfterTheBixbyWindowHasClosed() {
        assertEquals(now - 568L, read(front, resume))
        assertEquals(now - 568L, read(resume, "1796634066.448 place -1 43 0"))
    }

    @Test fun genericFocusOrAResumeWithoutPhoneDisplayIsInsufficient() {
        assertNull(read(front))
        assertNull(read(resume))
        assertNull(read(front, resume.replace("bixby", "focus")))
        assertNull(read(front.replace("43", "31"), resume))
        assertNull(read(front.replace(" 43 0", " 43 8"), resume))
        assertNull(read(front, resume, "1796634066.442 place -1 43 8"))
    }

    @Test fun requiresTheSameUserAndCurrentWakeWindow() {
        assertNull(read(resume.replace("bixby 0", "bixby 10"), front))
        assertNull(read(resume, front.replace("place 0", "place 10")))
        assertNull(read("1796634062.000 place 0 43 0", resume))
        assertNull(read("1796634060.000 place 0 43 0", "1796634060.400 bixby 0 43 -1"))
        assertNull(read("1796634068.000 place 0 43 0", "1796634068.010 bixby 0 43 -1"))
    }
}
