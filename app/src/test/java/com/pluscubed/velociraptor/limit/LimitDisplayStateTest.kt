package com.pluscubed.velociraptor.limit

import org.junit.Assert.*
import org.junit.Test

class LimitDisplayStateTest {
    @Test fun startupUnknownIsImmediate() {
        val state = LimitDisplayState()
        state.accept(-1, 0L)
        assertEquals(-1, state.displayedLimit)
        assertNull(state.expiresAtMs)
    }

    @Test fun sameLimitAcrossShortGapNeverBlinks() {
        val state = LimitDisplayState()
        state.accept(130, 0L)
        state.accept(-1, 500L)
        assertEquals(130, state.displayedLimit)
        state.accept(130, 1000L)
        assertEquals(130, state.displayedLimit)
        assertEquals(6000L, state.expiresAtMs ?: -1L)
        assertFalse(state.expire(3500L))
    }

    @Test fun aNewKnownLimitImmediatelyCancelsGrace() {
        val state = LimitDisplayState()
        state.accept(50, 0L)
        state.accept(-1, 500L)
        state.accept(20, 750L)
        assertEquals(20, state.displayedLimit)
        assertFalse(state.expire(3500L))
    }

    @Test fun directKnownToKnownSwitchIsImmediate() {
        val state = LimitDisplayState()
        state.accept(90, 0L)
        state.accept(60, 500L)
        assertEquals(60, state.displayedLimit)
        state.accept(110, 700L)
        assertEquals(110, state.displayedLimit)
    }

    @Test fun repeatedUnknownNeverExtendsFirstDeadline() {
        val state = LimitDisplayState()
        state.accept(50, 0L)
        state.accept(-1, 500L)
        state.accept(-1, 1000L)
        state.accept(0, 3499L)
        assertEquals(50, state.displayedLimit)
        assertEquals(3500L, state.expiresAtMs ?: -1L)
        assertTrue(state.expire(3500L))
        assertEquals(-1, state.displayedLimit)
        state.accept(-1, 3600L)
        assertNull(state.expiresAtMs)
    }

    @Test fun stalledGpsExpiresEvenWithoutAnUnknownResult() {
        val state = LimitDisplayState()
        state.accept(90, 100L)
        assertFalse(state.expire(5099L))
        assertTrue(state.expire(5100L))
        assertEquals(-1, state.displayedLimit)
    }

    @Test fun graceCannotExtendStaleLimitPastFiveSeconds() {
        val state = LimitDisplayState()
        state.accept(130, 0L)
        state.accept(-1, 4500L)
        assertEquals(5000L, state.expiresAtMs ?: -1L)
        assertTrue(state.expire(5000L))
    }

    @Test fun resetDiscardsGraceAndLastKnownLimit() {
        val state = LimitDisplayState()
        state.accept(50, 0L)
        state.accept(-1, 500L)
        state.reset()
        assertEquals(-1, state.displayedLimit)
        assertNull(state.expiresAtMs)
    }
}
