package com.pluscubed.velociraptor.limit;

/** UI-only overspeed state. The limit must be the same snapshot used for the sign. */
final class DisplaySpeedWarning {
    private static final long BEEP_DELAY_MS = 2000L;
    private long startedAt = -1L;
    private boolean beeped;
    private boolean speeding;

    boolean isSpeeding() {
        return speeding;
    }

    void reset() {
        startedAt = -1L;
        beeped = false;
        speeding = false;
    }

    /** Returns true once per continuously speeding episode, after the original delay. */
    boolean update(int displayedLimitKmh, int speedKmh, int percent, int constant,
                   boolean cumulative, boolean beepEnabled, long nowMs) {
        if (displayedLimitKmh <= 0 || speedKmh < 0) {
            reset();
            return false;
        }

        // Preserve the existing tolerance formula and integer rounding.
        int percentLimit = (int) (displayedLimitKmh * (1f + percent / 100f));
        int threshold = cumulative ? percentLimit + constant
                : Math.min(percentLimit, displayedLimitKmh + constant);

        if (speedKmh <= threshold) {
            reset();
            return false;
        }

        speeding = true;
        if (startedAt < 0L) startedAt = nowMs;
        if (!beeped && beepEnabled && nowMs - startedAt > BEEP_DELAY_MS) {
            beeped = true;
            return true;
        }
        return false;
    }
}
