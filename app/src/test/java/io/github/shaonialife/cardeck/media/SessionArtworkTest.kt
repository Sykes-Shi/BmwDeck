package io.github.shaonialife.cardeck.media

import org.junit.Assert.*
import org.junit.Test

class SessionArtworkTest {
    private val cache = SessionArtwork<String>()
    private fun owner(title: String, album: String? = null, uri: String? = "content://player/current") =
        ArtworkOwner(PlayerTrackIdentity("session", title, title, "artist"), album, uri)

    @Test fun reusedUriAndDelayedMetadataReplacePreviousSongsImage() {
        val first = cache.sample(owner("A"), 1, 0)!!
        assertTrue(cache.complete(first, "red", false, 1))
        val second = cache.sample(owner("B"), 2, 10)!!
        assertNull(cache.visible)
        assertFalse(cache.complete(second, "red", true, 11))
        assertNull(cache.visible)
        val corrected = cache.sample(owner("B"), 3, 12)!!
        assertTrue(cache.complete(corrected, "blue", false, 13))
        assertEquals("blue", cache.visible)
    }

    @Test fun lateReadsCannotPaintAfterAnotherTrackOrMetadataRevision() {
        val first = cache.sample(owner("A"), 1, 0)!!
        val next = cache.sample(owner("B"), 2, 10)!!
        val newer = cache.sample(owner("B"), 3, 20)!!
        assertFalse(cache.complete(first, "red", false, 21))
        assertFalse(cache.complete(next, "yellow", false, 22))
        assertTrue(cache.complete(newer, "blue", false, 23))
        assertEquals("blue", cache.visible)
    }

    @Test fun verifiedSharedAlbumCanReuseAnIdenticalCover() {
        cache.complete(cache.sample(owner("A", "same album"), 1, 0)!!, "red", false, 1)
        val next = cache.sample(owner("B", "same album"), 2, 10)!!
        assertTrue(cache.complete(next, "red", true, 11))
        assertEquals("red", cache.visible)
        assertNull(cache.sample(owner("B", "same album"), 2, 12))
    }

    @Test fun missingOrReplacedContentCanRecoverWithoutANewCallback() {
        val track = owner("A")
        cache.complete(cache.sample(track, 1, 0)!!, null, false, 1)
        assertNull(cache.sample(track, 1, 500))
        assertTrue(cache.complete(cache.sample(track, 1, 1_001)!!, "red", false, 1_002))
        assertNull(cache.sample(track, 1, 1_003))
        assertTrue(cache.complete(cache.sample(track, 1, 16_002)!!, "blue", false, 16_003))
        assertEquals("blue", cache.visible)
    }
}
