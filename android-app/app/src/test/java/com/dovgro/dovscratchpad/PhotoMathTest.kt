package com.dovgro.dovscratchpad

import com.dovgro.dovscratchpad.data.*
import org.junit.Assert.*
import org.junit.Test

class PhotoMathTest {
    // A 4000x3000 raw (landscape) file. Quarters are named by where they appear on screen.
    private val topLeft = NormRect(0f, 0f, 0.5f, 0.5f)

    @Test fun normalOrientationIsIdentity() {
        assertEquals(PxRect(0, 0, 2000, 1500), rawRect(topLeft, 4000, 3000, 1))
        assertEquals(PxRect(0, 0, 4000, 3000), rawRect(NormRect.WHOLE, 4000, 3000, 1))
    }

    @Test fun rotate90() {
        // Typical portrait shot: stored 4000x3000, displayed 3000x4000 rotated 90 CW.
        // The top-left of the screen is the bottom-left of the raw pixels.
        assertEquals(PxRect(0, 1500, 2000, 1500), rawRect(topLeft, 4000, 3000, 6))
        // The top half of the screen (a wide strip) is the left half of the raw pixels.
        assertEquals(PxRect(0, 0, 2000, 3000), rawRect(NormRect(0f, 0f, 1f, 0.5f), 4000, 3000, 6))
    }

    @Test fun rotate270() {
        // Top-left of the screen is the top-right of the raw pixels.
        assertEquals(PxRect(2000, 0, 2000, 1500), rawRect(topLeft, 4000, 3000, 8))
        assertEquals(PxRect(2000, 0, 2000, 3000), rawRect(NormRect(0f, 0f, 1f, 0.5f), 4000, 3000, 8))
    }

    @Test fun rotate180() {
        assertEquals(PxRect(2000, 1500, 2000, 1500), rawRect(topLeft, 4000, 3000, 3))
    }

    @Test fun flips() {
        assertEquals(PxRect(2000, 0, 2000, 1500), rawRect(topLeft, 4000, 3000, 2))   // mirrored horizontally
        assertEquals(PxRect(0, 1500, 2000, 1500), rawRect(topLeft, 4000, 3000, 4))   // mirrored vertically
    }

    @Test fun transposeAndTransverse() {
        assertEquals(PxRect(0, 0, 2000, 1500), rawRect(topLeft, 4000, 3000, 5))
        assertEquals(PxRect(2000, 1500, 2000, 1500), rawRect(topLeft, 4000, 3000, 7))
    }

    @Test fun wholeImageIsTheWholeRawFileInEveryOrientation() {
        for (o in 1..8) assertEquals("orientation $o", PxRect(0, 0, 4000, 3000), rawRect(NormRect.WHOLE, 4000, 3000, o))
    }

    @Test fun rectsStayInsideAndNonEmpty() {
        val r = rawRect(NormRect(0.999f, 0.999f, 1f, 1f), 4000, 3000, 6)
        assertTrue(r.w >= 1 && r.h >= 1 && r.x + r.w <= 4000 && r.y + r.h <= 3000)
        val z = rawRect(NormRect(0.5f, 0.5f, 0.5f, 0.5f), 100, 100, 1)
        assertTrue(z.w >= 1 && z.h >= 1)
    }

    @Test fun swapsAxesForRotations() {
        assertEquals(listOf(5, 6, 7, 8), (1..8).filter { swapsAxes(it) })
    }

    @Test fun outputSizes() {
        assertEquals(4000 to 3000, outputSize(4000, 3000, Resolution.FULL))
        assertEquals(1600 to 1200, outputSize(4000, 3000, Resolution.MEDIUM))
        assertEquals(800 to 600, outputSize(4000, 3000, Resolution.LOW))
        assertEquals(1200 to 1600, outputSize(3000, 4000, Resolution.MEDIUM))
    }

    @Test fun neverEnlarges() {
        assertEquals(640 to 480, outputSize(640, 480, Resolution.MEDIUM))
        assertEquals(640 to 480, outputSize(640, 480, Resolution.FULL))
    }

    @Test fun fullIsCappedByPixelCount() {
        val (w, h) = outputSize(8000, 6000, Resolution.FULL)      // 48 MP
        assertTrue(w.toLong() * h <= 16_100_000L)
        assertEquals(8000.0 / 6000.0, w.toDouble() / h, 0.01)
    }

    @Test fun wholeDetection() {
        assertTrue(NormRect.WHOLE.isWhole)
        assertFalse(NormRect(0.1f, 0f, 1f, 1f).isWhole)
    }

    @Test fun rotateOrientationComposesWithMatrices() {
        // A rect drawn on the picture turned q quarter turns selects the same raw pixels as that rect
        // turned back (4 - q) quarter turns, drawn on the original orientation.
        val d = NormRect(0.1f, 0.2f, 0.6f, 0.9f)
        for (o in 1..8) for (q in 0..3) {
            var back = d; repeat((4 - q) % 4) { back = back.rotatedCw() }
            assertEquals("o=$o q=$q", rawRect(back, 4000, 3000, o), rawRect(d, 4000, 3000, rotateOrientation(o, q)))
        }
        assertEquals(6, rotateOrientation(1, 1)); assertEquals(3, rotateOrientation(1, 2)); assertEquals(8, rotateOrientation(1, 3))
        for (o in 1..8) assertEquals(o, rotateOrientation(o, 4))
    }

    @Test fun rotatedCrop() {
        assertEquals(NormRect(0.5f, 0f, 1f, 0.5f), NormRect(0f, 0f, 0.5f, 0.5f).rotatedCw())
        val r = NormRect(0.1f, 0.2f, 0.6f, 0.9f)
        var x = r; repeat(4) { x = x.rotatedCw() }
        assertEquals(r.left, x.left, 1e-6f); assertEquals(r.bottom, x.bottom, 1e-6f)
    }
}
