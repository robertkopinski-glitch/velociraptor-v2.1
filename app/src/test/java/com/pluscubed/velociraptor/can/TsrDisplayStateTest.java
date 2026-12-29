package com.pluscubed.velociraptor.can;

import org.junit.Test;
import static org.junit.Assert.assertEquals;

public class TsrDisplayStateTest {
    @Test public void decodesMeasuredValuesAndUnknown() {
        for (int kmh = 5; kmh <= 140; kmh += 5) {
            assertEquals(kmh, TsrDisplayState.decode(kmh + 1));
        }
        for (int raw : new int[]{0, 1, 2, 0xFF, 0xFE, 0xFC, 0x20, 0x90}) {
            assertEquals(0, TsrDisplayState.decode(raw));
        }
    }

    @Test public void repeatedFramesRefreshTransportTimeoutEvenWhileStopped() {
        TsrDisplayState state = new TsrDisplayState();
        assertEquals(0, state.speedAt(0));
        for (long t = 0; t <= 300000; t += 500) {
            state.acceptRaw(41, t);
            assertEquals(40, state.speedAt(t + 499));
        }
        assertEquals(40, state.speedAt(301999));
        assertEquals(0, state.speedAt(302000));
    }

    @Test public void explicitUnknownClearsImmediatelyAndNewSignalRecovers() {
        TsrDisplayState state = new TsrDisplayState();
        state.acceptRaw(51, 1000);
        state.acceptRaw(0xFF, 1500);
        assertEquals(0, state.speedAt(1500));
        state.acceptRaw(31, 2000);
        assertEquals(30, state.speedAt(2000));
        assertEquals(0, new TsrDisplayState().speedAt(2000));
    }

    @Test public void displaySelectionDoesNotModifyOfflineLimit() {
        assertEquals(40, TsrDisplayState.selectDisplayLimit(true, 40, 70));
        assertEquals(70, TsrDisplayState.selectDisplayLimit(false, 40, 70));
        assertEquals(70, TsrDisplayState.selectDisplayLimit(true, 0, 70));
        assertEquals(-1, TsrDisplayState.selectDisplayLimit(true, 0, -1));
        assertEquals(30, TsrDisplayState.selectDisplayLimit(true, 30, -1));
    }
}
