package dev.modzuozhi.core.dimthread;

import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/** Wall-clock cadence and active loop work use separate rolling windows. */
public final class TpsTracker {
    /** 采样窗口（tick 数）。 */
    private static final int WINDOW = 100;

    /** 主线程最近 N 个 tick 间隔（纳秒）。 */
    private static final long[] INTERVALS = new long[WINDOW];
    private static int index;
    /** 已填充的主线程样本数（窗口未满时只对已填充槽位求平均，避免启动阶段被 0 拉低）。 */
    private static int samples;
    private static boolean primed;
    private static long lastTick = -1L;

    /** 各维度的独立 MSPT 采样（key 为维度，如 {@code minecraft:overworld}）。 */
    private static final Map<ResourceKey<Level>, Sample> DIMENSIONS = new ConcurrentHashMap<>();

    private TpsTracker() {
    }

    /** 服务器主线程每 tick 调用一次。 */
    public static void tick() {
        long now = System.nanoTime();
        if (lastTick >= 0L) {
            long interval = now - lastTick;
            synchronized (TpsTracker.class) {
                INTERVALS[index] = interval;
                index = (index + 1) % WINDOW;
                if (samples < WINDOW) {
                    samples++;
                }
                primed = true;
            }
        }
        lastTick = now;
    }

    /** 某维度 loop 每拍结束（含 {@code internalTick} 与 {@code drainChunkTasks} 的实际工作耗时，不含空闲等待）后调用，上报本拍耗时（纳秒）。 */
    public static void recordDimension(ResourceKey<Level> dimension, long tickNanos, long intervalNanos) {
        Sample sample = DIMENSIONS.computeIfAbsent(dimension, k -> new Sample());
        sample.record(tickNanos, intervalNanos);
    }

    /** 主线程 (协调者) TPS。数据不足时返回 20。 */
    public static double tps() {
        synchronized (TpsTracker.class) {
            if (!primed) {
                return 20.0;
            }
            long sum = 0L;
            for (int i = 0; i < samples; i++) {
                sum += INTERVALS[i];
            }
            return sum <= 0L ? 20.0 : tpsFromAvg(sum / (double) samples);
        }
    }

    /** 指定维度的真实 TPS。无采样时返回 20。 */
    public static double tps(ResourceKey<Level> dimension) {
        Sample sample = DIMENSIONS.get(dimension);
        return sample == null ? 20.0 : sample.tps();
    }

    /** 按维度名排序返回每维度的 TPS，供 {@code /dimensionalripper status} 展示。 */
    public static Map<String, Double> allDimensionTps() {
        Map<String, Double> result = new TreeMap<>();
        for (Map.Entry<ResourceKey<Level>, Sample> entry : DIMENSIONS.entrySet()) {
            result.put(entry.getKey().location().toString(), entry.getValue().tps());
        }
        return result;
    }

    private static double tpsFromAvg(double avgNanos) {
        if (avgNanos <= 0.0) {
            return 20.0;
        }
        return Math.min(20.0, 1_000_000_000.0 / avgNanos);
    }

    public static synchronized void reset() {
        DIMENSIONS.clear();
        samples = index = 0;
        primed = false;
        lastTick = -1L;
    }

    public static double mspt(ResourceKey<Level> dimension) {
        Sample sample = DIMENSIONS.get(dimension);
        return sample == null ? 0 : sample.mspt();
    }

    private static final class Sample {
        private final long[] work = new long[WINDOW];
        private final long[] intervals = new long[WINDOW];
        private int index;
        private int count;

        synchronized void record(long nanos, long interval) {
            work[index] = nanos;
            intervals[index] = interval;
            index = (index + 1) % WINDOW;
            if (count < WINDOW) count++;
        }

        synchronized double mspt() {
            long sum = 0;
            for (int i = 0; i < count; i++) sum += work[i];
            return count == 0 ? 0 : sum / (count * 1_000_000.0);
        }

        synchronized double tps() {
            long sum = 0;
            for (int i = 0; i < count; i++) sum += intervals[i];
            return sum <= 0 ? 0 : count * 1_000_000_000.0 / sum;
        }
    }
    static void forget(Object key) { DIMENSIONS.remove(key); }
}
