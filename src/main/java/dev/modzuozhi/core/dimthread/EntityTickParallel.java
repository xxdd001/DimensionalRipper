package dev.modzuozhi.core.dimthread;

import dev.modzuozhi.ModZuozhi;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Consumer;

/**
 * 实体 tick 细粒度并行的上下文管理（借鉴 MCMT/Async 思路，写我们自己的实现）。
 * <p>
 * 实体 tick 并行与方块实体/区块环境并行的关键区别：{@code ServerLevel.tick} 里对每个实体
 * 的 {@code guardEntityTick(...)} 调用位于 {@code entityTickList.forEach(...)} 的 lambda 内部，
 * 无法像 TE/区块那样在循环体内 {@code @Redirect}。因此这里用 <b>ThreadLocal 收集窗口</b>在
 * {@code ServerLevelEntityTickMixin} 的 {@code forEach} 前后建立/收口，再由
 * {@code EntityTickParallelMixin} 在 {@code guardEntityTick} 处收集实体。
 * <p>
 * <b>第14步（对齐 Async 零锁路线）</b>：实体移动、生成、移除的共享状态（{@code EntityLookup}、
 * {@code knownUuids}、{@code chunkVisibility}、section 存储）已全部并发化，不再需要全局锁
 * {@link #SECTION_LOCK} 保护。实体生命周期写入现在无锁并行，碰撞查询也走并行。
 * 仅保留 {@code EntitySection} 内容（{@code ClassInstanceMultiMap}）的分片读写锁保护内容遍历
 * 与增删的互斥（Async 未去掉分片锁，保留为安全边界；分片竞争在 256 片下极低，不是瓶颈）。
 */
public final class EntityTickParallel {
    // Only empty buffers may remain on a pooled thread between phases.
    private static final ThreadLocal<Batch> BATCH = new ThreadLocal<>();

    /** 分片锁数量（2 的幂）。越大锁竞争越小，内存开销约 256×对象头，可忽略。 */
    private static final int STRIPE_COUNT = 256;
    /** 分片读写锁数组：保护单个 {@code EntitySection} 的内容读写（{@code ClassInstanceMultiMap}）。 */
    private static final ReentrantReadWriteLock[] SECTION_LOCKS = new ReentrantReadWriteLock[STRIPE_COUNT];

    /** 每个维度独享分片门。阶段之间必须完成全部分片。 */
    private static final class EntityLane {
        final ShardGate gate = new ShardGate();
        final EntityBatchPolicy policy = new EntityBatchPolicy();
    }
    private static final ConcurrentHashMap<ResourceKey<?>, EntityLane> GATES = new ConcurrentHashMap<>();

    /**
     * 累计掉拍分片数（诊断 / status 展示）。
     * <p>
     * 观测型指标：{@link #tickShard} 中分片任务实际耗时 &gt; {@link ShardGate#TICK_BUDGET_NS}
     * （一 tick 预算）即计一次"该片本 tick 掉拍"——它没能在一拍时间内处理完本片负载（慢片）。
     * claim 抢占失败路径因阶段收口 {@link FineGrainScheduler.Barrier#await()} 会在本 tick 内等齐
     * 所有已提交分片，结构上不可达，仅保留作为兜底。
     */
    private static final LongAdder MISSED_SHARDS = new LongAdder();

    /** 实体分片并行的独立开关（默认开启；关闭时回退旧的批式 submitBatch 路径）。 */
    private static volatile boolean sharded = true;

    /**
     * 当前线程的锁配对栈：记录每次 lock 调用时<b>是否真正加了锁</b>，unlock 时弹出对应决定。
     * <p>
     * 背景：{@link #isLockDisabled()} 在「细粒度关闭且无残留子任务」时为 true（零锁纯串行）。
     * 但 {@code /dimensionalripper fine on|off} 运行期切换瞬间，该判定会在一次 lock→unlock 之间翻转：
     * lock 时跳过加锁、unlock 时却执行解锁 → 对未持有的锁 unlock，抛
     * {@code IllegalMonitorStateException: attempt to unlock read lock}（实测：大量村民 tick 时
     * 执行 {@code /dimensionalripper fine on} 触发）。用本栈把 lock 时的决定记录下来，unlock 严格按
     * 记录配对（支持嵌套，LIFO），无论 {@code isLockDisabled()} 是否翻转都保持一致。
     * <p>
     * 用每线程复用的原始位图栈 {@link LockStack} 实现（前 64 层零分配），避免旧实现每对顶层锁
     * 都因 {@code ThreadLocal.remove()} 重建 {@code ArrayDeque} 造成的热路径 GC 抖动。
     */
    private static final ThreadLocal<LockStack> LOCK_STACK = ThreadLocal.withInitial(LockStack::new);

    static {
        for (int i = 0; i < STRIPE_COUNT; i++) {
            SECTION_LOCKS[i] = new ReentrantReadWriteLock();
        }
    }

    private EntityTickParallel() {
    }

    /**
     * 将 section key（{@code SectionPos.asLong(x,y,z)}）映射到分片索引。
     * 使用乘散列取高位，保证相邻 section 均匀分布到不同分片。
     */
    private static int stripe(long sectionKey) {
        long hash = sectionKey * 0x9E3779B97F4A7C15L;
        return (int) (hash >>> 32) & (STRIPE_COUNT - 1);
    }

    /** 对指定 section 分片加<b>写</b>锁（内容增删，独占）；记录配对决定。 */
    public static void lockSection(long sectionKey) {
        boolean locked = !isLockDisabled();
        LOCK_STACK.get().push(locked);
        if (locked) {
            SECTION_LOCKS[stripe(sectionKey)].writeLock().lock();
        }
    }

    /** 对指定 section 分片解<b>写</b>锁；严格按 lock 时的配对决定解锁。 */
    public static void unlockSection(long sectionKey) {
        if (popLocked()) {
            SECTION_LOCKS[stripe(sectionKey)].writeLock().unlock();
        }
    }

    /** 对指定 section 分片加<b>读</b>锁（内容遍历/查询，共享）；记录配对决定。 */
    public static void lockSectionRead(long sectionKey) {
        boolean locked = !isLockDisabled();
        LOCK_STACK.get().push(locked);
        if (locked) {
            SECTION_LOCKS[stripe(sectionKey)].readLock().lock();
        }
    }

    /** 对指定 section 分片解<b>读</b>锁；严格按 lock 时的配对决定解锁。 */
    public static void unlockSectionRead(long sectionKey) {
        if (popLocked()) {
            SECTION_LOCKS[stripe(sectionKey)].readLock().unlock();
        }
    }

    /** 弹出本线程最近一次 lock 的配对决定（LIFO）；栈空视为未加锁（防御）。 */
    private static boolean popLocked() {
        return LOCK_STACK.get().pop();
    }

    /**
     * 每线程复用的原始位图栈：前 64 层仅用 {@code long bits} 位运算，零分配；
     * 超过 64 层再按需扩容到 {@code boolean[]}（常规 AI/section 嵌套远达不到该深度）。
     * <p>
     * 不调用 {@code ThreadLocal.remove()}：工作线程数量有限且长期存活，保留实例可让热路径
     * 完全无分配（借鉴社区 PR #2 的实现思路）。
     */
    private static final class LockStack {
        private long bits;
        private int depth;
        private boolean[] overflow;

        void push(boolean locked) {
            int d = this.depth;
            if (d < 64) {
                long mask = 1L << d;
                if (locked) {
                    this.bits |= mask;
                } else {
                    this.bits &= ~mask;
                }
            } else {
                int idx = d - 64;
                if (this.overflow == null) {
                    this.overflow = new boolean[16];
                } else if (idx >= this.overflow.length) {
                    this.overflow = Arrays.copyOf(this.overflow, this.overflow.length << 1);
                }
                this.overflow[idx] = locked;
            }
            this.depth = d + 1;
        }

        boolean pop() {
            int d = this.depth;
            if (d <= 0) {
                return false;
            }
            d--;
            this.depth = d;
            if (d < 64) {
                return (this.bits & (1L << d)) != 0L;
            }
            return this.overflow[d - 64];
        }
    }

    /**
     * 是否应跳过锁（零开销纯串行）。
     * <p>
     * 锁的唯一目的是保护<b>并行子任务</b>对 {@code EntitySection} 的并发增删。而子任务是否
     * 并行由 {@link FineGrainScheduler#isEnabled()} 决定（{@code submitBatch} 关闭时同步串行）。
     * 因此锁的启用必须与细粒度并行开关<b>一致</b>：若这里跟随全局 {@code ModZuozhi.ENABLED}，
     * 会出现"全局 off → 锁被跳过，但细粒度仍开 → 子任务并行增删而主线程无锁遍历"的
     * {@code ConcurrentModificationException} 竞态（已实测崩溃）。
     * <p>
     * <b>残留保护</b>：关闭细粒度（{@code /dimensionalripper fine off}、{@code /dimensionalripper off}、
     * FaultGuard 降级）瞬间，{@code SUB_POOL} 里可能仍有<b>已提交未跑完</b>的实体子任务；
     * 它们与退化为串行的维度 tick / 主线程并发改 {@code EntitySection}。因此只要还存在残留
     * 子任务（{@link FineGrainScheduler#activeSubTasks()} &gt; 0），锁就必须保持启用，直到
     * 屏障确认任务完成后才回到零锁纯串行。
     * <p>
     * 注意：本判定可能随时间变化（{@code fine on|off} 切换）。lock/unlock 的<b>配对一致性</b>
     * 由 {@link #LOCK_STACK} 保证——lock 时快照本判定，unlock 严格按快照执行，不会因判定
     * 在两次调用间翻转而对未持有的锁 unlock。
     */
    public static boolean isLockDisabled() {
        return !FineGrainScheduler.isEnabled() && FineGrainScheduler.activeSubTasks() == 0;
    }

    public static boolean collecting() {
        Batch batch = BATCH.get();
        return batch != null && batch.collecting;
    }

    /** 实体分片并行开关（默认开启；关闭时回退旧的批式 {@code submitBatch} 路径）。 */
    public static boolean isSharded() {
        return sharded;
    }

    public static void setSharded(boolean value) {
        sharded = value;
        ModZuozhi.LOGGER.info("[EntityTick] 分片并行（实体/TE/区块环境）已切换为 {}", value ? "开启" : "关闭");
    }

    /** 累计掉拍分片数（诊断 / {@code status} 展示；观测型，见 {@link #MISSED_SHARDS}）。 */
    public static long missedShards() {
        return MISSED_SHARDS.sum();
    }

    private static final class Batch {
        final List<Entity> entities = new ArrayList<>();
        final ShardBuffers<Entity> shards = new ShardBuffers<>();
        // Slot readers finish before release(). Cache only the slot number and this emptyable batch.
        private Runnable[] jobs;
        Runnable job(int slot) {
            if (jobs == null) jobs = new Runnable[ShardGate.SHARDS];
            Runnable job = jobs[slot];
            if (job == null) jobs[slot] = job = () -> tickShard(shards.part(slot), consumer);
            return job;
        }
        MinecraftServer server;
        Consumer<Entity> consumer;
        ResourceKey<Level> dimension;
        Batch parent;
        boolean collecting;
        boolean inUse;

        void release() {
            if (parent != null) {
                BATCH.set(parent);
                return;
            }
            if (entities.size() > 65536) {
                BATCH.remove();
                return;
            }
            entities.clear();
            shards.clear();
            server = null;
            consumer = null;
            dimension = null;
            inUse = false;
        }
    }

    public static void collect(MinecraftServer server, Consumer<Entity> consumer, Entity entity) {
        Batch batch = BATCH.get();
        if (batch.entities.isEmpty()) {
            batch.server = server;
            batch.consumer = consumer;
            batch.dimension = entity.level().dimension();
        }
        batch.entities.add(entity);
    }

    /** Collection is independent of the barrier. Reentry must never borrow live slots. */
    public static void begin() {
        Batch batch = BATCH.get();
        if (batch == null || batch.inUse) {
            Batch fresh = new Batch();
            fresh.parent = batch;
            BATCH.set(fresh);
            batch = fresh;
        }
        batch.inUse = batch.collecting = true;
    }

    public static void end() {
        Batch batch = BATCH.get();
        if (batch == null || !batch.collecting) return;
        batch.collecting = false;
        try {
            if (batch.entities.isEmpty()) return;
            PerfStats.Stages stats = PerfStats.owner();
            if (stats != null) stats.collected.add(batch.entities.size());
            int size = batch.entities.size();
            int groups = AdaptiveBatch.groups(size, 32, ShardGate.SHARDS);
            boolean split = sharded;
            EntityLane lane = groups == 1 || !split ? null :
                    GATES.computeIfAbsent(batch.dimension, key -> new EntityLane());
            EntityBatchPolicy policy = null;
            if (EntityBatchPolicy.ENABLED && batch.parent == null) {
                if (lane != null && size <= EntityBatchPolicy.LIMIT) policy = lane.policy;
                else if (lane != null) lane.policy.reset();
            }
            boolean direct = groups == 1 || policy != null && policy.chooseDirect(size);
            long start = policy != null || stats != null ? System.nanoTime() : 0;
            if (direct) tickShard(batch.entities, batch.consumer);
            else dispatch(batch, groups, stats, lane);
            if (policy != null || stats != null) {
                long elapsed = System.nanoTime() - start;
                if (policy != null) policy.observe(size, direct, elapsed);
                if (stats != null) stats.entityBatch(direct, split, size, elapsed);
            }
        } finally {
            batch.release();
        }
    }

    private static void dispatch(Batch batch, int groups, PerfStats.Stages stats, EntityLane lane) {
        FineGrainScheduler.Barrier barrier = FineGrainScheduler.beginBarrier(batch.dimension);
        try {
            if (lane == null) {
                int jobs = barrier.submitCountedBatch(batch.server, batch.entities, batch.consumer);
                if (stats != null) stats.fixedJobs.add(jobs);
                return;
            }
            ShardGate gate = lane.gate;
            groups = barrier.plan(gate, batch.entities.size(), groups);
            int capacity = batch.entities.size() / groups + 1;
            for (int index = 0; index < batch.entities.size(); index++) {
                Entity entity = batch.entities.get(index);
                int slot = entity.getId() & (groups - 1);
                batch.shards.add(slot, entity, capacity);
            }
            int jobs = 0;
            for (int i = 0; i < groups; i++) {
                List<Entity> part = batch.shards.part(i);
                if (part == null) continue;
                Runnable job = batch.entities.size() <= EntityBatchPolicy.LIMIT
                        ? batch.job(i) : () -> tickShard(part, batch.consumer);
                if (!gate.tryAcquire(i)) throw new IllegalStateException("Entity shard still active");
                barrier.submitShard(batch.server, gate, i, job);
                jobs++;
            }
            if (stats != null) stats.shardJobs.add(jobs);
        } finally {
            long start = stats == null ? 0 : System.nanoTime();
            barrier.await();
            if (stats != null) {
                long now = System.nanoTime();
                stats.joinNs.add(now - start);
                start = now;
            }
            barrier.drain();
            if (stats != null) stats.commitNs.add(System.nanoTime() - start);
        }
    }

    private static final LongAdder TICKED = new LongAdder();
    public static long ticked() { return TICKED.sum(); }

    /** 分片内逐实体 tick：单实体异常隔离（与批式路径语义一致），异常计入 FaultGuard。 */
    static void tickShard(List<Entity> entities, Consumer<Entity> consumer) {
        long t0 = System.nanoTime();
        int completed = 0;
        for (Entity entity : entities) {
            try {
                if (!entity.isRemoved()) {
                    consumer.accept(entity);
                    completed++;
                }
            } catch (Throwable t) {
                ModZuozhi.LOGGER.error("[EntityTick] 实体分片子任务异常", t);
                FaultGuard.isolate(entity.getType());
            }
        }
        TICKED.add(completed);
        // 观测型掉拍：本片负载没能在单 tick 预算内处理完（慢片），累计一次。
        if (System.nanoTime() - t0 > ShardGate.TICK_BUDGET_NS) {
            MISSED_SHARDS.increment();
        }
    }
    static void forget(Object key) { GATES.remove(key); }
}
