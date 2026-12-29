package com.pluscubed.velociraptor.can;

/** Receive-only snapshot of the displayed TSR result. No USB or TX dependencies. */
public final class TsrDisplayState {
    // Measured frame cadence ~500 ms; this is transport freshness, NOT sign expiry.
    static final long STALE_MS = 2000L;

    private static final class Sample {
        final int kmh;
        final long receivedAtMs;

        Sample(int kmh, long receivedAtMs) {
            this.kmh = kmh;
            this.receivedAtMs = receivedAtMs;
        }
    }

    private volatile Sample latest;

    void acceptRaw(int raw, long nowMs) {
        latest = new Sample(decode(raw), nowMs);
    }

    int speedAt(long nowMs) {
        Sample sample = latest;
        if (sample == null || nowMs < sample.receivedAtMs
                || nowMs - sample.receivedAtMs >= STALE_MS) return 0;
        return sample.kmh;
    }

    static int decode(int raw) {
        // FF means unknown. Reject implausible values instead of displaying 254.
        // Supported sign values: 5..140 km/h, in 5 km/h increments.
        if (raw == 0xFF) return 0;
        int speed = raw - 1;
        return speed >= 5 && speed <= 140 && speed % 5 == 0 ? speed : 0;
    }

    /** Presentation only. Never use this result as an input to a CAN sender. */
    public static int selectDisplayLimit(boolean enabled, int tsrKmh, int offlineKmh) {
        return enabled && tsrKmh > 0 ? tsrKmh : offlineKmh;
    }
}
