package com.aznixl.videowall;

import androidx.media3.common.C;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.LoadControl;
import androidx.media3.exoplayer.upstream.DefaultAllocator;

/** Per-player control. A long GOP can consume the byte target before there's any playable time. */
@UnstableApi
final class SliceLoadControl extends DefaultLoadControl {
    private final DefaultAllocator pool;
    private final int target, burstLimit;
    private boolean borrowed;
    volatile int highWater;

    SliceLoadControl(int target, int burstLimit) {
        this(new DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE), target, burstLimit);
    }

    private SliceLoadControl(DefaultAllocator pool, int target, int burstLimit) {
        // Configure identical time thresholds for local and streaming content URIs.
        super(pool, 900, 900, 2600, 2600, 300, 300, 500, 500, target, true, true, 0, false);
        this.pool = pool;
        this.target = target;
        this.burstLimit = burstLimit;
    }

    @Override public boolean shouldContinueLoading(LoadControl.Parameters params) {
        int bytes = pool.getTotalBytesAllocated();
        if (bytes > highWater) highWater = bytes;
        if (borrowed && bytes < target) {
            pool.trim();
            borrowed = false;
        }
        if (bytes >= target) {
            borrowed = true;
            Runtime r = Runtime.getRuntime();
            long headroom = r.maxMemory() - (r.totalMemory() - r.freeMemory());
            // Checked between reads; these are watermarks, not a hard cap on all decoders.
            if (bytes >= burstLimit || headroom < r.maxMemory() / 5) return false;
        }
        // Prioritize time only below 900 ms. Beyond that, the normal byte target still applies.
        return super.shouldContinueLoading(params);
    }
}
