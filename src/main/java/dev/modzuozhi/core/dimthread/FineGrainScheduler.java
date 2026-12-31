package dev.modzuozhi.core.dimthread;

import dev.modzuozhi.ModZuozhi;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.Entity;

import java.util.List;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static dev.modzuozhi.core.dimthread.DimThreadCore.MOD_ID;

/** 分片共用独立线程池。每批关闭提交后等全部任务结束，再由维度线程执行回调。 */
public final class FineGrainScheduler {

    /**
     * 细粒度并行总开关（默认开启）。
     * 可由 {@code /dimensionalripper fine on|off} 运行时切换。
     */
    private static volatile boolean enabled = true;

    /** 细粒度子任务的独立线程池（daemon，固定 CPU 线程数）。 */
    private static final ThreadPoolExecutor SUB_POOL = new ThreadPoolExecutor(
            Math.max(2, Runtime.getRuntime().availableProcessors()),
            Math.max(2, Runtime.getRuntime().availableProcessors()),
            0L, TimeUnit.MILLISECONDS, Boolean.getBoolean("dimensionalripper.fifo")
                    ? new LinkedBlockingQueue<>() : new DimensionQueue(), r -> {
        Thread t = new Thread(r);
        t.setDaemon(true);
        t.setName(MOD_ID + "_subtask");
        return t;
    });

    /** 当前并行子任务的延迟执行队列（仅并行子任务线程内非 null）。 */
    private static final ThreadLocal<PostExecuteQueue> CURRENT_QUEUE = new ThreadLocal<>();

    /** 包含排队和运行中的子任务。 */
    private static final java.util.concurrent.atomic.AtomicInteger ACTIVE_SUBTASKS =
            new java.util.concurrent.atomic.AtomicInteger();

    private FineGrainScheduler() {
    }

    /** 当前仍在运行/排队的子任务数（关闭细粒度后的残留排空期也计入）。 */
    public static int activeSubTasks() {
        return ACTIVE_SUBTASKS.get();
    }

    public static boolean isEnabled() {
        return enabled;
    }

    public static void setEnabled(boolean value) {
        enabled = value;
        // 子任务使用独立 SUB_POOL，无需再扩容维度线程池；只需让线程数目标在下次 tick 重算。
        DimThreadCore.MANAGER.invalidateThreadCount();
        ModZuozhi.LOGGER.info("[FineGrain] 细粒度并行已切换为 {}", value ? "开启" : "关闭");
    }

    /** 是否处于某个并行子任务上下文（用于拦截跨线程的 Level 结构写入）。 */
    public static boolean inSubTask() {
        return CURRENT_QUEUE.get() != null;
    }

    /** 当前并行子任务的延迟执行队列；非子任务上下文返回 null。 */
    public static PostExecuteQueue currentQueue() {
        return CURRENT_QUEUE.get();
    }

    /** 为本维度 tick 创建一个新的子任务屏障。 */
    public static Barrier beginBarrier() {
        return new Barrier(null);
    }

    public static Barrier beginBarrier(net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension) {
        return new Barrier(dimension);
    }

    private static final LongAdder COMPLETED = new LongAdder();

    public static long completed() { return COMPLETED.sum(); }

    public static final class Barrier {
        private final WorkFence fence = new WorkFence();
        private final PostExecuteQueue postQueue;
        private final boolean parallel = enabled;
        private final Object dimension;
        private ShardTuner tuner;
        private int items, planned;

        private Barrier(Object dimension) {
            this.dimension = dimension;
            this.postQueue = new PostExecuteQueue(dimension);
        }

        /** Only call for sharded batches, before any dispatch. */
        public int plan(ShardGate gate, int size, int baseline) {
            if (!parallel || !ShardTuner.ENABLED) return baseline;
            tuner = gate.tuner;
            items = size;
            planned = tuner.groups(size, baseline);
            return planned;
        }

        public void submit(ChunkLock locks, Runnable task, long key) {
            dispatch(() -> {
                var lock = locks.acquire(key);
                try { task.run(); }
                finally { lock.unlock(); }
            }, null, 0);
        }

        public void submitShard(MinecraftServer server, ShardGate gate, int shard, Runnable task) {
            dispatch(task, gate, shard);
        }

        private void dispatch(Runnable task, ShardGate gate, int shard) {
            if (!parallel) {
                try { task.run(); }
                finally { if (gate != null) gate.release(shard); }
                return;
            }
            fence.register();
            ACTIVE_SUBTASKS.incrementAndGet();
            try {
                PerfStats p = PerfStats.current();
                Runnable work = p == null ? task : p.timed(task);
                SUB_POOL.execute(new Job(work, gate, shard));
            } catch (RuntimeException | Error failure) {
                complete(gate, shard, 0L);
                throw failure;
            }
        }

        private final class Job implements DimensionQueue.Job {
            private final Runnable work;
            private final ShardGate gate;
            private final int shard;

            Job(Runnable work, ShardGate gate, int shard) {
                this.work = work;
                this.gate = gate;
                this.shard = shard;
            }

            @Override public Object dimension() { return dimension; }

            @Override public void run() {
                PostExecuteQueue previous = CURRENT_QUEUE.get();
                long start = tuner == null ? 0L : System.nanoTime();
                try {
                    CURRENT_QUEUE.set(postQueue);
                    work.run();
                    COMPLETED.increment();
                } catch (Throwable t) {
                    postQueue.fail();
                    ModZuozhi.LOGGER.error("[FineGrain] 子任务异常", t);
                } finally {
                    CURRENT_QUEUE.set(previous);
                    complete(gate, shard, tuner == null ? 0L : System.nanoTime() - start);
                }
            }
        }

        private void complete(ShardGate gate, int shard, long nanos) {
            if (gate != null) gate.release(shard);
            ACTIVE_SUBTASKS.decrementAndGet();
            fence.complete(nanos);
        }

        public void submitBatch(MinecraftServer server, List<Entity> entities, Consumer<Entity> consumer) {
            submitCountedBatch(server, entities, consumer);
        }

        int submitCountedBatch(MinecraftServer server, List<Entity> entities, Consumer<Entity> consumer) {
            int jobs = 0;
            int size = entities.size();
            int step = Math.max(1, (size + SUB_POOL.getCorePoolSize() - 1) / SUB_POOL.getCorePoolSize());
            for (int i = 0; i < size; i += step) {
                List<Entity> chunk = entities.subList(i, Math.min(size, i + step));
                dispatch(() -> EntityTickParallel.tickShard(chunk, consumer), null, 0);
                jobs++;
            }
            return jobs;
        }

        public void await() {
            PerfStats p = PerfStats.current();
            long start = p == null ? 0L : System.nanoTime();
            fence.finish(10_000L, FaultGuard::onBarrierTimeout);
            if (tuner != null && !postQueue.failed()) fence.report(tuner, items, planned);
            if (p != null) {
                p.barrierNs.add(System.nanoTime() - start);
                p.barriers.increment();
            }
        }

        public void drain() {
            postQueue.drain();
            if (postQueue.failed()) FaultGuard.markFailedStage();
        }
    }
}
