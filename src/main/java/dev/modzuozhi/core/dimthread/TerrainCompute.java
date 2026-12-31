package dev.modzuozhi.core.dimthread;

import dev.modzuozhi.ModZuozhi;
import net.minecraft.Util;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;

/**
 * 地形生成阶段的纯 CPU 多核下放。
 * <p>
 * 原版 1.21.1 中 BIOMES / NOISE 已经提交到 {@link Util#backgroundExecutor()} 并行执行，
 * 但 SURFACE / CARVERS / FEATURES 在区块状态线程上同步执行（每个维度同一时刻只有一个）。
 * 本类提供独立、限线程、低优先级的地形计算池：SURFACE/CARVERS/FEATURES 阶段任务投递到该池，
 * 同时通过 Mixin 把 NOISE/BIOMES 与区块反序列化也重定向到该池，使地形计算与维度 tick 线程、
 * 其它后台任务隔离；同一维度内多个区块的阶段按区块间隔约束并行，从而利用多核。
 * <p>
 * 并发安全：同一维度内同时执行的阶段任务之间必须保持区块间隔，避免 A 读取邻居区块时
 * B 正在写该邻居。阶段任务只写自身区块（FEATURES 写半径 1），按最保守的半径做切比雪夫
 * 距离互斥（距离 &lt;= 2 不同时执行）。不满足条件的任务进入维度队列，由完成回调唤醒补位，
 * 不阻塞任何线程，也不改变原版 ChunkStatus 依赖与任务所有权。
 */
public final class TerrainCompute {
    /** 默认开启；-Ddimensionalripper.disableTerrainCompute=true 完全退回原版同步阶段。 */
    public static volatile boolean ENABLED = !Boolean.getBoolean("dimensionalripper.disableTerrainCompute");
    /** FEATURES 写半径 1、风险更高，默认关闭；-Ddimensionalripper.terrainComputeFeatures=true 开启。 */
    public static volatile boolean FEATURES = Boolean.getBoolean("dimensionalripper.terrainComputeFeatures");

    /**
     * 专用地形计算池线程数。默认取 CPU 一半并限制在 1~8，线程优先级低于 tick 线程，
     * 避免大量地形计算抢占维度 worker / 服务器主线程的 CPU 导致 TPS 被拖累。
     * 可用 -Ddimensionalripper.terrainThreads=N 覆盖。
     */
    private static final int THREADS = Math.max(1, Math.min(8,
            Integer.getInteger("dimensionalripper.terrainThreads",
                    Math.max(1, Runtime.getRuntime().availableProcessors() / 2))));
    private static final ExecutorService POOL = createPool();
    private static final boolean DIRECT = !Boolean.getBoolean("dimensionalripper.disableDirectTerrain");
    private static final int MAX_PER_DIM = Math.max(1, Math.min(8, THREADS));

    private static final Object STATES_LOCK = new Object();
    private static final Map<ServerLevel, DimState> STATES = new WeakHashMap<>();

    private static final LongAdder SUBMITTED = new LongAdder();
    private static final LongAdder COMPLETED = new LongAdder();
    private static final LongAdder FAILED = new LongAdder();
    private static final LongAdder INLINE = new LongAdder();
    private static final LongAdder WAIT_NANOS = new LongAdder();
    private static final LongAdder RUN_NANOS = new LongAdder();
    private static final LongAdder STAGE_SURFACE = new LongAdder();
    private static final LongAdder STAGE_CARVERS = new LongAdder();
    private static final LongAdder STAGE_FEATURES = new LongAdder();
    private static final AtomicInteger ACTIVE = new AtomicInteger();
    private static final AtomicInteger PEAK_ACTIVE = new AtomicInteger();
    private static final AtomicInteger TERRAIN_THREAD_ID = new AtomicInteger();
    private static final java.util.concurrent.atomic.AtomicBoolean ANNOUNCED = new java.util.concurrent.atomic.AtomicBoolean();

    private TerrainCompute() {
    }

    private static ExecutorService createPool() {
        ThreadPoolExecutor pool = new ThreadPoolExecutor(THREADS, THREADS, 60L, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(), r -> {
                    Thread t = new Thread(r, "dimensionalripper-terrain-" + TERRAIN_THREAD_ID.incrementAndGet());
                    t.setDaemon(true);
                    // 比 tick 线程（NORM_PRIORITY=5）低 2 级，CPU 紧张时优先保证维度 tick
                    t.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 2));
                    return t;
                });
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    public static boolean poolEnabled() {
        return ENABLED && ModZuozhi.isEnabled();
    }

    public static boolean enabled() {
        return poolEnabled();
    }

    /** 地形计算统一执行器：启用时使用专用低优先级池，关闭时退回原版后台执行器。 */
    public static ExecutorService executorService() {
        return poolEnabled() ? POOL : Util.backgroundExecutor();
    }

    public static Executor executor() {
        return executorService();
    }

    private static final class DecodeHolder {
        static final DecodeLane lane=FullChunkConversion.decoder((ThreadPoolExecutor)POOL);
    }
    public static Executor decodeExecutor() {
        return DecodeLane.ENABLED && poolEnabled() && FullChunkConversion.ENABLED
                ? DecodeHolder.lane : executor();
    }

    public static boolean featuresEnabled() {
        return enabled() && FEATURES;
    }

    /**
     * 提交一个原本同步执行的区块阶段。
     *
     * @param radius 该阶段与其它并行阶段的最小安全间隔（切比雪夫距离 &lt;= radius 视为冲突）
     */
    public static CompletableFuture<ChunkAccess> run(
            ServerLevel level, ChunkPos pos, String stage, int radius,
            Supplier<CompletableFuture<ChunkAccess>> body) {
        if (!enabled() || !DimThreadCore.MANAGER.isActive(level.getServer())
                || !FaultGuard.allows(level.dimension())) {
            INLINE.increment();
            return body.get();
        }
        SUBMITTED.increment();
        if (ANNOUNCED.compareAndSet(false, true)) {
            ModZuozhi.LOGGER.info("[TerrainCompute] 地形专用计算池已启用：{} 线程（低优先级），NOISE/BIOMES/SURFACE/CARVERS{} 走独立地形池",
                    THREADS, FEATURES ? "/FEATURES" : "");
        }
        Pending pending = new Pending(pos.toLong(), radius, stage, body, new CompletableFuture<>(), System.nanoTime());
        DimState state = stateFor(level);
        boolean admitted;
        synchronized (state) {
            // Only a release can unblock an earlier request. Release reserves eligible
            // work before unlocking, so this arrival never steals an older ready slot.
            admitted = DIRECT && state.activeCount < MAX_PER_DIM && fits(state,pending.pos,radius);
            if (admitted) reserve(state,pending);
            else state.queue.addLast(pending);
        }
        if (admitted) submit(level,state,pending);
        else if (!DIRECT) {
            List<Pending> batch;
            synchronized (state) { batch=collect(state); }
            dispatch(level,state,batch);
        }
        return pending.result;
    }

    private static DimState stateFor(ServerLevel level) {
        synchronized (STATES_LOCK) {
            return STATES.computeIfAbsent(level, l -> new DimState());
        }
    }

    private static void reserve(DimState state,Pending pending) {
        state.active.add(new Active(pending.pos,pending.radius));
        state.activeCount++;
    }

    // Caller holds the per-dimension monitor. Never dispatch user code here.
    private static List<Pending> collect(DimState state) {
        if (state.queue.isEmpty() || state.activeCount>=MAX_PER_DIM) return null;
        List<Pending> batch=null;
        Iterator<Pending> it=state.queue.iterator();
        while (it.hasNext() && state.activeCount<MAX_PER_DIM) {
            Pending pending=it.next();
            if (!fits(state,pending.pos,pending.radius)) continue;
            it.remove();
            reserve(state,pending);
            if (batch==null) batch=new ArrayList<>(4);
            batch.add(pending);
        }
        return batch;
    }

    private static void dispatch(ServerLevel level, DimState state, List<Pending> batch) {
        if (batch == null) {
            return;
        }
        for (int i = 0, n = batch.size(); i < n; i++) {
            submit(level, state, batch.get(i));
        }
    }

    private static boolean fits(DimState state, long pos, int radius) {
        int x = ChunkPos.getX(pos);
        int z = ChunkPos.getZ(pos);
        List<Active> active = state.active;
        for (int i = 0, n = active.size(); i < n; i++) {
            Active a = active.get(i);
            int limit = a.radius + radius;
            if (Math.abs(x - ChunkPos.getX(a.pos)) <= limit && Math.abs(z - ChunkPos.getZ(a.pos)) <= limit) {
                return false;
            }
        }
        return true;
    }

    private static void submit(ServerLevel level, DimState state, Pending pending) {
        try {
            executor().execute(() -> execute(level, state, pending));
        } catch (RejectedExecutionException e) {
            // 执行器已关闭（停服收尾）：在当前线程按原版同步方式完成
            execute(level, state, pending);
        }
    }

    private static void execute(ServerLevel level, DimState state, Pending pending) {
        long start = System.nanoTime();
        pending.startedNanos = start;
        WAIT_NANOS.add(start - pending.submittedNanos);
        int activeNow = ACTIVE.incrementAndGet();
        PEAK_ACTIVE.accumulateAndGet(activeNow, Math::max);
        try {
            CompletableFuture<ChunkAccess> inner = pending.body.get();
            if (inner == null) {
                release(level, state, pending, null, null);
            } else {
                inner.whenComplete((value, error) -> release(level, state, pending, value, error));
            }
        } catch (Throwable t) {
            release(level, state, pending, null, t);
        }
    }

    private static void release(ServerLevel level, DimState state, Pending pending, ChunkAccess value, Throwable error) {
        if (!pending.released.compareAndSet(false, true)) {
            return;
        }
        RUN_NANOS.add(System.nanoTime() - pending.startedNanos);
        ACTIVE.decrementAndGet();
        List<Pending> batch;
        synchronized (state) {
            List<Active> active = state.active;
            for (int i = active.size() - 1; i >= 0; i--) {
                if (active.get(i).pos == pending.pos) {
                    active.remove(i);
                    state.activeCount--;
                    break;
                }
            }
            batch=collect(state);
        }
        dispatch(level,state,batch);
        if (error != null) {
            FAILED.increment();
            Throwable cause = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
            pending.result.completeExceptionally(cause);
        } else {
            COMPLETED.increment();
            switch (pending.stage) {
                case "surface" -> STAGE_SURFACE.increment();
                case "carvers" -> STAGE_CARVERS.increment();
                case "features" -> STAGE_FEATURES.increment();
                default -> {
                }
            }
            pending.result.complete(value);
        }
    }

    public static void reset() {
        if(DecodeLane.ENABLED && FullChunkConversion.ENABLED)DecodeHolder.lane.reset();
        SUBMITTED.reset();
        COMPLETED.reset();
        FAILED.reset();
        INLINE.reset();
        WAIT_NANOS.reset();
        RUN_NANOS.reset();
        STAGE_SURFACE.reset();
        STAGE_CARVERS.reset();
        STAGE_FEATURES.reset();
        // Active work survives a diagnostic reset.
        PEAK_ACTIVE.set(ACTIVE.get());
    }

    public static String report() {
        long completed = Math.max(1L, COMPLETED.sum());
        int poolActive = 0;
        int poolQueued = 0;
        if (POOL instanceof ThreadPoolExecutor tpe) {
            poolActive = tpe.getActiveCount();
            poolQueued = tpe.getQueue().size();
        }
        return String.format(Locale.ROOT,
                "地形阶段并行：%s（FEATURES=%s，地形线程 %d，池活跃 %d / 排队 %d，每维度上限 %d），提交 %d，完成 %d，失败 %d，回退 %d，"
                        + "在途峰值 %d，排队均值 %.1f µs，执行累计 %.1f ms（surface %d / carvers %d / features %d）",
                ENABLED ? "开启" : "关闭", FEATURES ? "开启" : "关闭", THREADS, poolActive, poolQueued, MAX_PER_DIM,
                SUBMITTED.sum(), COMPLETED.sum(), FAILED.sum(), INLINE.sum(),
                PEAK_ACTIVE.get(), WAIT_NANOS.sum() / 1000.0 / completed, RUN_NANOS.sum() / 1_000_000.0,
                STAGE_SURFACE.sum(), STAGE_CARVERS.sum(), STAGE_FEATURES.sum())
                +"\n"+(DecodeLane.ENABLED && FullChunkConversion.ENABLED ? DecodeHolder.lane.report() : "解码分流关闭");
    }

    private static final class DimState {
        final ArrayDeque<Pending> queue = new ArrayDeque<>();
        final List<Active> active = new ArrayList<>(4);
        int activeCount;
    }

    private record Active(long pos, int radius) {
    }

    private static final class Pending {
        final long pos;
        final int radius;
        final String stage;
        final Supplier<CompletableFuture<ChunkAccess>> body;
        final CompletableFuture<ChunkAccess> result;
        final long submittedNanos;
        final java.util.concurrent.atomic.AtomicBoolean released = new java.util.concurrent.atomic.AtomicBoolean();
        long startedNanos;

        Pending(long pos, int radius, String stage, Supplier<CompletableFuture<ChunkAccess>> body,
                CompletableFuture<ChunkAccess> result, long submittedNanos) {
            this.pos = pos;
            this.radius = radius;
            this.stage = stage;
            this.body = body;
            this.result = result;
            this.submittedNanos = submittedNanos;
        }
    }
}
