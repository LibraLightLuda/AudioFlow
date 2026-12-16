package app.audioflow

import org.junit.Assert.assertEquals
import org.junit.Test

class VideoQualityTest {
    private val levels = listOf(720, 1080, 360, 2160)

    @Test fun separatedHdOutranksMuxedAndPortraitUsesShortSide() {
        val low = OriginalVideoStreams("360", null, 640, 360, "avc1", 30)
        val hd = OriginalVideoStreams("1080", "audio", 1920, 1080, "avc1", 30)
        val vertical = OriginalVideoStreams("720", "audio", 720, 1280, "vp9", 30)
        assertEquals(listOf(hd, vertical, low), rankedVariants(listOf(low, vertical, hd)))
        assertEquals(720, vertical.resolution)
    }

    @Test fun autoRespectsScreenAndMeteredNetwork() {
        assertEquals(1080, chooseResolution(levels, autoVideoTarget(1080, false)))
        assertEquals(720, chooseResolution(levels, autoVideoTarget(1440, true)))
        assertEquals(360, chooseResolution(levels, autoVideoTarget(280, false)))
        assertEquals(2160, chooseResolution(levels, Int.MAX_VALUE))
        assertEquals(720, chooseResolution(listOf(360, 720), 1080))
    }
}
