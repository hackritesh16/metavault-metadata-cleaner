package com.metavault.cleaner

import org.junit.Assert.assertEquals
import org.junit.Test

class PageTransitionTest {
    @Test fun goingDeeperSlidesForward() = assertEquals(1, depthDirection(0, 1))
    @Test fun goingBackSlidesInReverse() = assertEquals(-1, depthDirection(3, 1))
    @Test fun sameDepthHasNoDirection() = assertEquals(0, depthDirection(2, 2))
    @Test fun bigJumpsStayWithinOneStep() {
        assertEquals(1, depthDirection(0, 3))
        assertEquals(-1, depthDirection(3, 0))
    }
}
