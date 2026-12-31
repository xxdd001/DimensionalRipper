package dev.modzuozhi.core.dimthread;

import java.util.Arrays;
import java.util.List;
import net.minecraft.world.entity.LivingEntity;

/** 仅在 doTick 的局部候选列表上工作。距离只采一次，工作数组不会进入 Brain。 */
public final class SensorSort {
    private static final ThreadLocal<SensorSort> LOCAL = ThreadLocal.withInitial(SensorSort::new);
    private boolean busy;
    private LivingEntity[] refs = new LivingEntity[0];
    private long[] keys;
    private int[] order, temp;
    private int[] bins;

    private SensorSort() {}

    public static void sort(Object sensor, LivingEntity anchor, List<LivingEntity> list) {
        int n = list.size();
        if (n < 2) return;
        SensorSort s = n > 16384 ? new SensorSort() : LOCAL.get();
        if (s.busy) s = new SensorSort();
        if (s.refs.length < n) {
            int cap = n > 16384 ? n : Math.max(32, Integer.highestOneBit(n - 1) << 1);
            s.keys = new long[cap];
            s.order = new int[cap];
            s.temp = new int[cap];
            s.refs = new LivingEntity[cap];
        }
        PerfStats p = PerfStats.current();
        PerfStats.Stages stage = p == null ? null : p.stages(anchor.level().dimension());
        if (p != null) p.enter(sensor);
        long started = stage == null ? 0 : System.nanoTime();
        s.busy = true;
        try {
            s.apply(anchor, list, n);
        } finally {
            Arrays.fill(s.refs, 0, n, null);
            s.busy = false;
            if (stage != null) {
                stage.sensorNs.add(System.nanoTime()-started);
                stage.sensorCalls.increment();
                stage.candidates.add(n);
                p.leave(sensor);
            }
        }
    }

    private void apply(LivingEntity anchor, List<LivingEntity> list, int n) {
        boolean sorted = true;
        long varying = 0, prev = Long.MIN_VALUE;
        for (int i = 0; i < n; i++) {
            LivingEntity other = refs[i] = list.get(i);
            long bits = Double.doubleToLongBits(other.distanceToSqr(anchor));
            // 有符号长整型比较与 Double.compare 一致，包括 -0、无穷和 NaN。
            long key = bits ^ ((bits >> 63) & Long.MAX_VALUE);
            if (key < prev) sorted = false;
            if (i > 0) varying |= key ^ keys[0];
            keys[i] = prev = key;
            order[i] = i;
        }
        if (sorted) return;
        int[] result = n < 256 ? merge(n) : radix(n, varying);
        for (int i = 0; i < n; i++) list.set(i, refs[result[i]]);
    }

    private int[] merge(int n) {
        for (int lo = 0; lo < n; lo += 16) {
            int end = Math.min(lo + 16, n);
            for (int i = lo + 1; i < end; i++) {
                int j = i;
                while (j > lo && keys[order[j - 1]] > keys[i]) {
                    order[j] = order[j - 1];
                    j--;
                }
                order[j] = i;
            }
        }
        int[] src = order, dst = temp;
        for (int width = 16; width < n; width *= 2) {
            for (int lo = 0; lo < n; lo += 2 * width) {
                int mid = Math.min(n, lo + width), end = Math.min(n, mid + width);
                int a = lo, b = mid;
                for (int i = lo; i < end; i++) {
                    dst[i] = b == end || (a < mid && keys[src[a]] <= keys[src[b]]) ? src[a++] : src[b++];
                }
            }
            int[] swap = src; src = dst; dst = swap;
        }
        return src;
    }

    private int[] radix(int n, long varying) {
        int[] src = order, dst = temp;
        if (bins == null) bins = new int[2048];
        // One sequential histogram pass when most bytes vary. Keep the sparse
        // path for tied distances and avoid any work for sorted inputs.
        boolean dense = n >= 1024 && Long.bitCount(varying) >= 48;
        if (dense) {
            Arrays.fill(bins, 0);
            for (int i = 0; i < n; i++) {
                long x = keys[i];
                bins[(int)x & 255]++;
                bins[256 + ((int)(x >>> 8) & 255)]++;
                bins[512 + ((int)(x >>> 16) & 255)]++;
                bins[768 + ((int)(x >>> 24) & 255)]++;
                bins[1024 + ((int)(x >>> 32) & 255)]++;
                bins[1280 + ((int)(x >>> 40) & 255)]++;
                bins[1536 + ((int)(x >>> 48) & 255)]++;
                bins[1792 + ((int)(x >>> 56) ^ 128)]++;
            }
        }
        for (int shift = 0; shift < 64; shift += 8) {
            if (((varying >>> shift) & 255) == 0) continue;
            int base = dense ? shift * 32 : 0;
            int sign = shift == 56 ? 128 : 0;
            if (!dense) {
                Arrays.fill(bins, 0, 256, 0);
                for (int i = 0; i < n; i++) bins[((int)(keys[i] >>> shift) & 255) ^ sign]++;
            }
            int prefix = 0;
            for (int i = base; i < base + 256; i++) {
                int count = bins[i];
                bins[i] = prefix;
                prefix += count;
            }
            for (int i = 0; i < n; i++) {
                int id = src[i];
                dst[bins[base + (((int)(keys[id] >>> shift) & 255) ^ sign)]++] = id;
            }
            int[] swap = src; src = dst; dst = swap;
        }
        return src;
    }
}
