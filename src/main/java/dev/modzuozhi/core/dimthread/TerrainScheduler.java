package dev.modzuozhi.core.dimthread;

import dev.modzuozhi.ModZuozhi;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ChunkGenerationTask;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;

/**
 * 区块生成任务步进调度器（借鉴 C2ME 的「区块任务独立于世界 tick 驱动」思路）。
 * <p>
 * 原版 1.21.1 中 {@link ChunkGenerationTask#runUntilWait()} 的每次恢复都要经过
 * {@code ChunkMap.worldgenMailbox}（{@code ChunkTaskPriorityQueueSorter} 的处理器），
 * 且新建任务只有在维度 tick 执行 {@code runDistanceManagerUpdates → runGenerationTasks}
 * 时才会被投递。维度 tick 落后（低 TPS）时，新区块生成任务启动与状态机推进都会被拖慢。
 * <p>
 * 本类为每个维度维护独立的串行任务队列：
 * <ul>
 *     <li>任务在 {@code rescheduleChunkTask} 完成 {@code task.getAndSet} 之后立即提交，
 *         不再等待维度 tick；</li>
 *     <li>同一维度同一时刻只有一个 {@code runUntilWait} 在步进（保持原版 worldgen
 *         单线程状态机语义，避免 {@code acquireStatusBump} 并发冲突）；</li>
 *     <li>等待中的任务挂在阶段 Future 上，Future 完成后直接回到本维度队列，
 *         不占用线程，也不依赖世界 tick；</li>
 *     <li>实际地形 CPU（BIOMES/NOISE/SURFACE/CARVERS/FEATURES）仍由
 *         {@link TerrainCompute} 的独立低优先级池执行。</li>
 * </ul>
 * 步进线程使用独立小线程池，不与地形计算池共用，避免重计算阻塞状态机推进。
 * 可通过 {@code -Ddimensionalripper.disableTerrainScheduler=true} 完全退回原版 mailbox 路径。
 */
public final class TerrainScheduler {
    public static final boolean ENABLED = !Boolean.getBoolean("dimensionalripper.disableTerrainScheduler");

    private static final boolean GROUP = !Boolean.getBoolean("dimensionalripper.disableDependencyGroups");
    private static final LongAdder SHARED = new LongAdder(), IMMEDIATE = new LongAdder(), LISTENERS = new LongAdder();
    private static final int THREADS = Math.max(1, Math.min(4,
            Integer.getInteger("dimensionalripper.terrainSchedulerThreads",
                    Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() / 2)))));

    private static final ExecutorService POOL = createPool();

    private static final Object STATES_LOCK = new Object();
    private static final Map<ServerLevel, DimState> STATES = new WeakHashMap<>();

    private static final LongAdder STEPS = new LongAdder();
    private static final LongAdder FINISHED = new LongAdder();
    private static final LongAdder FAILED = new LongAdder();
    private static final LongAdder STEP_NANOS = new LongAdder();
    private static final AtomicInteger WAITING = new AtomicInteger();
    private static final AtomicInteger QUEUED = new AtomicInteger();
    private static final AtomicInteger PEAK_WAITING = new AtomicInteger();
    private static final java.util.concurrent.atomic.AtomicBoolean ANNOUNCED = new java.util.concurrent.atomic.AtomicBoolean();

    /** 由 ChunkMap mixin 实现，用于在静态方法里安全取得 ServerLevel。 */
    public interface LevelOwner {
        ServerLevel modzuozhi$terrainSchedulerLevel();
    }

    private static final ThreadLocal<Submission> RESCHEDULE = new ThreadLocal<>();

    private TerrainScheduler() {
    }

    private static ExecutorService createPool() {
        AtomicInteger id = new AtomicInteger();
        ThreadPoolExecutor pool = new ThreadPoolExecutor(THREADS, THREADS, 60L, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(), r -> {
                    Thread t = new Thread(r, "dimensionalripper-chunk-sched-" + id.incrementAndGet());
                    t.setDaemon(true);
                    t.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 1));
                    return t;
                });
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    private static ServerLevel levelOf(ChunkMap map) {
        if (map instanceof LevelOwner owner) {
            return owner.modzuozhi$terrainSchedulerLevel();
        }
        return null;
    }

    public static boolean enabled(ChunkMap map) {
        if (!ENABLED) {
            return false;
        }
        return enabled(levelOf(map));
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

    // Capture this call's task. Reading holder.task after getAndSet may instead
    // return a replacement or null and strand the cancelled task's references.
    public static final class Submission {
        private final Submission previous;
        private final ChunkMap map;
        private final Object status;
        private final long pos;
        private ChunkGenerationTask created;
        private Submission(ChunkMap map, Object status, long pos) {
            this.previous = RESCHEDULE.get();
            this.map = map;
            this.status = status;
            this.pos = pos;
        }
        public void capture(ChunkGenerationTask task) { created = task; }
        public void restore() {
            if (previous == null) RESCHEDULE.remove();
            else RESCHEDULE.set(previous);
        }
        public void publish() { if (created != null) submit(map, created); }
    }

    public static Submission beginReschedule(ChunkMap map, Object status, long pos) {
        Submission scope = new Submission(map, status, pos);
        RESCHEDULE.set(scope);
        return scope;
    }

    public static Submission matching(ChunkMap map, Object status, long pos) {
        Submission scope = RESCHEDULE.get();
        return scope != null && scope.created == null && scope.map == map
                && scope.status == status && scope.pos == pos ? scope : null;
    }

    public static void submit(ChunkMap map, ChunkGenerationTask task) {
        if (!ENABLED || task == null) {
            return;
        }
        ServerLevel level = levelOf(map);
        if (level == null) {
            return;
        }
        DimState state = stateFor(level);
        boolean schedule = false;
        synchronized (state) {
            if (state.closed || !state.owned.add(task)) {
                return;
            }
            state.queue.add(new Entry(task, priorityOf(task), state.seq++));
            QUEUED.incrementAndGet();
            if (!state.running) {
                state.running = true;
                schedule = true;
            }
        }
        if (schedule) {
            scheduleDrain(level, state);
        }
    }

    // Idle hint only. Never hold STATES_LOCK while acquiring a dimension monitor.
    static boolean hasOutstanding(ServerLevel level) {
        DimState state;
        synchronized(STATES_LOCK){state=STATES.get(level);}
        if(state==null)return false;
        synchronized(state){return !state.owned.isEmpty();}
    }

    private static DimState stateFor(ServerLevel level) {
        synchronized (STATES_LOCK) {
            return STATES.computeIfAbsent(level, l -> new DimState());
        }
    }

    private static int priorityOf(ChunkGenerationTask task) {
        try {
            return Math.max(0, Math.min(64, task.getCenter().getQueueLevel()));
        } catch (Throwable ignored) {
            return 64;
        }
    }

    private static void scheduleDrain(ServerLevel level, DimState state) {
        try {
            POOL.execute(() -> drain(level, state));
        } catch (RejectedExecutionException e) {
            // Preserve ownership and the single drain invariant on rejection.
            java.util.concurrent.ForkJoinPool.commonPool().execute(() -> drain(level, state));
        }
    }

    private static void drain(ServerLevel level, DimState state) {
        if (ANNOUNCED.compareAndSet(false, true)) {
            ModZuozhi.LOGGER.info("[TerrainScheduler] 区块生成任务调度器已启用：{} 线程，生成任务独立于世界 tick 驱动",
                    THREADS);
        }
        while (true) {
            Entry entry;
            boolean crowded;
            synchronized (state) {
                if (state.closed) {
                    state.running = false;
                    return;
                }
                entry = state.queue.poll();
                if (entry == null) {
                    state.running = false;
                    return;
                }
                crowded=state.queue.size()>=8;
                QUEUED.decrementAndGet();
            }
            ChunkGenerationTask task = entry.task;
            CompletableFuture<?> wait;
            long start = System.nanoTime();
            try {
                if (LayerMachine.ENABLED && (Object)task instanceof LayerMachine.Port port
                        && (entry.machine!=null || port.modzuozhi$compatible())) {
                    if(entry.machine==null)entry.machine=new LayerMachine();
                    wait=entry.machine.advance(port,crowded);
                } else wait = task.runUntilWait();
            } catch (Throwable t) {
                FAILED.increment();
                ModZuozhi.LOGGER.error("[TerrainScheduler] 区块生成任务步进异常", t);
                synchronized (state) {
                    state.owned.remove(task);
                }
                continue;
            } finally {
                STEP_NANOS.add(System.nanoTime() - start);
            }
            STEPS.increment();
            if (wait != null) {
                if (GROUP) suspend(level, state, entry, wait);
                else {
                    synchronized (state) {
                        if (state.closed) continue;
                        state.waiting++;
                        PEAK_WAITING.accumulateAndGet(WAITING.incrementAndGet(), Math::max);
                    }
                    LISTENERS.increment();
                    wait.whenComplete((value, error) -> resume(level, state, entry));
                }
            } else {
                FINISHED.increment();
                synchronized (state) {
                    state.owned.remove(task);
                }
            }
        }
    }

    // Entries are linked only while absent from the priority queue. Identity, not
    // coordinate, defines a dependency. No game code is executed by the callback.
    private static void suspend(ServerLevel level, DimState state, Entry entry, CompletableFuture<?> wait) {
        synchronized (state) {
            if (state.closed) return;
            if (wait.isDone()) {
                // Return to priority order even for a completed exceptional/cancelled future.
                enqueue(state,entry);
                QUEUED.incrementAndGet();
                IMMEDIATE.increment();
                return;
            }
            state.waiting++;
            PEAK_WAITING.accumulateAndGet(WAITING.incrementAndGet(), Math::max);
            Entry head=state.groups.get(wait);
            if (head != null && head.groupSize < 32) {
                head.groupSize++;
                entry.next=head.next;
                head.next=entry;
                SHARED.increment();
                return;
            }
            entry.groupSize=1;
            state.groups.put(wait,entry);
        }
        LISTENERS.increment();
        // Completion before registration is safe. Never resume recursively under the state monitor.
        wait.whenComplete((value,error)->releaseGroup(level,state,wait,entry));
    }

    private static void enqueue(DimState state,Entry entry) {
        entry.priority=priorityOf(entry.task);
        entry.seq=state.seq++;
        state.queue.add(entry);
    }

    private static void releaseGroup(ServerLevel level,DimState state,CompletableFuture<?> wait, Entry head) {
        boolean launch=false;
        synchronized (state) {
            if (state.closed) return;
            state.groups.remove(wait,head);
            // Restore FIFO for same-priority waiters. Batch at most 32 queue edits per lock.
            Entry previous=null, cursor=head.next;
            while(cursor!=null) {
                Entry next=cursor.next;
                cursor.next=previous;
                previous=cursor;
                cursor=next;
            }
            head.next=previous;
            int count=0;
            while(head!=null) {
                Entry next=head.next;
                head.next=null;
                enqueue(state,head);
                head=next;
                count++;
            }
            state.waiting-=count;
            WAITING.addAndGet(-count);
            QUEUED.addAndGet(count);
            if(!state.running) {
                state.running=true;
                launch=true;
            }
        }
        if(launch) scheduleDrain(level,state);
    }

    /** Future 完成后把任务重新放回所属维度的队列，必要时唤醒该维度 drain。 */
    private static void resume(ServerLevel level, DimState state, Entry entry) {
        ChunkGenerationTask task=entry.task;
        boolean schedule = false;
        synchronized (state) {
            if (state.closed) {
                state.owned.remove(task);
                return;
            }
            state.waiting--;
            WAITING.decrementAndGet();
            if (!state.owned.contains(task)) {
                return;
            }
            enqueue(state,entry);
            QUEUED.incrementAndGet();
            if (!state.running) {
                state.running = true;
                schedule = true;
            }
        }
        if (schedule) {
            scheduleDrain(level, state);
        }
    }

    /** 服务器停机收尾：关闭所有维度状态，停止接受迟到回调。 */
    // Keep a weak tombstone. Late callbacks must not create a second drain.
    public static void retire(ServerLevel level) {
        if (ENABLED) close(stateFor(level));
    }

    private static void close(DimState state) {
        synchronized (state) {
            state.closed = true;
            QUEUED.addAndGet(-state.queue.size());
            WAITING.addAndGet(-state.waiting);
            state.waiting = 0;
            state.groups.clear();
            state.queue.clear();
            state.owned.clear();
        }
    }

    public static void clear() {
        List<DimState> states;
        synchronized (STATES_LOCK) { states = new ArrayList<>(STATES.values()); }
        for (DimState state : states) close(state);
    }

    public static void reset() {
        SHARED.reset(); IMMEDIATE.reset(); LISTENERS.reset();
        STEPS.reset();
        FINISHED.reset();
        FAILED.reset();
        STEP_NANOS.reset();
        PEAK_WAITING.set(WAITING.get());
    }

    public static String report() {
        long steps = Math.max(1L, STEPS.sum());
        int poolActive = 0;
        int poolQueued = 0;
        if (POOL instanceof ThreadPoolExecutor tpe) {
            poolActive = tpe.getActiveCount();
            poolQueued = tpe.getQueue().size();
        }
        int dims;
        synchronized (STATES_LOCK) {
            dims = STATES.size();
        }
        return String.format(Locale.ROOT,
                "区块生成调度：%s（步进线程 %d，池活跃 %d / 排队 %d，维度 %d，队列中 %d，等待 Future %d / 峰值 %d），"
                        + "步进 %d，完成 %d，失败 %d，步进均值 %.1f µs，累计 %.1f ms",
                ENABLED ? "开启" : "关闭", THREADS, poolActive, poolQueued, dims,
                QUEUED.get(), WAITING.get(), PEAK_WAITING.get(),
                STEPS.sum(), FINISHED.sum(), FAILED.sum(),
                STEP_NANOS.sum() / 1000.0 / steps, STEP_NANOS.sum() / 1_000_000.0)
                + "\n依赖分组 " + GROUP + "，监听 " + LISTENERS.sum() + "，合并 " + SHARED.sum() + "，已就绪直排 " + IMMEDIATE.sum();
    }

    private static final class DimState {
        final PriorityQueue<Entry> queue = new PriorityQueue<>(
                Comparator.comparingInt((Entry e) -> e.priority).thenComparingLong(e -> e.seq));
        final Set<ChunkGenerationTask> owned = Collections.newSetFromMap(new IdentityHashMap<>());
        final IdentityHashMap<CompletableFuture<?>,Entry> groups=new IdentityHashMap<>();
        int waiting;
        boolean running;
        boolean closed;
        long seq;
    }

    private static final class Entry {
        final ChunkGenerationTask task;
        int priority, groupSize;
        long seq;
        Entry next;
        LayerMachine machine;

        Entry(ChunkGenerationTask task, int priority, long seq) {
            this.task = task;
            this.priority = priority;
            this.seq = seq;
        }
    }
}
