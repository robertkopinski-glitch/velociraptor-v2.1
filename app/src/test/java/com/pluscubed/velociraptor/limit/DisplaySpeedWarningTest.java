package com.pluscubed.velociraptor.limit;

import org.junit.Test;
import static org.junit.Assert.*;

public class DisplaySpeedWarningTest {
    @Test public void lowerDisplayedLimitImmediatelyTurnsRedAndBeepsOnceAfterDelay() {
        DisplaySpeedWarning state = new DisplaySpeedWarning();
        assertFalse(state.update(70, 55, 0, 0, true, true, 0));
        assertFalse(state.isSpeeding());
        assertFalse(state.update(40, 55, 0, 0, true, true, 500));
        assertTrue(state.isSpeeding());
        assertFalse(state.update(40, 55, 0, 0, true, true, 2500));
        assertTrue(state.update(40, 55, 0, 0, true, true, 2501));
        assertFalse(state.update(40, 55, 0, 0, true, true, 5000));
        assertFalse(state.update(70, 55, 0, 0, true, true, 5100));
        assertFalse(state.isSpeeding());
    }

    @Test public void unknownLimitOrStaleSpeedClearsWarningAndTimer() {
        DisplaySpeedWarning state = new DisplaySpeedWarning();
        state.update(30, 50, 0, 0, true, true, 100);
        assertFalse(state.update(-1, 50, 0, 0, true, true, 200));
        assertFalse(state.isSpeeding());
        assertFalse(state.update(30, -1, 0, 0, true, true, 2500));
        assertFalse(state.isSpeeding());
        assertFalse(state.update(30, 50, 0, 0, true, true, 3000));
        assertTrue(state.isSpeeding());
        assertFalse(state.update(30, 50, 0, 0, true, true, 4000));
        assertTrue(state.update(30, 50, 0, 0, true, true, 5001));
    }

    @Test public void existingToleranceAndMuteArePreserved() {
        DisplaySpeedWarning state = new DisplaySpeedWarning();
        assertFalse(state.update(50, 57, 10, 2, true, false, 0));
        assertFalse(state.isSpeeding());
        assertFalse(state.update(50, 53, 10, 2, false, false, 100));
        assertTrue(state.isSpeeding());
        assertFalse(state.update(50, 53, 10, 2, false, false, 5000));
        assertTrue(state.isSpeeding());
    }
}
