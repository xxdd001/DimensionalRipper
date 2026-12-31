package dev.modzuozhi.core.dimthread;

import dev.modzuozhi.ModZuozhi;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.storage.ChunkSerializer;

import java.util.Locale;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Consumer;

/**
 * 区块卸载保存的序列化下放（下一阶段：卸载路径跨线程）。
 * <p>
 * 原版 {@code ChunkMap.scheduleUnload} 的卸载任务在维度线程上执行
 * {@code ChunkSerializer.write}（把整块 sections / 方块实体 / 高度图 / 光照 / 结构 / tick 数据
 * 编码为 NBT），玩家大规模移动或传送时大量区块卸载会显著占用维度 tick。
 * <p>
 * 安全边界：
 * <ol>
 *     <li>维度线程负责：移除可见引用（promote）、{@code setLoaded(false)}、
 *         NeoForge {@code ChunkEvent.Unload}、POI flush、{@code isUnsaved} 判定、
 *         {@code level.unload}（清理方块实体与 tick 容器）、光照状态更新与进度通知；</li>
 *     <li>后台序列化池只执行 {@link ChunkSerializer#write}：此时区块已不在可见/更新表、
 *         已停止方块/实体 tick，且生成引用计数为 0，是静默对象；</li>
 *     <li>新 ticket 导致同坐标重新加载时，{@code ChunkMap.scheduleChunkLoad} 会等待该坐标的
 *         异步卸载保存完成（含磁盘写入），避免读到旧存档或在旧写入后覆盖新数据；</li>
 *     <li>序列化完成后仍回维度线程提交 {@code write} 并完成世界侧收尾。</li>
 * </ol>
 * 可通过 {@code -Ddimensionalripper.disableUnloadOffload=true} 退回原版维度线程同步序列化；
 * 线程数可通过 {@code -Ddimensionalripper.unloadThreads=N} 覆盖。
 */
public final class ChunkUnloadOffload {
    public static final boolean ENABLED = !Boolean.getBoolean("dimensionalripper.disableUnloadOffload");

    private static final int THREADS = Math.max(1, Math.min(2,
            Integer.getInteger("dimensionalripper.unloadThreads",
                    Math.max(1, Math.min(2, Runtime.getRuntime().availableProcessors() / 4)))));

    private static final ThreadPoolExecutor POOL = createPool();

    private static final LongAdder SUBMITTED = new LongAdder();
    private static final LongAdder SERIALIZED = new LongAdder();
    private static final LongAdder FINALIZED = new LongAdder();
    private static final LongAdder FAILED = new LongAdder();
    private static final LongAdder SERIALIZE_NANOS = new LongAdder();
    private static final AtomicInteger ACTIVE = new AtomicInteger();
    private static final AtomicInteger PEAK_ACTIVE = new AtomicInteger();
    private static final AtomicBoolean ANNOUNCED = new AtomicBoolean();

    private ChunkUnloadOffload() {
    }

    private static ThreadPoolExecutor createPool() {
        AtomicInteger id = new AtomicInteger();
        ThreadPoolExecutor pool = new ThreadPoolExecutor(THREADS, THREADS, 60L, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(), r -> {
                    Thread t = new Thread(r, "dimensionalripper-unload-save-" + id.incrementAndGet());
                    t.setDaemon(true);
                    t.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 1));
                    return t;
                });
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    public static boolean enabled(ServerLevel level) {
        if (!ENABLED || level == null) {
            return false;
        }
        MinecraftServer server = level.getServer();
        return server != null
                && DimThreadCore.MANAGER.isActive(server)
                && FaultGuard.allows(level.dimension());
    }

    /**
     * 在后台池序列化静默区块；完成后在调用方指定的回调中交付 NBT（null 表示序列化失败）。
     * 回调可能运行在池线程，调用方需自行切回维度线程。
     */
    public static void serialize(ServerLevel level, ChunkAccess chunk, Consumer<CompoundTag> onSerialized) {
        SUBMITTED.increment();
        if (ANNOUNCED.compareAndSet(false, true)) {
            ModZuozhi.LOGGER.info("[ChunkUnloadOffload] 区块卸载序列化下放已启用：{} 线程，维度线程仅做世界侧收尾",
                    THREADS);
        }
        Runnable task = () -> {
            int active = ACTIVE.incrementAndGet();
            PEAK_ACTIVE.accumulateAndGet(active, Math::max);
            long start = System.nanoTime();
            CompoundTag tag = null;
            try {
                tag = ChunkSerializer.write(level, chunk);
                SERIALIZED.increment();
            } catch (Throwable t) {
                FAILED.increment();
                ModZuozhi.LOGGER.error("[ChunkUnloadOffload] 区块序列化失败 {}", chunk.getPos(), t);
            } finally {
                SERIALIZE_NANOS.add(System.nanoTime() - start);
                ACTIVE.decrementAndGet();
            }
            onSerialized.accept(tag);
        };
        try {
            POOL.execute(task);
        } catch (RejectedExecutionException e) {
            task.run();
        }
    }

    public static void recordFinalized() {
        FINALIZED.increment();
    }

    public static void reset() {
        SUBMITTED.reset();
        SERIALIZED.reset();
        FINALIZED.reset();
        FAILED.reset();
        SERIALIZE_NANOS.reset();
        PEAK_ACTIVE.set(0);
    }

    public static String report() {
        long serialized = Math.max(1L, SERIALIZED.sum());
        return String.format(Locale.ROOT,
                "卸载保存下放：%s（线程 %d，提交 %d，序列化 %d，收尾 %d，失败 %d，池活跃 %d / 峰值 %d，序列化均值 %.1f µs，累计 %.1f ms）",
                ENABLED ? "开启" : "关闭", THREADS, SUBMITTED.sum(), SERIALIZED.sum(), FINALIZED.sum(),
                FAILED.sum(), ACTIVE.get(), PEAK_ACTIVE.get(),
                SERIALIZE_NANOS.sum() / 1000.0 / serialized, SERIALIZE_NANOS.sum() / 1_000_000.0);
    }
}
