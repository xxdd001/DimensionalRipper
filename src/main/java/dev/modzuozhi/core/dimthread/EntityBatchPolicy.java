package dev.modzuozhi.core.dimthread;

/** Per dimension, owner only. Compare different ticks, never replay entity actions. */
final class EntityBatchPolicy {
    static final boolean ENABLED = !Boolean.getBoolean("dimensionalripper.disableAdaptiveEntities");
    static final int LIMIT = 128;
    private static final long SLOW = 1_500_000L;
    private final long[] direct = new long[3], parallel = new long[3];
    private int anchor, trials, hold;
    private boolean preferDirect;

    void reset() {
        anchor = trials = hold = 0;
        preferDirect = false;
    }

    boolean chooseDirect(int size) {
        if (Math.abs(size - anchor) * 4 > anchor) {
            reset();
            anchor = size;
        }
        return hold > 0 ? preferDirect : (trials & 1) != 0;
    }

    void observe(int size, boolean serial, long elapsed) {
        // A slow worker probe may be queue contention. It cannot disqualify a proven
        // direct path. A slow direct tick, or a heavy untested workload, backs off.
        if (elapsed >= SLOW && (serial || !preferDirect)) {
            preferDirect = false;
            hold = 64;
            trials = 0;
            return;
        }
        if (hold > 0) {
            hold--;
            return;
        }
        (serial ? direct : parallel)[trials / 2] = Math.max(1L, Math.min(elapsed, SLOW) / size);
        if (++trials < 6) return;
        long a = median(direct), b = median(parallel);
        if (a * 100 < b * 85) preferDirect = true;
        else if (b * 100 < a * 85) preferDirect = false;
        hold = 96;
        trials = 0;
    }

    private static long median(long[] x) {
        return Math.max(Math.min(x[0], x[1]), Math.min(Math.max(x[0], x[1]), x[2]));
    }
}
