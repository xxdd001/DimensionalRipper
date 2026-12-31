package dev.modzuozhi.core.dimthread;

import dev.modzuozhi.ModZuozhi;
import dev.modzuozhi.mixin.ServerChunkCacheDistanceInvoker;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.DistanceManager;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

/**
 * 区块距离驱动线程（C2ME 式「区块调度不依赖世界 tick」）。
 * <p>
 * 原版 {@code ServerChunkCache.runDistanceManagerUpdates()}（ticket 传播 → 区块 holder 调度 →
 * {@code updateFutures} → 生成任务提交）只在维度 tick / 主线程 pollTask 中执行；低 TPS 时
 * 新 ticket 的传播与新区块需求的产生频率被 tick 频率限制。
 * <p>
 * 本类为每个维度维护一个独立驱动循环：ticket / 玩家 / 视距等变更时立即唤醒，执行
 * {@code runDistanceManagerUpdates()}；仍有传播工作时连续推进，空闲时退避到低频安全轮询。
 * 与维度 tick 共享 {@link DistanceManagerLock}，所有 ChunkMap 结构修改（距离更新、卸载调度、
 * 生成引用获取、holder 查询）都在同一把锁下串行化。
 * <p>
 * 同时把玩家 ticket 的 {@code mainThreadExecutor} 派发改为在驱动激活时直接执行（仍持锁），
 * 避免玩家移动产生的 ticket 变更必须等待维度线程排空主线程任务队列。
 * <p>
 * 可通过 {@code -Ddimensionalripper.disableChunkDriver=true} 完全退回原版由维度 tick 驱动。
 */
public final class ChunkDriver {
    public static final boolean FAST_PLAYER_WAKE = !Boolean.getBoolean("dimensionalripper.disablePlayerWake");
    public static final boolean ENABLED = !Boolean.getBoolean("dimensionalripper.disableChunkDriver");

    private static final long IDLE_POLL_NANOS = TimeUnit.MILLISECONDS.toNanos(
            Math.max(5L, Long.getLong("dimensionalripper.chunkDriverPollMs", 50L)));
    private static final long MAX_BURST_NANOS = 2_000_000L;
    private static final int MAX_BURST_ITERS = 32;
    private static final int THREADS = Math.max(1, Math.min(4,
            Integer.getInteger("dimensionalripper.chunkDriverThreads",
                    Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() / 4)))));

    private static final ScheduledThreadPoolExecutor POOL = createPool();
    private static final Map<ServerLevel, State> BY_LEVEL = new ConcurrentHashMap<>();
    private static final Map<DistanceManager, State> BY_DISTANCE = new ConcurrentHashMap<>();

    private static final LongAdder WAKES = new LongAdder();
    private static final LongAdder RUNS = new LongAdder();
    private static final LongAdder WORK_RUNS = new LongAdder();
    private static final LongAdder FAILED = new LongAdder();
    private static final LongAdder TOTAL_NANOS = new LongAdder();
    private static final AtomicLong MAX_NANOS = new AtomicLong();
    private static final AtomicBoolean ANNOUNCED = new AtomicBoolean();

    private ChunkDriver() {
    }

    private static ScheduledThreadPoolExecutor createPool() {
        AtomicInteger id = new AtomicInteger();
        ScheduledThreadPoolExecutor pool = new ScheduledThreadPoolExecutor(THREADS, r -> {
            Thread t = new Thread(r, "dimensionalripper-chunk-driver-" + id.incrementAndGet());
            t.setDaemon(true);
            t.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 1));
            return t;
        });
        pool.setRemoveOnCancelPolicy(true);
        pool.setKeepAliveTime(60L, TimeUnit.SECONDS);
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    /** ChunkMap 构造完成时登记维度与 DistanceManager 的映射。 */
    public static synchronized void register(ServerLevel level, DistanceManager distanceManager) {
        if (!ENABLED || level == null || distanceManager == null) {
            return;
        }
        State state = new State(level, distanceManager);
        State old = BY_LEVEL.put(level, state);
        if (old != null) {
            old.close();
            BY_DISTANCE.remove(old.distanceManager, old);
        }
        BY_DISTANCE.put(distanceManager, state);
    }

    public static synchronized void unregister(ServerLevel level) {
        if (!ENABLED || level == null) {
            return;
        }
        State state = BY_LEVEL.remove(level);
        if (state != null) {
            BY_DISTANCE.remove(state.distanceManager, state);
            state.close();
        }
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

    /** 维度循环开始接管该维度时激活驱动。 */
    public static void activate(ServerLevel level) {
        if (!ENABLED) {
            return;
        }
        State state = BY_LEVEL.get(level);
        if (state == null) {
            return;
        }
        synchronized (state) {
            if (state.closed || state.active) {
                return;
            }
            state.active = true;
            if (!state.paused) {
                state.scheduleLocked(0L);
            }
        }
        if (ANNOUNCED.compareAndSet(false, true)) {
            ModZuozhi.LOGGER.info("[ChunkDriver] 区块距离驱动已启用：{} 线程，距离更新与新任务产生独立于世界 tick",
                    THREADS);
        }
    }

    /** 维度循环暂停/冻结/停机时暂停驱动，避免与保存阶段并发修改。 */
    public static void pause(ServerLevel level) {
        if (!ENABLED) {
            return;
        }
        State state = BY_LEVEL.get(level);
        if (state == null) {
            return;
        }
        synchronized (state) {
            state.paused = true;
            state.cancelPendingLocked();
        }
    }

    public static void resume(ServerLevel level) {
        if (!ENABLED) {
            return;
        }
        State state = BY_LEVEL.get(level);
        if (state == null) {
            return;
        }
        synchronized (state) {
            if (state.closed || !state.active || !state.paused) {
                return;
            }
            state.paused = false;
            if (!state.running) {
                state.scheduleLocked(0L);
            }
        }
    }

    /** 维度循环退役时停用驱动（世界可能随后关闭，由 ChunkMap.close 注销）。 */
    public static void deactivate(ServerLevel level) {
        if (!ENABLED) {
            return;
        }
        State state = BY_LEVEL.get(level);
        if (state == null) {
            return;
        }
        synchronized (state) {
            state.active = false;
            state.paused = false;
            state.wakeAgain = false;
            state.cancelPendingLocked();
        }
    }

    /** ticket / 玩家 / 视距等状态变更后唤醒对应维度的驱动。 */
    public static void wake(DistanceManager distanceManager) {
        if (!ENABLED || distanceManager == null) {
            return;
        }
        State state = BY_DISTANCE.get(distanceManager);
        if (state != null) {
            state.wake();
        }
    }

    /** 玩家 ticket 任务是否应在当前线程直接执行（仍由调用方持锁）。 */
    public static boolean inlineTicketTask(DistanceManager distanceManager) {
        if (!ENABLED || distanceManager == null) {
            return false;
        }
        State state = BY_DISTANCE.get(distanceManager);
        return state != null && state.inlineTickets();
    }

    /** 服务器停机收尾：关闭所有维度状态，停止接受迟到回调。 */
    public static synchronized void clear() {
        List<State> states;
        synchronized (BY_LEVEL) {
            states = new ArrayList<>(BY_LEVEL.values());
            BY_LEVEL.clear();
            BY_DISTANCE.clear();
        }
        for (State state : states) {
            state.close();
        }
    }

    // Called only by the world handoff barriers, never by the entity hot path.
    static boolean busy(ServerLevel level) {
        State state = BY_LEVEL.get(level);
        return state != null && state.busy();
    }

    static void whenIdle(ServerLevel level, Runnable action) {
        State state = BY_LEVEL.get(level);
        if (state != null) {
            synchronized (state) {
                if (state.busy()) {
                    state.idleAction = action;
                    return;
                }
            }
        }
        action.run();
    }

    public static void reset() {
        WAKES.reset();
        RUNS.reset();
        WORK_RUNS.reset();
        FAILED.reset();
        TOTAL_NANOS.reset();
        MAX_NANOS.set(0L);
    }

    public static String report() {
        long runs = Math.max(1L, RUNS.sum());
        int active = 0;
        int paused = 0;
        int waiting = 0;
        for (State state : BY_LEVEL.values()) {
            synchronized (state) {
                if (state.active) {
                    active++;
                    if (state.paused) {
                        paused++;
                    }
                    if (state.scheduled) {
                        waiting++;
                    }
                }
            }
        }
        return String.format(Locale.ROOT,
                "区块距离驱动：%s（线程 %d，维度 %d，活跃 %d / 暂停 %d / 待执行 %d，唤醒 %d，执行 %d，有更新 %d，失败 %d，均值 %.1f µs，峰值 %.1f µs）",
                ENABLED ? "开启" : "关闭", THREADS, BY_LEVEL.size(), active, paused, waiting,
                WAKES.sum(), RUNS.sum(), WORK_RUNS.sum(), FAILED.sum(),
                TOTAL_NANOS.sum() / 1000.0 / runs, MAX_NANOS.get() / 1000.0);
    }

    private static boolean invoke(State state) {
        ServerChunkCache source = (ServerChunkCache) state.level.getChunkSource();
        return ((ServerChunkCacheDistanceInvoker) (Object) source).modzuozhi$invokeRunDistanceUpdates();
    }

    // A cancelled ScheduledFuture may already be inside its Runnable, waiting for state.
    private static void run(State state, long epoch) {
        synchronized (state) {
            if (!state.scheduled || state.epoch != epoch || state.running) return;
            state.scheduled = false;
            state.pendingDelayNanos = -1L;
            state.future = null;
            if (state.closed || !state.active || state.paused) {
                return;
            }
            state.running = true;
            state.wakeAgain = false;
        }
        long start = System.nanoTime();
        boolean more = false;
        boolean failed = false;
        int iterations = 0;
        try {
            while (true) {
                if (!enabled(state.level)) {
                    break;
                }
                boolean changed;
                try {
                    changed = invoke(state);
                } catch (Throwable t) {
                    failed = true;
                    FAILED.increment();
                    ModZuozhi.LOGGER.error("[ChunkDriver] 区块距离更新异常", t);
                    break;
                }
                RUNS.increment();
                if (changed) {
                    WORK_RUNS.increment();
                }
                more = changed;
                iterations++;
                if (!more) {
                    break;
                }
                synchronized (state) {
                    if (state.closed || !state.active || state.paused) {
                        break;
                    }
                }
                if (iterations >= MAX_BURST_ITERS || System.nanoTime() - start >= MAX_BURST_NANOS) {
                    break;
                }
            }
        } finally {
            long elapsed = System.nanoTime() - start;
            TOTAL_NANOS.add(elapsed);
            MAX_NANOS.accumulateAndGet(elapsed, Math::max);
            synchronized (state) {
                state.running = false;
                if (state.closed || !state.active || state.paused) {
                    state.wakeAgain = false;
                } else {
                    boolean immediate = !failed && (more || state.wakeAgain);
                    state.wakeAgain = false;
                    state.scheduleLocked(immediate ? 0L : IDLE_POLL_NANOS);
                }
            }
            if (!state.active) state.notifyIdle();
        }
    }

    private static final class State {
        final ServerLevel level;
        final DistanceManager distanceManager;
        volatile boolean active;
        volatile boolean paused;
        volatile boolean closed;
        long epoch;
        int tickets;
        Runnable idleAction;
        boolean running;
        synchronized boolean busy() { return running || tickets != 0; }
        void notifyIdle() {
            Runnable action;
            synchronized (this) {
                if (busy()) return;
                action = idleAction;
                idleAction = null;
            }
            if (action != null) action.run();
        }
        boolean scheduled;
        boolean wakeAgain;
        long pendingDelayNanos = -1L;
        ScheduledFuture<?> future;

        State(ServerLevel level, DistanceManager distanceManager) {
            this.level = level;
            this.distanceManager = distanceManager;
        }

        boolean inlineTickets() {
            return active && !paused && !closed && enabled(level);
        }

        void wake() {
            synchronized (this) {
                if (closed || !active || paused) {
                    return;
                }
                WAKES.increment();
                if (running) {
                    wakeAgain = true;
                    return;
                }
                if (scheduled) {
                    if (pendingDelayNanos > 0L) {
                        cancelPendingLocked();
                        scheduleLocked(0L);
                    }
                    return;
                }
                scheduleLocked(0L);
            }
        }

        void scheduleLocked(long delayNanos) {
            if (closed || !active || paused || running || scheduled) {
                return;
            }
            scheduled = true;
            pendingDelayNanos = Math.max(0L, delayNanos);
            try {
                long token = ++epoch;
                future = POOL.schedule(() -> run(this, token), pendingDelayNanos, TimeUnit.NANOSECONDS);
            } catch (RejectedExecutionException e) {
                scheduled = false;
                pendingDelayNanos = -1L;
                future = null;
            }
        }

        void cancelPendingLocked() {
            ScheduledFuture<?> pending = future;
            if (pending != null) {
                pending.cancel(false);
            }
            future = null;
            scheduled = false;
            pendingDelayNanos = -1L;
        }

        void close() {
            synchronized (this) {
                closed = true;
                active = false;
                paused = false;
                wakeAgain = false;
                cancelPendingLocked();
            }
        }
    }

    /**
     * 替换 DistanceManager 的 mainThreadExecutor 派发：
     * 驱动激活时在持锁状态下直接执行 ticket 任务，否则退回原版主线程队列。
     */
    public static final class TicketExecutor implements Executor {
        private final DistanceManager owner;
        private final Executor delegate;

        public TicketExecutor(DistanceManager owner, Executor delegate) {
            this.owner = owner;
            this.delegate = delegate;
        }

        /** 原版主线程执行器（用于必须回到维度线程的区块提升调度）。 */
        public Executor original() {
            return this.delegate;
        }

        @Override
        public void execute(Runnable command) {
            State state = ENABLED ? BY_DISTANCE.get(owner) : null;
            if (state != null && state.inlineTickets()) {
                // Recheck admission under the same monitor as pause/deactivate.
                boolean admitted;
                synchronized (state) {
                    admitted = state.active && !state.paused && !state.closed;
                    if (admitted) state.tickets++;
                }
                if (admitted) {
                    try {
                        DistanceManagerLock lock = DistanceManagerLock.of(owner);
                        lock.lock();
                        try { command.run(); } finally { lock.unlock(); }
                    } finally {
                        synchronized (state) { state.tickets--; }
                        if (!state.active) state.notifyIdle();
                        state.wake();
                    }
                    return;
                }
            }
            delegate.execute(command);
        }
    }
}
