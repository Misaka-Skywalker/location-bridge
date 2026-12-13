package org.locationbridge.source;

/** Deadline for the Termux-owned socket, guarded by the service's lifecycle lock. */
final class BridgeServiceLease {
    private static final long LEASE_MILLIS = 15_000;
    private enum State { CLOSED, MANUAL, STARTING, ACTIVE }

    private State state = State.CLOSED;
    private long deadlineMillis;

    void start(long startupDeadlineMillis) {
        if (startupDeadlineMillis == 0) {
            state = State.MANUAL;
            deadlineMillis = 0;
        } else if (state != State.MANUAL) {
            if (state == State.CLOSED) state = State.STARTING;
            deadlineMillis = Math.max(deadlineMillis, startupDeadlineMillis);
        }
    }

    boolean activate(long nowMillis) {
        if (state == State.CLOSED || expired(nowMillis)) return false;
        if (state == State.STARTING) {
            state = State.ACTIVE;
            deadlineMillis = nowMillis + LEASE_MILLIS;
        }
        return true;
    }

    boolean poll(long nowMillis) {
        if (state == State.CLOSED || expired(nowMillis)) return false;
        if (state == State.ACTIVE) deadlineMillis = nowMillis + LEASE_MILLIS;
        return true;
    }

    boolean expired(long nowMillis) { return deadlineMillis != 0 && nowMillis >= deadlineMillis; }
    long deadlineMillis() { return deadlineMillis; }

    void clear() {
        state = State.CLOSED;
        deadlineMillis = 0;
    }
}
