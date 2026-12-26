package dev.modzuozhi.core.dimthread;

import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 服务器 TPS 估算（供 {@code /dimensionalripper status} 展示，验证优化效果）。
 * <p>
 * 维度独立 tick 循环改造后，主线程退化为「协调者」，但真实负载分两部分：
 * <ul>
 *     <li><b>各维度 loop</b>：统计从 tick 开始到 {@code drainChunkTasks} 结束、并扣除空闲等待
 *         （{@code parkNanos}）后的实际工作耗时，{@code TPS = min(20, 1e9 / 平均耗时)}。
 *         空闲维度不再因等到 50ms 预算线而被统计成略低于 20；超预算时反映真实掉 TPS。
 *         包含玩家包队列（移动/交互）与区块任务排空的耗时，避免只统计 {@code internalTick}
 *         时把主要负载漏掉而虚报 20；</li>
 *     <li><b>主线程</b>：记录相邻 {@code tickChildren} 的墙钟间隔，能捕获批量登录/命令、
 *         {@code playerList.tick()} 全量广播等主线程阻塞。</li>
 * </ul>
 * 两者都会展示，避免只看单一维度 TPS 得出"未掉 TPS"的错误结论。
 */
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
    public static void recordDimension(ResourceKey<Level> dimension, long tickNanos) {
        Sample sample = DIMENSIONS.computeIfAbsent(dimension, k -> new Sample());
        sample.record(tickNanos);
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

    /** 单个维度的独立 MSPT 采样窗口。只在所属维度 loop 线程写入，读走 {@code synchronized}。 */
    private static final class Sample {
        private final long[] work = new long[WINDOW];
        private int index;
        private int count;

        synchronized void record(long nanos) {
            work[index] = nanos;
            index = (index + 1) % WINDOW;
            if (count < WINDOW) {
                count++;
            }
        }

        synchronized double tps() {
            if (count == 0) {
                return 20.0;
            }
            long sum = 0L;
            for (int i = 0; i < count; i++) {
                sum += work[i];
            }
            return tpsFromAvg(sum / (double) count);
        }
    }
}