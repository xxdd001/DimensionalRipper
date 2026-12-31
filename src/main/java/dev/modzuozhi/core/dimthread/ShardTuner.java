package dev.modzuozhi.core.dimthread;

/** One producer per dimension and stage. Only completed batches update the controller. */
final class ShardTuner {
    static final boolean ENABLED = !Boolean.getBoolean("dimensionalripper.fixedShards");
    private static final long TARGET_NS = 250_000L;
    private long unitNs;
    private int samples, shift, votes;

    int groups(int size, int base) {
        if (!ENABLED || base <= 1 || shift == 0) return base;
        int max = Math.min(ShardGate.SHARDS, Integer.highestOneBit(size));
        int tuned = shift < 0 ? Math.max(2, base >> -shift) : Math.min(max, base << shift);
        return tuned;
    }

    // Filter out single stalls and queue waiting. Move one power of two at a time,
    // with separate thresholds and three confirmations before each change.
    void observe(int size, int planned, int actual, long elapsed, long peak) {
        if (!ENABLED || size <= 0 || actual <= 1 || elapsed <= 0) return;
        long sample = Math.min(5_000_000L, Math.max(1, elapsed / size));
        unitNs = samples == 0 ? sample : (unitNs * 3 + sample) / 4;
        if (samples < 4) { samples++; return; }
        long cost = unitNs * size / planned;
        int direction = 0;
        if (cost > TARGET_NS * 2 && shift < 2 && planned < ShardGate.SHARDS
                && planned * 2 <= size && actual == planned) {
            direction = 1;
        } else if (cost < TARGET_NS / 2 && peak < TARGET_NS && planned > 2 && shift > -3) {
            direction = -1;
        }
        votes = direction == 0 ? 0 : Integer.signum(votes) == direction ? votes + direction : direction;
        if (Math.abs(votes) >= 3) {
            shift += direction;
            votes = 0;
            PerfStats p = PerfStats.current();
            if (p != null) {
                if (direction > 0) p.grows.increment();
                else p.shrinks.increment();
            }
        }
    }
}
