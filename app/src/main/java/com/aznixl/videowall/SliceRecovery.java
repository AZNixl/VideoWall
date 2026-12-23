package com.aznixl.videowall;

/** A retry budget applies to one failure episode, not to the lifetime of a window. UI thread only. */
final class SliceRecovery {
    private static final long[] BACKOFF_MS = {750, 2250, 5500};
    private static final long STABLE_MS = 5000;
    private static final long STALL_MS = 9000;
    private static final long NO_LOAD_MS = 2250;
    boolean broken;
    boolean retryable;
    boolean trySync;
    int attempts;
    long target;
    long due;
    private long stableSince, idleSince, idleEnd, noLoadSince, previousPos = -1;

    static long clamp(long length, long pos) {
        return Math.max(0, Math.min(length - 200, pos));
    }

    static long relative(long length, int progress) {
        return clamp(length, length * progress / 10000L);
    }

    void resetSample() {
        stableSince = idleSince = noLoadSince = 0;
        previousPos = -1;
    }

    // Visiting a failed slot during an explicit scrub must not silently skip it.
    void userSeek(long pos, long now) {
        resetSample();
        if (target != pos || !broken) attempts = 0;
        target = pos;
        trySync = false;
        if (broken && retryable && attempts < BACKOFF_MS.length) due = now;
    }

    void manual(long now) {
        if (!broken || due != 0) return;
        attempts = 0;
        due = now;
    }

    void fail(long now, long pos, boolean transientError, boolean stall) {
        if (broken) return;
        // A failed reload can report position zero. Preserve the original anchor across retries.
        if (attempts == 0) target = pos;
        broken = true;
        resetSample();
        retryable = transientError;
        trySync = stall;
        due = retryable && attempts < BACKOFF_MS.length ? now + BACKOFF_MS[attempts] : 0;
    }

    boolean pending(long now) {
        return broken && due != 0 && now >= due;
    }

    void begin() {
        attempts++;
        broken = false;
        due = 0;
        resetSample();
    }

    // A transient READY during startup isn't a recovery. Require continued playout and frames.
    boolean healthy(long now, long pos, boolean freshFrame) {
        idleSince = noLoadSince = 0;
        if (attempts == 0) return false;
        if (!freshFrame || pos == previousPos) stableSince = 0;
        else if (stableSince == 0) stableSince = now;
        previousPos = pos;
        if (stableSince == 0 || now - stableSince < STABLE_MS) return false;
        attempts = 0;
        trySync = false;
        resetSample();
        return true;
    }

    boolean stalled(long now, long bufferedEnd, boolean emptyAndNotLoading) {
        stableSince = 0;
        if (idleSince == 0 || bufferedEnd != idleEnd) {
            idleSince = now;
            idleEnd = bufferedEnd;
            noLoadSince = 0;
        }
        if (!emptyAndNotLoading) noLoadSince = 0;
        else if (noLoadSince == 0) noLoadSince = now;
        return (noLoadSince != 0 && now - noLoadSince >= NO_LOAD_MS) || now - idleSince >= STALL_MS;
    }

    static int next(SliceRecovery[] slots, int cursor, long now) {
        for (int j = 0; j < slots.length; j++) {
            int i = (cursor + j) % slots.length;
            if (slots[i].pending(now)) return i;
        }
        return -1;
    }
}
