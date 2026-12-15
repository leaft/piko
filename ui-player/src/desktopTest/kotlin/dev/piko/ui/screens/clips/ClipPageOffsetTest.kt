package dev.piko.ui.screens.clips

import kotlin.test.Test
import kotlin.test.assertEquals

class ClipPageOffsetTest {
    @Test fun idlePageIsCenteredAfterResizingWhileSwipesStillTranslate() {
        for (height in listOf(2400, 1080, 2400, 1080)) {
            assertEquals(0f, height * clipPageOffset(3, 3, 0.125f, false))
            assertEquals(height * -0.25f, height * clipPageOffset(3, 3, 0.25f, true))
            assertEquals(height * 0.75f, height * clipPageOffset(4, 3, 0.25f, true))
        }
    }
}
