package dev.modzuozhi.core.dimthread;

import dev.modzuozhi.ModZuozhi;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ChunkTaskPriorityQueueSorter;
import net.minecraft.server.level.GenerationChunkHolder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ImposterProtoChunk;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.status.WorldGenContext;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.level.ChunkEvent;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;

/**
 * FULL 阶段区块转换下放（C2ME 式「ProtoChunk → LevelChunk」不再占用维度 tick 线程）。
 * <p>
 * 原版 {@code ChunkStatusTasks.full} 通过 {@code mainThreadMailBox} 在维度线程上执行全部转换：
 * 构造 {@link LevelChunk}（复制 sections / 方块实体 / 高度图 / 附件）、替换 holder 引用、
 * 加载实体、注册方块实体 ticker 与 tick 容器。低 TPS 时该任务与维度 tick 争抢主线程队列。
 * <p>
 * 本类把工作拆成两段：
 * <ol>
 *     <li><b>构建阶段（下放到独立低优先级池）</b>：{@code new LevelChunk(level, proto, ...)}
 *         只读取当前 ProtoChunk 自身数据并创建新区块对象，不触碰世界级可变结构；</li>
 *     <li><b>注册阶段（保留在维度线程 mainThreadMailBox）</b>：{@code replaceProtoChunk}、
 *         实体载入、{@code registerAllBlockEntitiesAfterLevelLoad}、
 *         {@code registerTickContainerInLevel} 等必须访问 Level 全局结构的收尾操作，
 *         仍回到维度线程执行，耗时很短，不会阻塞 tick 主流程。</li>
 * </ol>
 * 可通过 {@code -Ddimensionalripper.disableFullOffload=true} 退回原版完整维度线程转换；
 * 转换线程数可通过 {@code -Ddimensionalripper.fullConvertThreads=N} 覆盖。
 */
public final class FullChunkConversion {
    public static final boolean ENABLED = !Boolean.getBoolean("dimensionalripper.disableFullOffload");

    private static final int THREADS = Math.max(1, Math.min(4,
            Integer.getInteger("dimensionalripper.fullConvertThreads",
                    Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() / 4)))));

    private static final ThreadPoolExecutor POOL = createPool();

    private static final LongAdder SUBMITTED = new LongAdder();
    private static final LongAdder BUILT = new LongAdder();
    private static final LongAdder REGISTERED = new LongAdder();
    private static final LongAdder FAILED = new LongAdder();
    private static final LongAdder BUILD_NANOS = new LongAdder();
    private static final LongAdder REGISTER_NANOS = new LongAdder();
    private static final AtomicInteger ACTIVE = new AtomicInteger();
    private static final AtomicInteger PEAK_ACTIVE = new AtomicInteger();
    private static final AtomicBoolean ANNOUNCED = new AtomicBoolean();

    static DecodeLane decoder(ThreadPoolExecutor terrain) {
        return new DecodeLane(terrain,POOL,Math.min(2,THREADS/2));
    }

    private FullChunkConversion() {
    }

    private static ThreadPoolExecutor createPool() {
        AtomicInteger id = new AtomicInteger();
        ThreadPoolExecutor pool = new ThreadPoolExecutor(THREADS, THREADS, 60L, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(), r -> {
                    Thread t = new Thread(r, "dimensionalripper-full-convert-" + id.incrementAndGet());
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
     * 提交一次 FULL 转换；调用方需保证 {@code proto} 是普通 ProtoChunk（非 ImposterProtoChunk）。
     * 返回值完成时代表 LevelChunk 已构建并在维度线程完成全部注册。
     */
    public static CompletableFuture<ChunkAccess> convert(
            WorldGenContext ctx, ChunkPos pos, GenerationChunkHolder holder, ProtoChunk proto) {
        SUBMITTED.increment();
        if (ANNOUNCED.compareAndSet(false, true)) {
            ModZuozhi.LOGGER.info("[FullChunkConversion] FULL 区块转换下放已启用：{} 线程构建 LevelChunk，注册阶段回维度线程",
                    THREADS);
        }
        CompletableFuture<ChunkAccess> result = new CompletableFuture<>();
        Runnable build = () -> buildAndRegister(ctx, pos, holder, proto, result);
        try {
            POOL.execute(build);
        } catch (RejectedExecutionException e) {
            // 池已关闭（停服收尾）：退回调用线程直接构建，注册阶段仍按原通道回维度线程
            build.run();
        }
        return result;
    }

    private static void buildAndRegister(
            WorldGenContext ctx, ChunkPos pos, GenerationChunkHolder holder, ProtoChunk proto,
            CompletableFuture<ChunkAccess> result) {
        if (result.isDone()) {
            return;
        }
        ServerLevel level = ctx.level();
        int active = ACTIVE.incrementAndGet();
        PEAK_ACTIVE.accumulateAndGet(active, Math::max);
        long start = System.nanoTime();
        LevelChunk built;
        try {
            built = new LevelChunk(level, proto, chunk -> postLoadProtoChunk(level, proto.getEntities()));
        } catch (Throwable t) {
            FAILED.increment();
            result.completeExceptionally(t);
            return;
        } finally {
            ACTIVE.decrementAndGet();
        }
        BUILD_NANOS.add(System.nanoTime() - start);
        BUILT.increment();
        if (result.isDone()) {
            return;
        }
        final LevelChunk levelchunk = built;
        LevelTickLoop loop=ProgressLane.ENABLED?DimThreadCore.MANAGER.terrainLoop(level):null;
        long queuedAt=System.nanoTime();
        Runnable register=()->{
                if (result.isDone()) {
                    return;
                }
                long registerStart = System.nanoTime();
                var sample=PerfStats.owner();
                if(sample!=null){
                    long delay=registerStart-queuedAt;
                    sample.fullQueueCount.increment();
                    sample.fullQueueNs.add(delay);
                    sample.fullPeak.accumulateAndGet(delay,Math::max);
                }
                try {
                    finish(level, holder, levelchunk);
                    REGISTER_NANOS.add(System.nanoTime() - registerStart);
                    REGISTERED.increment();
                    result.complete(levelchunk);
                } catch (Throwable t) {
                    FAILED.increment();
                    result.completeExceptionally(t);
                }
        };
        ProgressLane.Registration ticket=loop==null?null:loop.progress.wrap(register);
        try {
            ctx.mainThreadMailBox().tell(ChunkTaskPriorityQueueSorter.message(
                    ticket==null?register:ticket,pos.toLong(),holder::getTicketLevel));
        } catch (Throwable t) {
            if(ticket!=null)ticket.cancel();
            FAILED.increment();
            result.completeExceptionally(t);
            return;
        }
        if(ticket!=null && loop.progress.published(ticket))loop.wake();
    }

    private static void finish(ServerLevel level, GenerationChunkHolder holder, LevelChunk levelchunk) {
        holder.replaceProtoChunk(new ImposterProtoChunk(levelchunk, false));
        levelchunk.setFullStatus(holder::getFullStatus);
        try {
            holder.currentlyLoading = levelchunk;
            levelchunk.runPostLoad();
        } finally {
            holder.currentlyLoading = null;
        }
        levelchunk.setLoaded(true);
        try {
            holder.currentlyLoading = levelchunk;
            levelchunk.registerAllBlockEntitiesAfterLevelLoad();
            levelchunk.registerTickContainerInLevel(level);
            NeoForge.EVENT_BUS.post(new ChunkEvent.Load(levelchunk, true));
        } finally {
            holder.currentlyLoading = null;
        }
    }

    private static void postLoadProtoChunk(ServerLevel level, List<CompoundTag> tags) {
        if (!tags.isEmpty()) {
            level.addWorldGenChunkEntities(EntityType.loadEntitiesRecursive(tags, level));
        }
    }

    public static void reset() {
        SUBMITTED.reset();
        BUILT.reset();
        REGISTERED.reset();
        FAILED.reset();
        BUILD_NANOS.reset();
        REGISTER_NANOS.reset();
        PEAK_ACTIVE.set(0);
    }

    public static String report() {
        long built = Math.max(1L, BUILT.sum());
        long registered = Math.max(1L, REGISTERED.sum());
        return String.format(Locale.ROOT,
                "FULL 转换下放：%s（线程 %d，提交 %d，构建 %d，注册 %d，失败 %d，池活跃 %d / 峰值 %d，构建均值 %.1f µs，注册均值 %.1f µs）",
                ENABLED ? "开启" : "关闭", THREADS, SUBMITTED.sum(), BUILT.sum(), REGISTERED.sum(),
                FAILED.sum(), ACTIVE.get(), PEAK_ACTIVE.get(),
                BUILD_NANOS.sum() / 1000.0 / built, REGISTER_NANOS.sum() / 1000.0 / registered);
    }
}
