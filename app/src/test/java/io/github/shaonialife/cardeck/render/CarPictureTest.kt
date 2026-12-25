package io.github.shaonialife.cardeck.render

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CarPictureTest {
    private val car = "AA:01:02:03:04:05"
    private val other = "AA:01:02:03:04:06"
    private val screen = requireNotNull(PictureScreen.of(car, car, 1920, 960))
    private val geometry = PictureGeometry(screen, ProjectionArea(12, 8, 1880, 840), ProjectionAreaMode.RECEIVER)

    @Test
    fun keysSeparateCarsAndModesAndDoNotPersistHardwareAddress() {
        assertEquals(screen, PictureScreen.of(car.lowercase(), null, 1920, 960))
        assertFalse(screen.key.contains(car))
        assertNotEquals(screen.key, PictureScreen.of(other, other, 1920, 960)?.key)
        assertNotEquals(screen.key, PictureScreen.of(car, car, 1160, 540)?.key)
        assertNull(PictureScreen.of(other, car, 1920, 960))
        assertNull(PictureScreen.of(null, car, 1920, 960))
        assertNull(PictureScreen.of("02:00:00:00:00:00", null, 1920, 960))
        assertNull(PictureScreen.of(car, car, 0, 960))
    }

    @Test
    fun profileAndExplicitModeRemainDistinctAfterRoundTrip() {
        val original = CarPicture(105, 30)
        assertEquals(original, CarPicture.decode(original.encode()))
        assertEquals(geometry.reported, geometry.area(original))
        assertNull(geometry.area(original.changeArea(ProjectionAreaMode.FULL)))
        val reserved = original.changeArea(ProjectionAreaMode.BOTTOM_12_5)
        assertEquals(ProjectionArea(0, 0, 1920, 840), geometry.area(reserved))
        val fit = TouchFit(1.05, -.01, .96, .02)
        val saved = reserved.copy(fps = 60, fit = fit, fitArea = geometry.signature(reserved))
        assertEquals(saved, CarPicture.decode(saved.encode()))
        assertEquals(fit, saved.atGeometry(geometry.signature(reserved)).fit)
        assertNull(saved.atGeometry(geometry.signature(original)).fit)
        assertNull(saved.changeArea(null).fit)
        assertNull(CarPicture.decode("105|25|AUTO|-|-"))
        assertNull(CarPicture.decode("105|30|UNKNOWN|-|-"))
        assertNull(CarPicture.decode("105|30|FULL|full|1.0,0.0,NaN,0.1"))
        assertNull(CarPicture.decode(null))
    }

    @Test
    fun confirmedSnapshotFreezesTheEffectiveAdaptationWithoutChangingTheTrial() {
        val baseline = CarPicture(100, 30)
        val knownGood = baseline.confirmed(ProjectionAreaMode.BOTTOM_16)
        val next = baseline.copy(scale = 110)
        assertNull(baseline.area)
        assertFalse(baseline.geometryMatches(next))
        assertFalse(baseline.geometryMatches(baseline.copy(fps = 60)))
        assertFalse(baseline.geometryMatches(baseline.changeArea(ProjectionAreaMode.FULL)))
        assertEquals(ProjectionAreaMode.BOTTOM_16, geometry.mode(knownGood))
        assertEquals(ProjectionAreaMode.RECEIVER, geometry.mode(baseline))
        assertEquals(knownGood, knownGood.confirmed(ProjectionAreaMode.FULL))
        assertEquals(knownGood, CarPicture.decode(knownGood.encode()))
    }

    @Test
    fun aDialogOpenedForOneConnectionCannotWriteIntoTheNext() {
        val token = Any()
        assertTrue(samePictureOwner(screen, token, screen, token))
        assertTrue(samePictureOwner(screen, null, screen, null))
        assertFalse(samePictureOwner(screen, token, screen, null))
        assertFalse(samePictureOwner(screen, token, screen, Any()))
        assertFalse(samePictureOwner(screen, null, screen.copy(width = 1000), null))
        assertFalse(samePictureOwner(screen, null, screen.copy(car = "another"), null))
    }

    @Test
    fun calibrationUsesVisibleViewportAndRestoresOffsetAndGain() {
        val targets = TouchFit.targets(screen, geometry.reported)
        assertEquals((12 + 1880 * .12) / 1920, targets.first().x, 1e-8)
        assertEquals((8 + 840 * .86) / 960, targets[2].y, 1e-8)
        val raw = targets.map { PicturePoint((it.x - .03) / .96, (it.y + .025) / 1.04) }
        val fit = requireNotNull(TouchFit.estimate(raw, targets))
        val center = fit.corrected(raw.last())
        assertEquals(.96, fit.ax, 1e-8)
        assertEquals(1.04, fit.ay, 1e-8)
        assertEquals(targets.last().x, center.x, 1e-8)
        assertEquals(targets.last().y, center.y, 1e-8)
    }

    @Test
    fun refusesSingularFitsSwappedCornersAndFailedCenterCheck() {
        val points = TouchFit.points
        assertNull(TouchFit.estimate(List(5) { points.first() }, points))
        assertNull(TouchFit.estimate(points.reversed(), points))
        assertNull(TouchFit.estimate(points.take(4), points))
        assertNull(TouchFit.estimate(points.take(4) + PicturePoint(.5, .7), points))
        assertNull(TouchFit.estimate(points.map { it.copy(x = .5 + (it.x - .5) * .5) }, points))
    }

    @Test
    fun samplesOnlyOnMatchingReleaseAndNeverSavesAnExtraMove() {
        val sequence = TargetSequence(TouchFit.points)
        TouchFit.points.forEachIndexed { index, point ->
            sequence.touch(1, point, true)
            sequence.touch(1, PicturePoint(.1, .1), true)
            sequence.touch(0, point, false)
            assertEquals(index, sequence.index)
            assertNull(sequence.fit)
            sequence.touch(1, PicturePoint(0.0, 0.0), false)
            sequence.touch(1, point, false)
        }
        assertTrue(sequence.done)
        assertEquals(1.0, requireNotNull(sequence.fit).ax, 1e-8)
    }
}
