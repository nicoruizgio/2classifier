package com.screen.classifier.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CollapsibleHeaderScrollStateTest {

    @Test
    fun scrollsDownPastThreshold_collapsesHeader() {
        val state = CollapsibleHeaderScrollState(collapseThresholdPx = 100f)
        assertFalse(state.isCollapsed)

        // Small scroll below threshold keeps header expanded
        state.onPostScroll(
            consumedY = -60f,
            availableY = 0f,
            firstVisibleItemIndex = 0,
            firstVisibleItemScrollOffset = 60,
        )
        assertFalse(state.isCollapsed)

        // Crossing threshold collapses header
        state.onPostScroll(
            consumedY = -50f,
            availableY = 0f,
            firstVisibleItemIndex = 0,
            firstVisibleItemScrollOffset = 110,
        )
        assertTrue(state.isCollapsed)
    }

    @Test
    fun minorUpwardScrollMidList_keepsHeaderCollapsed_untilReachingTop() {
        val state = CollapsibleHeaderScrollState(
            collapseThresholdPx = 100f,
            initialCollapsed = true,
        )

        // Nudging up mid-list does not re-expand
        state.onPostScroll(
            consumedY = 40f,
            availableY = 0f,
            firstVisibleItemIndex = 4,
            firstVisibleItemScrollOffset = 120,
        )
        assertTrue(state.isCollapsed)

        // Reaching index 0 with non-zero offset still stays collapsed
        state.onPostScroll(
            consumedY = 40f,
            availableY = 0f,
            firstVisibleItemIndex = 0,
            firstVisibleItemScrollOffset = 10,
        )
        assertTrue(state.isCollapsed)

        // Reaching exact top re-expands
        state.onPostScroll(
            consumedY = 10f,
            availableY = 0f,
            firstVisibleItemIndex = 0,
            firstVisibleItemScrollOffset = 0,
        )
        assertFalse(state.isCollapsed)
    }

    @Test
    fun manualExpandMidList_recollapsesOnResumedDownwardScroll() {
        val state = CollapsibleHeaderScrollState(
            collapseThresholdPx = 100f,
            initialCollapsed = true,
        )

        // User taps slim header mid-list to expand
        state.toggleCollapsed()
        assertFalse(state.isCollapsed)

        // Small downward scroll does not immediately collapse
        state.onPostScroll(
            consumedY = -40f,
            availableY = 0f,
            firstVisibleItemIndex = 5,
            firstVisibleItemScrollOffset = 40,
        )
        assertFalse(state.isCollapsed)

        // Resuming downward scroll past threshold collapses again
        state.onPostScroll(
            consumedY = -70f,
            availableY = 0f,
            firstVisibleItemIndex = 5,
            firstVisibleItemScrollOffset = 110,
        )
        assertTrue(state.isCollapsed)
    }

    @Test
    fun manualCollapseAtTop_expandsOnToggleOrTopOverscroll() {
        val state = CollapsibleHeaderScrollState(collapseThresholdPx = 100f)

        state.toggleCollapsed()
        assertTrue(state.isCollapsed)

        // Pulling down at the top (overscroll) re-expands
        state.onPostScroll(
            consumedY = 0f,
            availableY = 12f,
            firstVisibleItemIndex = 0,
            firstVisibleItemScrollOffset = 0,
        )
        assertFalse(state.isCollapsed)
    }

    @Test
    fun syncToScrollPosition_matchesActiveTabPosition() {
        val state = CollapsibleHeaderScrollState(collapseThresholdPx = 100f)

        // Switching to a scrolled-down tab collapses header
        state.syncToScrollPosition(firstVisibleItemIndex = 3, firstVisibleItemScrollOffset = 20)
        assertTrue(state.isCollapsed)

        // Switching to a tab at the top expands header
        state.syncToScrollPosition(firstVisibleItemIndex = 0, firstVisibleItemScrollOffset = 0)
        assertFalse(state.isCollapsed)
    }
}
