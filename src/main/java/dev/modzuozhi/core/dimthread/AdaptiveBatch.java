package dev.modzuozhi.core.dimthread;

public final class AdaptiveBatch {
    private AdaptiveBatch() {}

    /** Power of two, bounded by the number of physical shard gates. */
    public static int groups(int size, int grain, int limit) {
        if (size <= grain) return 1;
        return Math.min(limit, Integer.highestOneBit((size - 1) / grain) << 1);
    }
}
