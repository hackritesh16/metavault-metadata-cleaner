package com.metavault.cleaner

import org.junit.Assert.assertEquals
import org.junit.Test

class SwipeNavigationTest {
    @Test fun leftSwipeOpensNextTab() {
        assertEquals(2, nextSwipeTabIndex(1, -180f, 400f, false, 5))
    }
    @Test fun rightSwipeOpensPreviousTab() {
        assertEquals(0, nextSwipeTabIndex(1, 180f, 400f, false, 5))
    }
    @Test fun shortDragDoesNotChangePage() {
        assertEquals(2, nextSwipeTabIndex(2, -50f, 400f, false, 5))
    }
    @Test fun edgeSwipesStayOnFirstAndLastTabs() {
        assertEquals(0, nextSwipeTabIndex(0, 180f, 400f, false, 5))
        assertEquals(4, nextSwipeTabIndex(4, -180f, 400f, false, 5))
    }
    @Test fun rtlDirectionIsReversed() {
        assertEquals(0, nextSwipeTabIndex(1, -180f, 400f, true, 5))
        assertEquals(2, nextSwipeTabIndex(1, 180f, 400f, true, 5))
    }
    @Test fun invalidSizeOrIndexKeepsCurrentPosition() {
        assertEquals(3, nextSwipeTabIndex(3, -200f, 0f, false, 5))
        assertEquals(3, nextSwipeTabIndex(3, Float.NaN, 400f, false, 5))
    }
}
