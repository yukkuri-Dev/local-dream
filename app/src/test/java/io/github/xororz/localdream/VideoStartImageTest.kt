package io.github.xororz.localdream

import androidx.compose.ui.unit.IntRect
import io.github.xororz.localdream.data.VideoModel
import io.github.xororz.localdream.ui.screens.fitCrop
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoStartImageTest {
    @Test
    fun keepsThePickedPartForTheSameShape() {
        // 1280x704 out of a 4000x3000 photo
        assertEquals(IntRect(0, 400, 4000, 2600), fitCrop(IntRect(0, 400, 4000, 2600), 4000, 3000, 1280, 704))
        assertEquals(IntRect(1000, 500, 2280, 1204), fitCrop(IntRect(1000, 500, 2280, 1204), 4000, 3000, 640, 352))
    }

    @Test
    fun followsTheSizeInsideThePicture() {
        val picked = IntRect(0, 400, 4000, 2600)
        for (w in VideoModel.sizes) {
            for (h in VideoModel.sizes) {
                val r = fitCrop(picked, 4000, 3000, w, h)
                assertTrue("$w x $h: $r", r.left >= 0 && r.top >= 0 && r.right <= 4000 && r.bottom <= 3000)
                // The shape is right to a pixel.
                assertTrue("$w x $h: $r", abs(r.width - r.height * w.toDouble() / h) <= 0.5 + 0.5 * w / h)
            }
        }
        // Width and height swapped
        assertEquals(IntRect(1175, 0, 2825, 3000), fitCrop(picked, 4000, 3000, 704, 1280))
    }

    @Test
    fun staysAroundTheSameCentre() {
        assertEquals(IntRect(500, 500, 1500, 1500), fitCrop(IntRect(0, 750, 2000, 1250), 4000, 3000, 512, 512))
    }

    @Test
    fun survivesRoundingOfTheCropScreen() {
        // The crop screen can be off by a pixel or two.
        val r = fitCrop(IntRect(-1, -2, 1281, 705), 1280, 720, 1280, 704)
        assertEquals(IntRect(0, 0, 1280, 704), r)
        assertEquals(IntRect(0, 0, 1, 1), fitCrop(IntRect(0, 0, 0, 0), 1, 1, 256, 256))
    }

    @Test
    fun onlyWanTakesAPicture() {
        assertTrue(VideoModel.FASTWAN.supportsImage)
        assertTrue(VideoModel.WAN_TURBO.supportsImage)
        assertEquals(false, VideoModel.FASTH3.supportsImage)
    }
}
