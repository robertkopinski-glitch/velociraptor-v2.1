package com.pluscubed.velociraptor.limit

/**
 * Display-only grace for transient unknown road matches. All timestamps use
 * the monotonic elapsed realtime clock. A known result replaces the old value
 * immediately; repeated unknown results cannot extend the first deadline.
 */
internal class LimitDisplayState {
    var displayedLimit: Int = -1
        private set
    var expiresAtMs: Long? = null
        private set
    private var unknownPending = false

    fun accept(limit: Int, nowMs: Long) {
        expire(nowMs)
        if (limit > 0) {
            displayedLimit = limit
            unknownPending = false
            // Do not keep showing the last limit indefinitely if GPS or lookups stop.
            expiresAtMs = nowMs + STALE_RESULT_MS
        } else if (displayedLimit > 0 && !unknownPending) {
            unknownPending = true
            expiresAtMs = minOf(expiresAtMs ?: Long.MAX_VALUE, nowMs + UNKNOWN_GRACE_MS)
        }
    }

    fun expire(nowMs: Long): Boolean {
        val deadline = expiresAtMs ?: return false
        if (nowMs < deadline) return false
        reset()
        return true
    }

    fun reset() {
        displayedLimit = -1
        expiresAtMs = null
        unknownPending = false
    }

    companion object {
        const val UNKNOWN_GRACE_MS = 3000L
        const val STALE_RESULT_MS = 5000L
    }
}
