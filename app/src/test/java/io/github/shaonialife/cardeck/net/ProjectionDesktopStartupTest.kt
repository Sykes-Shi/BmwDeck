package io.github.shaonialife.cardeck.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectionDesktopStartupTest {
    @Test
    fun idc23ResetInInitialModesStopsHidAndMainSetupAndCannotRearmAtRecord() {
        val startup = ProjectionDesktopStartup(watchBeforeRecord = true)
        assertTrue(startup.canContinueAt("initial_modes"))
        startup.onEventReaderExit("connection_reset", locallyClosed = false)
        assertFalse(startup.canContinueAt("hid_input_mode"))
        assertFalse(startup.canContinueAt("main_screen_setup"))
        startup.beginRecord()
        assertFalse(startup.canContinueAt("main_record"))
        assertFalse(startup.finishAttach())
        assertEquals("hid_input_mode", startup.firstSkippedStage)
    }

    @Test
    fun idc23ResetInsideDisplaySetupPreventsLaunchingActivities() {
        val startup = ProjectionDesktopStartup(watchBeforeRecord = true)
        startup.beginRecord()
        assertTrue(startup.canContinueAt("display_surfaces"))
        startup.onEventReaderExit("connection_reset", locallyClosed = false)
        assertFalse(startup.canContinueAt("trusted_display"))
        assertFalse(startup.canContinueAt("dock_activity"))
        assertFalse(startup.canContinueAt("grid_activity"))
        assertFalse(startup.finishAttach())
        assertEquals("trusted_display", startup.firstSkippedStage)
    }

    @Test
    fun idc23LocalCloseAndNonResetDoNotAbortOrMarkLaterHealthyConnection() {
        val startup = ProjectionDesktopStartup(watchBeforeRecord = true)
        startup.onEventReaderExit("connection_reset", locallyClosed = true)
        startup.onEventReaderExit("eof", locallyClosed = false)
        assertTrue(startup.canContinueAt("main_screen_setup"))
        startup.beginRecord()
        assertTrue(startup.canContinueAt("grid_activity"))
        assertTrue(startup.finishAttach())
        startup.onEventReaderExit("connection_reset", locallyClosed = false)
        assertFalse(startup.wasReset)
        assertNull(startup.firstSkippedStage)
    }

    @Test
    fun remoteResetDuringRecordPreventsDesktopStartup() {
        val startup = ProjectionDesktopStartup()
        startup.beginRecord()
        startup.onEventReaderExit("connection_reset", locallyClosed = false)

        assertTrue(startup.wasReset)
        assertFalse(startup.finishAttach())
    }

    @Test
    fun remoteResetDuringAttachPreventsPublishingDesktopReady() {
        val startup = ProjectionDesktopStartup()
        startup.beginRecord()
        assertFalse(startup.wasReset)

        startup.onEventReaderExit("connection_reset", locallyClosed = false)

        assertFalse(startup.finishAttach())
        assertTrue(startup.wasReset)
    }

    @Test
    fun completedAttachIgnoresLaterReset() {
        val startup = ProjectionDesktopStartup()
        startup.beginRecord()
        assertTrue(startup.finishAttach())

        startup.onEventReaderExit("connection_reset", locallyClosed = false)

        assertFalse(startup.wasReset)
    }

    @Test
    fun resetOutsideRecordWindowAndNonRemoteResetKeepExistingStartup() {
        val startup = ProjectionDesktopStartup()
        startup.onEventReaderExit("connection_reset", locallyClosed = false)
        startup.beginRecord()
        startup.onEventReaderExit("connection_reset", locallyClosed = true)
        startup.onEventReaderExit("eof", locallyClosed = false)
        startup.onEventReaderExit("io_error", locallyClosed = false)

        assertTrue(startup.finishAttach())
        assertFalse(startup.wasReset)
    }

    @Test
    fun previousClientCannotMarkReplacementStartupFailed() {
        val oldStartup = ProjectionDesktopStartup().apply { beginRecord() }
        val newStartup = ProjectionDesktopStartup().apply { beginRecord() }
        oldStartup.onEventReaderExit("connection_reset", locallyClosed = false)

        assertTrue(oldStartup.wasReset)
        assertFalse(newStartup.wasReset)
        assertTrue(newStartup.finishAttach())
    }
}
