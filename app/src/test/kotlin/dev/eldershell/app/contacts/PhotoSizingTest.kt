package dev.eldershell.app.contacts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoSizingTest {
    @Test
    fun sampleSizeKeepsThePhotoAtLeastTileSized() {
        // 720 x 720 display photo on a 500 x 360 tile: halving would give 360 < 500, so no sampling.
        assertEquals(1, photoSampleSize(720, 720, 500, 360))
        // A 4000 x 3000 camera photo: 1000 x 750 still covers it, 500 x 375 too; 250 would not.
        assertEquals(8, photoSampleSize(4000, 3000, 500, 360))
        // Smaller than the tile (96 px thumbnail): decoded as it is.
        assertEquals(1, photoSampleSize(96, 96, 500, 360))
    }

    @Test
    fun sampledSizeCoversTheTarget() {
        for ((w, h) in listOf(720 to 720, 4000 to 3000, 1080 to 1920, 2000 to 500)) {
            val s = photoSampleSize(w, h, 480, 320)!!
            assertTrue(w / s >= 480 || s == 1)
            assertTrue(h / s >= 320 || s == 1)
            assertTrue("$w x $h sampled $s too far", w / (s * 2) < 480 || h / (s * 2) < 320)
        }
    }

    @Test
    fun longNarrowPhotoIsSampledBelowThePixelCap() {
        // 999 x 8192 on a 500 x 360 tile: halving once would make the width smaller than the tile, but decoding at
        // full size would be 8 MP (33 MB). Sampled until it is below the cap.
        for ((w, h) in listOf(999 to 8192, 1300 to 8192, 8192 to 999, 3000 to 500)) {
            val s = photoSampleSize(w, h, 500, 360)!!
            assertTrue("$w x $h sampled $s", (w / s).toLong() * (h / s) <= MAX_DECODED_PIXELS)
        }
        assertEquals(4, photoSampleSize(999, 8192, 500, 360))
    }

    @Test
    fun unusableOrOversizedImagesAreRejected() {
        assertNull(photoSampleSize(0, 100, 500, 360))
        assertNull(photoSampleSize(-1, -1, 500, 360))
        assertNull(photoSampleSize(100, 100, 0, 360))
        assertNull(photoSampleSize(MAX_PHOTO_SIDE + 1, 10, 500, 360))
        assertNull(photoSampleSize(8000, 8000, 500, 360))
        assertEquals(16, photoSampleSize(8000, 5000, 500, 300))
    }

    @Test
    fun coverCropIsCentredWithTheTileAspect() {
        // Square photo, wide tile: full width, middle band.
        assertEquals(PixelRect(0, 100, 600, 400), coverCrop(600, 600, 300, 200))
        // Wide photo, square tile: full height, middle part.
        assertEquals(PixelRect(200, 0, 600, 600), coverCrop(1000, 600, 100, 100))
        // Same aspect: everything.
        assertEquals(PixelRect(0, 0, 500, 360), coverCrop(500, 360, 500, 360))
        assertNull(coverCrop(0, 10, 10, 10))
        assertNull(coverCrop(10, 10, 10, 0))
    }

    @Test
    fun coverCropStaysInsideTheImage() {
        for ((w, h) in listOf(1 to 1, 1 to 1000, 1000 to 1, 97 to 33)) {
            val r = coverCrop(w, h, 480, 333)!!
            assertTrue(r.left >= 0 && r.top >= 0 && r.width >= 1 && r.height >= 1)
            assertTrue(r.left + r.width <= w && r.top + r.height <= h)
        }
    }

    @Test
    fun cacheKeepsTheMostRecentlyUsed() {
        val cache = BoundedCache<Long, String>(2)
        cache[1] = "a"
        cache[2] = "b"
        // Using 1 makes 2 the eldest.
        assertEquals("a", cache[1])
        cache[3] = "c"
        assertNull(cache[2])
        assertEquals("a", cache[1])
        assertEquals("c", cache[3])
        assertEquals(2, cache.size)
    }
}
