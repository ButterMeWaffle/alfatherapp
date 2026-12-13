package app.hermesandroid.chat

import org.junit.Assert.assertEquals
import org.junit.Test

class ShrinkSizeTest {
    @Test fun cameraShotShrinksToTheLongSide() {
        assertEquals(2048 to 1536, shrinkSize(4080, 3060))
        assertEquals(1536 to 2048, shrinkSize(3060, 4080))
    }

    @Test fun smallImagesAreNeverScaledUp() {
        assertEquals(1200 to 900, shrinkSize(1200, 900))
        assertEquals(2048 to 2048, shrinkSize(2048, 2048))
    }

    @Test fun extremeAspectKeepsAtLeastOnePixel() {
        assertEquals(2048 to 1, shrinkSize(20000, 2))
    }

    @Test fun unknownSizeIsLeftAlone() {
        assertEquals(0 to 0, shrinkSize(0, 0))
    }
}
