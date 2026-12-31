package dev.modzuozhi.core.dimthread;

import com.mojang.logging.LogUtils;
import dev.modzuozhi.ModZuozhi;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketSendListener;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.common.ClientboundDisconnectPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.neoforged.neoforge.event.EventHooks;
import org.slf4j.Logger;

import java.util.function.BooleanSupplier;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * 维度独立 tick 循环（借鉴 Chlorophyll 的 {LevelTickLoop 思路，用我们自己的
 * {@link DimThreadCore#swapThreadsAndRun} 机制独立重写）。
 * <p>
 * <b>目标</b>：每个 {@link ServerLevel} 一个常驻循环，各自按 tick 预算独立排下一次 tick。
 * 某个维度 tick 慢（低 TPS）只会推迟它自己的下一次 tick，不再像旧「有界屏障」模型那样由
 * 主线程 {@code awaitCompletion()} 拖累其它维度，从而实现维度隔离。
 * <p>
 * 每个循环在一"拍"里打包三件事（对应原版 {@code tickChildren} 里逐维度的部分）：
 * <ol>
 *     <li>本维度 {@code level.tick()}；</li>
 *     <li>本维度玩家的连接 tick（原版玩家 {@code doTick()} 走的就是网络连接路径）；</li>
 *     <li>本维度玩家的区块发送 + 刷新恢复。</li>
 * </ol>
 * 全局部分（命令函数、全局连接监听、playerList 延迟广播、自动保存）仍留在主线程，
 * 见 {@code MinecraftServerDimMixin} 的后续改造。
 */
public final class LevelTickLoop implements java.util.concurrent.Executor {
    private static final Logger LOGGER = LogUtils.getLogger();

    private final ServerLevel level;
    private final String workerName;
    // Keep the scheduled ticket unique. Only the body after the epoch check is reusable.
    private final Runnable tickBody = () -> processSlice(true);
    private final Runnable maintenanceBody = () -> processSlice(false);
    private final ScheduledThreadPoolExecutor masterPool;

    /** 当前维度的玩家连接集合（玩家登录/断开时增删，见连接路由改造）。 */
    private record Binding(Connection connection, ServerManager.ConnectionRoute route) {}
    // Membership changes invalidate one snapshot. Route ownership is still checked under gate.
    private final java.util.HashMap<Connection, Binding> connections = new java.util.HashMap<>();
    private volatile Binding[] bindings;
    private Binding[] snapshot() {
        Binding[] cached = bindings;
        if (cached != null) return cached;
        synchronized (scheduleLock) {
            if (bindings == null) bindings = connections.values().toArray(Binding[]::new);
            return bindings;
        }
    }

    /** 从主线程/跨线程投递回本 loop 执行的任务队列。 */
    private final Queue<Runnable> taskScope = new ConcurrentLinkedQueue<>();

    /** 本 loop 正在调度中的下一次 tick 任务。 */
    private volatile ScheduledFuture<?> currentTickTask;
    /** 是否还在运行（false 表示已申请停止）。 */
    private volatile boolean running = true;
    /** 是否已启动过自排程（防止重复 schedule 出多个并列循环）。 */
    private volatile boolean scheduled = false;
    /** 是否正在执行一次 tick（health 检查用）。 */
    private volatile boolean ticking = false;
    /** 单机内嵌服务器暂停（ESC 菜单）时置 true：取消下一拍并不再自排，杜绝暂停/保存期间并行写区块。 */
    private volatile boolean paused = false;

    /**
     * 调度状态锁：串行化 schedule / pause / resume / kill 与 run 首尾的状态切换。
     * <p>
     * 没有这把锁时存在致命竞态：run 的 finally 里刚判断完「running 且未暂停」、还没把新任务
     * 写回 currentTickTask 的瞬间若发生 pause→resume，resume() 会再排一个任务；随后 finally
     * 又排一个，同一维度出现<b>两条并列 tick 链</b>并发 tick 同一 ServerLevel，轻则
     * {@code EntityTickList.forEach} 抛 "Only one concurrent iteration supported"、玩家 tick
     * 并发改 {@code SimpleCriterionTrigger} 触发 ConcurrentModificationException 把玩家踢出
     * （显示 Internal server error），重则区块/实体结构损坏。
     */
    private final Object scheduleLock = new Object();
    /** 是否有一个 run() 正在执行（从进入直到 finally 完成续排/清空决策），受 {@link #scheduleLock} 保护。 */
    private boolean inRun;

    /** 本循环独立的 tick 计数（用于每 20 tick 的时间同步）。 */
    private int tickCount;

    public LevelTickLoop(ServerLevel level, ScheduledThreadPoolExecutor masterPool) {
        this.level = level;
        this.workerName = DimThreadCore.workerName(level.dimension().location().getPath());
        this.masterPool = masterPool;
    }

    public ServerLevel getLevel() {
        return this.level;
    }

    public boolean isTicking() {
        return this.ticking || ChunkDriver.busy(this.level);
    }

    public boolean isRunning() {
        return this.running;
    }

    /** 是否已被主线程 {@code tickChildren} 启动过（即该 loop 已接管本维度 tick）。 */
    public boolean isScheduled() {
        return this.scheduled;
    }

    /** 申请停止自排程（维度卸载 / 服务器停机时调用）。 */
    public void kill() {
        synchronized (this.scheduleLock) {
            this.running = false;
            ScheduledFuture<?> task = this.currentTickTask;
            if (task != null && !task.isCancelled()) {
                task.cancel(false);
            }
            if (!this.inRun) {
                // 尚未开始的任务被取消后不会再进入 run()，必须在这里清空引用
                this.currentTickTask = null;
            }
        }
        progress.close();
        ChunkDriver.deactivate(this.level);
    }

    /**
     * 尝试排程下一拍：仅在运行中、未暂停、当前没有在执行的 run 且没有待执行任务时才提交。
     * 所有调用点（scheduleIfNeeded / resume / run 的 finally）都经过 {@link #scheduleLock}，
     * 保证同一 loop 任何时刻最多只有一条 tick 链。
     */
    public void schedule() {
        synchronized (this.scheduleLock) {
            if (!this.running || this.paused || this.inRun || this.currentTickTask != null) {
                return;
            }
            scheduleLocked(0L);
        }
    }

    /** 在已持有 {@link #scheduleLock} 的前提下提交下一拍（delayNanos &lt;= 0 表示立即执行）。 */
    private void scheduleLocked(long delayNanos) {
        try {
            long ticket = ++epoch;
            this.currentTickTask = masterPool.schedule(() -> runSlice(ticket),
                    Math.max(0L, delayNanos), TimeUnit.NANOSECONDS);
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            // masterPool 已被关闭（停机/降级/重启用）：放弃排程，run 内的 running 检查兜底
            this.currentTickTask = null;
        }
    }

    /** 每 tick 由主线程调用：保证本 loop 只启动一次自排程。 */
    public void scheduleIfNeeded() {
        synchronized (this.scheduleLock) {
            if (this.scheduled) {
                return;
            }
            this.scheduled = true;

            if (!this.running) return;
            ChunkDriver.activate(this.level);
        }
        this.schedule();
    }

    public boolean isPaused() {
        return this.paused;
    }

    /**
     * 暂停本维度循环（单机暂停场景调用）：置暂停标志并取消尚未开始的下一拍。
     * <p>
     * 正在执行的当前拍会自然跑完（其 finally 检查暂停后不再续排），随后维度 worker 完全停摆，
     * 不再有任何并行写入 LevelChunk 的随机tick/TE/实体，消灭「暂停/保存期间区块数据包序列化
     * 读到中间态 → 客户端解码越界 → 网络协议错误掉线」的竞态。
     *
     * @return true 表示本次调用真的暂停了循环；false 表示此前已处于暂停状态（调用方不应代为恢复）
     */
    public boolean pause() {
        synchronized (this.scheduleLock) {
            if (this.paused) {
                return false;
            }
            this.paused = true;
            this.rebaseDeadline = true;
            this.maintenanceTurn = false;
            epoch++;
            ScheduledFuture<?> task = this.currentTickTask;
            if (task != null && !task.isCancelled()) {
                task.cancel(false);
            }
            if (!this.inRun) {
                // 待执行任务被取消后不会再进入 run()，清空引用；正在执行的任务由 run 的 finally 收口
                this.currentTickTask = null;
            }
        }
        ChunkDriver.pause(this.level);
        return true;
    }

    /** 恢复本维度循环：立即重排下一拍（若当前仍有 run 在执行，则由其 finally 续排，不重复提交）。 */
    public void resume() {
        synchronized (this.scheduleLock) {
            if (!this.paused) {
                return;
            }
            this.paused = false;
            if (this.running && this.scheduled && !this.inRun && this.currentTickTask == null) {
                scheduleLocked(0L);
            }
        }
        ChunkDriver.resume(this.level);
    }

    private Runnable onIdle;
    private final Set<Long> pendingPlatforms = ConcurrentHashMap.newKeySet();

    void whenIdle(Runnable cleanup) {
        synchronized (scheduleLock) {
            if (inRun) {
                onIdle = cleanup;
                return;
            }
        }
        cleanup.run();
    }

    void releaseWorldReferences() {
        synchronized (scheduleLock) { connections.clear(); bindings = null; }
        sendWindow.release();
        taskScope.clear();
        pendingPlatforms.clear();
    }

    public void queuePlatform(long key, Runnable task) {
        if (pendingPlatforms.add(key) && !tryExecute(() -> {
            pendingPlatforms.remove(key);
            task.run();
        })) pendingPlatforms.remove(key);
    }

    public void addConnection(Connection connection) { tryAddConnection(connection, DimThreadCore.MANAGER.getOrCreateConnectionRoute(connection)); }

    boolean tryAddConnection(Connection connection, ServerManager.ConnectionRoute route) {
        synchronized (scheduleLock) {
            if (!running) return false;
            connections.put(connection, new Binding(connection, route));
            bindings = null;
            wake();
            return true;
        }
    }

    public void removeConnection(Connection connection) {
        synchronized (scheduleLock) {
            if (connections.remove(connection) != null) bindings = null;
        }
    }

    private void discard(Binding entry) {
        synchronized (scheduleLock) {
            if (connections.get(entry.connection) == entry) {
                connections.remove(entry.connection);
                bindings = null;
            }
        }
    }

    @Override
    public void execute(java.lang.Runnable command) {
        if (!tryExecute(command)) throw new java.util.concurrent.RejectedExecutionException("World loop stopped");
    }

    boolean tryExecute(Runnable command) {
        synchronized (scheduleLock) {
            if (!running) return false;
            taskScope.offer(command);
            wake();
            return true;
        }
    }

    /** Coalesce wakeups. Only bring maintenance forward, never the world tick deadline. */
    public void wake() {
        synchronized (scheduleLock) {
            if (!scheduled || paused || !running) return;
            if (inRun) {
                wakeRequested = true;
                return;
            }
            if (currentTickTask == null) return;
            if (currentTickTask.getDelay(TimeUnit.NANOSECONDS) > 500_000L && currentTickTask.cancel(false)) {
                scheduleLocked(0L);
            }
        }
    }

    private boolean wakeRequested;
    private boolean chunkBacklog;
    private boolean didWork;
    private final TerrainPacing pacing=new TerrainPacing();
    /** 下一拍是否强制作为纯维护拍执行（只推进区块/玩家包，不推进世界时间）。 */
    private boolean maintenanceTurn;

    // 只改变两拍之间的维护轮询间隔。持续空闲时退避，维度 deadline 仍然优先。
    long maintenanceDelay(boolean pending, boolean interactive, boolean worked) {
        long delay=pacing.delay(pending,interactive,worked);
        if(delay>2_000_000L){
            PerfStats p=PerfStats.current();
            if(p!=null)p.idle.increment();
        }
        return delay;
    }
    private long epoch;
    private long deadline;
    private static final boolean LEGACY_TIME = Boolean.getBoolean("dimensionalripper.unlimitedTime");
    private final BooleanSupplier hasTime = () -> LEGACY_TIME || deadline - System.nanoTime() > 0;
    private PerfStats.Stages stages;
    private boolean packetBacklog;
    final ProgressLane progress=new ProgressLane();
    private final ChunkPump interimPump=new ChunkPump();
    private long servicedAt;
    private final BooleanSupplier packetYield=this::progressDue;
    private final BooleanSupplier interimPoll=()->chunkQueuePoll();
    private boolean chunkQueuePoll(){return level.getChunkSource().pollTask();}
    private final BooleanSupplier stillActive=()->running && !paused;
    private ChunkPump.Queue chunkQueue(){
        Object map=level.getChunkSource().chunkMap;
        return map instanceof ChunkPump.Source owner && owner.modzuozhi$processor() instanceof ChunkPump.Queue q?q:null;
    }

    // Only inspect demand here. A packet handler may still own its view snapshot.
    private boolean progressDue(){
        if(!ProgressLane.ENABLED || !running || paused)return false;
        long now=System.nanoTime();
        if(servicedAt!=0 && now-servicedAt<5_000_000L)return false;
        if(!progress.pending()){
            if(!progress.allowProbe(now,servicedAt))return false;
            ChunkPump.Queue queue=chunkQueue();
            if(queue==null || !queue.modzuozhi$queued())return false;
            progress.requestPump();
        }
        return progress.due(now);
    }

    /** Called with no active packet, route gate, world tick or entity barrier. */
    private void terrainCheckpoint(boolean allowSend){
        if(!progressDue() || PlayerPacketQueue.isExecuting() || DistanceManagerLock.held()
                || DimThreadCore.MANAGER.scheduledOwner(level)!=this || !DimThreadCore.MANAGER.isActive(level.getServer()) || !FaultGuard.allows(level.dimension()))return;
        if(!allowSend && !progress.fullPending() && progress.sendPending())return;
        long start=System.nanoTime();
        long budget=progress.begin(start);
        if(budget<=0)return;
        long cpu=stages==null?-1:MaintenanceCpu.time();
        long until=start+budget;
        int early=0,steps=0,rounds=0;
        try{
            progress.serviced();
            boolean send=allowSend && ChunkMaintenance.ENABLED && progress.sendPending() && sendWindow.due(start);
            long pumpUntil=send?start+budget*2/3:until;
            boolean needPump=progress.fullPending() || !send;
            if(ProgressLane.PRIORITY && progress.fullPending()){
                early=progress.runReady(start+(pumpUntil-start)/2,stillActive);
            }
            var queue=chunkQueue();
            interimPump.begin();
            BooleanSupplier normal=interimPoll;
            while(needPump && steps<64 && running && !paused && System.nanoTime()-pumpUntil<0){
                if(!interimPump.step(queue,normal))break;
                steps++;
            }
            if(send && running && !paused && System.nanoTime()-until<0){
                sendMaintenance(until);
                rounds++;
            }
            didWork|=early+steps>0;
        }finally{
            long end=System.nanoTime();
            progress.end(end,early>0 || steps>0 || rounds>0);
            servicedAt=end;
            if(stages!=null){
                if(cpu>=0){
                    long used=MaintenanceCpu.time();
                    if(used>=cpu){stages.cpuSamples.increment();stages.maintenanceCpuNs.add(used-cpu);}
                }
                stages.checkpoints.increment();
                stages.earlyFull.add(early);
                stages.earlyPumps.add(steps);
                stages.earlySends.add(rounds);
                stages.progressNs.add(end-start);
                stages.maintenanceNs.add(end-start);
            }
        }
    }

    private void packets() {
        PlayerPacketQueue q = ((IPlayerPacketQueue) level).modzuozhi$playerPacketQueue();
        long start = stages == null ? 0 : System.nanoTime();
        int count=0;
        long excluded=0;
        do {
            int drained=q.drainBatch(4096-count,ProgressLane.ENABLED?packetYield:null);
            count+=drained;
            if(drained==0 || count>=4096 || q.isEmpty() || paused || !running)break;
            long before=stages==null?0:System.nanoTime();
            terrainCheckpoint(true);
            if(stages!=null){
                excluded+=System.nanoTime()-before;
                stages.packetCuts.increment();
            }
        }while(count<4096);
        packetBacklog = !q.isEmpty();
        if (stages != null && count > 0) {
            stages.packetNs.add(System.nanoTime() - start - excluded);
            stages.packets.add(count);
            if (packetBacklog) stages.backlogs.increment();
        }
    }

    private int extraTickets;
    private boolean overBudget;
    boolean reserveExtraTicket() {
        if (overBudget || extraTickets >= 32 || deadline - System.nanoTime() <= 0) return false;
        extraTickets++;
        return true;
    }
    void issuedExtraTicket() { if (stages != null) stages.tickets.increment(); }
    private boolean started;
    private long workNanos;
    private long lastStart;
    private int dimFailures;
    private int fineFailures;
    private long generation;

    /** 上一拍使用的 tick 周期（纳秒），用于检测 /tick rate 或冲刺状态变化并重新对齐节拍。 */
    private long lastTickPeriod = -1L;
    /** 暂停/恢复后要求下一拍从当前时间重新对齐 deadline，避免按暂停时长补 tick。 */
    private volatile boolean rebaseDeadline = true;
    /** 落后超过该阈值时放弃追帧、直接对齐当前时间，避免长时间卡顿后瞬间补大量 tick。 */
    private static final long MAX_CATCHUP_NANOS = TimeUnit.SECONDS.toNanos(1);
    /**
     * 区块维护每拍固定预算（纳秒）。原逻辑在 tick 超支时会把预算压到 200µs，
     * 导致低 TPS 下区块生成/加载被 tick 频率拖慢；固定预算让地形维护不再随 TPS 缩水。
     */
    private static final long CHUNK_MAINTENANCE_NS = Math.max(500_000L, Math.min(8_000_000L,
            Long.getLong("dimensionalripper.chunkMaintenanceNanos", 2_000_000L)));
    /** 低 TPS 落后且区块/玩家包仍有积压时，在两次世界 tick 之间插入一次纯维护拍。 */
    private static final boolean DECOUPLE_TERRAIN = !Boolean.getBoolean("dimensionalripper.disableTerrainDecouple");

    // A maintenance slice may pump chunks and packets, never advance world time early.
    private void runSlice(long ticket) {
        synchronized (scheduleLock) {
            if (ticket != epoch || paused || !running || inRun) return;
            wakeRequested = false;
            inRun = ticking = true;
        }
        chunkBacklog = false;
        didWork = false;
        long start = System.nanoTime();
        boolean tick = !started || start >= deadline;
        if (!tick) {
            // 正常维护拍（尚未到下一 tick 时间）：本拍已经推进维护，不需要再强制插入
            maintenanceTurn = false;
        } else if (DECOUPLE_TERRAIN && started && maintenanceTurn) {
            // 上一拍世界 tick 超支且区块/玩家包有积压：本拍改为纯维护拍，让地形管线继续推进
            tick = false;
            maintenanceTurn = false;
        }
        try {
            DimThreadCore.attachNamed(Thread.currentThread(), workerName);
            if (generation != FaultGuard.generation()) {
                generation = FaultGuard.generation();
                dimFailures = fineFailures = 0;
            }
            if (tick) {
                overBudget = started && !rebaseDeadline && lastTickPeriod > 0 && workNanos >= lastTickPeriod;
                progress.pressure(overBudget);
                if (started) TpsTracker.recordDimension(level.dimension(), workNanos, start - lastStart);
                boolean firstTick = !started;
                started = true;
                lastStart = start;
                workNanos = 0L;
                var rate = level.getServer().tickRateManager();
                long period = rate.isSprinting() ? 0L : rate.nanosecondsPerTick();
                if (firstTick || rebaseDeadline || period != lastTickPeriod || period <= 0L
                        || start - deadline > MAX_CATCHUP_NANOS) {
                    // 首拍 / 暂停恢复 / tick 速率或冲刺状态变化 / 落后过多：以当前时间重新对齐
                    deadline = start + period;
                    rebaseDeadline = false;
                } else {
                    // 固定节拍累加（同原版 nextTickTime）：本次唤醒晚到多少，下一次排程就自动补回，
                    // 不再把每次调度延迟都累加进 tick 周期（维度 TPS 长期少 0.3 的根因）
                    deadline += period;
                }
                lastTickPeriod = period;
            }
            PerfStats perf = PerfStats.current();
            stages = perf == null ? null : perf.stages(level.dimension());
            if (tick) {
                extraTickets = 0;
                if (stages != null) stages.ticks.increment();
            }
            if (stages != null) {
                PerfStats.OWNER.set(stages);
                if(!tick)stages.maintenanceSlices.increment();
            }
            DimThreadCore.runLevelSlice(tick ? tickBody : maintenanceBody, level, level.getChunkSource());
            if (tick) dimFailures = 0;
            if (DECOUPLE_TERRAIN && tick && running && !paused) {
                // 世界 tick 已经落后于节拍，且区块维护/玩家包没排空：下一拍让位给一次纯维护拍
                boolean behind = deadline - System.nanoTime() <= 0L;
                if (behind && (chunkBacklog || packetBacklog)) {
                    maintenanceTurn = true;
                }
            }
        } catch (Throwable t) {
            ModZuozhi.LOGGER.error("[DimThread] 维度 {} 执行失败", level.dimension(), t);
            if (++dimFailures == 3) FaultGuard.requestFallback(level.dimension() + " 连续执行失败");
        } finally {
            if (stages != null) PerfStats.OWNER.remove();
            boolean failed = FaultGuard.consumeFailedStage();
            if (tick) {
                fineFailures = failed ? fineFailures + 1 : 0;
                if (fineFailures == 5) FaultGuard.disableFine(level.dimension());
            }
            long now = System.nanoTime();
            workNanos += now - start;
            if (stages != null) {
                stages.workNs.add(now - start);
                if(!tick)stages.betweenNs.add(now-start);
            }
            stages = null;
            Runnable cleanup;
            synchronized (scheduleLock) {
                cleanup = onIdle;
                onIdle = null;
                inRun = ticking = false;
                currentTickTask = null;
                if (running && !paused) {
                    boolean pending = packetBacklog || chunkBacklog || !taskScope.isEmpty() || wakeRequested;
                    long poll = maintenanceDelay(pending,
                            !connections.isEmpty(), didWork || progress.fullPending() || progress.sendPending()
                            || pacing.retry() || DimThreadCore.MANAGER.isMainThreadChunkWait());
                    scheduleLocked(Math.min(deadline - System.nanoTime(), poll));
                }
            }
            if (cleanup != null) cleanup.run();
        }
    }

    private void processSlice(boolean tick) {
        processPendingTasks();
        if (running && !paused && tick) {
            terrainCheckpoint(true);
            if(running && !paused)internalTick();
        }
        if (!running || paused) return;
        // Keep the timer for unsignalled mailbox work. Never skip packet handling or a world tick.
        if (!tick && canOmitEmptyPump(System.nanoTime())) {
            if(stages!=null)stages.omittedPumps.increment();
            packets();
            return;
        }
        drainChunkTasks(deadline);
    }

    private boolean canOmitEmptyPump(long now) {
        if(!pacing.canCoalesce(now) || !DECOUPLE_TERRAIN || !ProgressLane.ENABLED ||
                overBudget || now>=deadline || didWork || packetBacklog || progress.pending() ||
                sendWindow.hasNext() || DimThreadCore.MANAGER.isMainThreadChunkWait())return false;
        ChunkPump.Queue queue=chunkQueue();
        return queue!=null && !queue.modzuozhi$queued() && ChunkDriver.enabled(level)
                && TerrainScheduler.enabled(level) && !TerrainScheduler.hasOutstanding(level);
    }

    private void processPendingTasks() {
        Runnable task;
        while (running && (task = this.taskScope.poll()) != null) {
            didWork = true;
            try {
                task.run();
            } catch (Throwable t) {
                ModZuozhi.LOGGER.error("[DimThread] 维度 {} 主线程任务异常", this.level.dimension().location(), t);
            }
        }
    }

    private final SendWindow sendWindow = new SendWindow();

    private final ChunkPump pump=new ChunkPump();
    private void drainChunkTasks(long deadline) {
        ServerChunkCache source = level.getChunkSource();
        long now = System.nanoTime();
        long budget = DECOUPLE_TERRAIN
                ? CHUNK_MAINTENANCE_NS
                : Math.min(2_000_000L, Math.max(200_000L, deadline - now));
        long until = now + budget;
        progress.serviced();
        if(ProgressLane.PRIORITY && ProgressLane.ENABLED && progress.fullPending() && !DistanceManagerLock.held()
                && FullChunkConversion.enabled(level) && DimThreadCore.MANAGER.scheduledOwner(level)==this){
            int early=progress.runReady(now+Math.min(200_000L,budget/5),stillActive);
            if(stages!=null)stages.earlyFull.add(early);
            didWork|=early>0;
        }
        chunkBacklog = false;
        long pollUntil = DECOUPLE_TERRAIN ? now + Math.max(300_000L, budget / 2) : until;
        pump.begin();
        ChunkPump.Queue queue = DECOUPLE_TERRAIN && ChunkPump.BURST>1
                && (Object)source.chunkMap instanceof ChunkPump.Source owner
                && owner.modzuozhi$processor() instanceof ChunkPump.Queue q ? q : null;
        BooleanSupplier normal=source::pollTask;
        long cpu=stages==null?-1:MaintenanceCpu.time();
        while (running && !paused && System.nanoTime() < pollUntil) {
            chunkBacklog = pump.step(queue,normal);
            if (!chunkBacklog) break;
            didWork = true;
        }
        if(pump.full>0)pacing.polled(now);
        if(stages!=null){
            stages.pollNs.add(System.nanoTime()-now);
            stages.polls.add(pump.full);
            stages.fastTasks.add(pump.direct);
            stages.emptyPolls.add(pump.empty);
            stages.queueMiss.add(pump.misses);
        }
        if (DECOUPLE_TERRAIN && running && !paused && ChunkMaintenance.ENABLED) {
            // 卸载/保存维护：独立预算，不再受世界 tick 的 hasTime 约束
            long unloadStart = System.nanoTime();
            if (unloadStart < until) {
                long unloadUntil = Math.min(until, unloadStart + Math.max(200_000L, budget / 4));
                boolean spare=TerrainPacing.COALESCE && !overBudget && deadline-unloadStart>2_000_000L;
                if (ChunkMaintenance.processUnloads(level, spare, () -> System.nanoTime() < unloadUntil && running && !paused)) {
                    long elapsed = System.nanoTime() - unloadStart;
                    if (stages != null) {
                        stages.unloadCalls.increment();
                        stages.unloadNs.add(elapsed);
                    }
                }
            }
            // 区块发送维护：按连接推进 sendNextChunks，不再被低 TPS 的 tick 频率限制
            long sendNow = System.nanoTime();
            if (sendWindow.due(sendNow) && sendNow < until) {
                if(!ProgressLane.ENABLED || pacing.shouldScan(sendNow,progress.sendPending(),sendWindow.hasNext())){
                    sendMaintenance(until);
                }else if(stages!=null)stages.skippedScans.increment();
            }
        }
        if (stages != null) {
            stages.maintenanceNs.add(System.nanoTime() - now);
            if(cpu>=0){
                long end=MaintenanceCpu.time();
                if(end>=cpu){stages.cpuSamples.increment();stages.maintenanceCpuNs.add(end-cpu);}
            }
        }
        servicedAt=System.nanoTime();
        if (running && !paused) packets();
    }

    /** 维护切片内按预算推进各连接的区块发送；只在维度线程执行，保证与世界 tick 串行。 */
    private void sendMaintenance(long deadline) {
        if (!running || paused) {
            return;
        }
        long start = System.nanoTime();
        boolean sent = false, retry=false;
        if(stages!=null)stages.sendScans.increment();
        Binding[] view=snapshot();
        progress.beginSend();
        sendWindow.begin(view,view.length);
        while (sendWindow.hasNext()) {
            if (!running || paused || System.nanoTime() >= deadline) break;
            Binding binding=view[sendWindow.take(view.length)];
            Connection connection = binding.connection;
            ServerManager.ConnectionRoute route = binding.route;
            if (!route.gate.tryLock()) {
                retry=true;
                continue;
            }
            try {
                if (route.level != this.level || !connection.isConnected()) {
                    continue;
                }
                if (!(connection.getPacketListener() instanceof ServerGamePacketListenerImpl handler)
                        || handler.player.serverLevel()!=level) continue;
                if (handler.chunkSender instanceof dev.modzuozhi.mixin.PlayerChunkSenderAccessor accessor
                        && accessor.modzuozhi$pendingChunks().isEmpty()) {
                    continue;
                }
                try {
                    handler.suspendFlushing();
                    handler.chunkSender.sendNextChunks(handler.player);
                    sent = true;
                    if(handler.chunkSender instanceof dev.modzuozhi.mixin.PlayerChunkSenderAccessor remaining
                            && !remaining.modzuozhi$pendingChunks().isEmpty())retry=true;
                } finally {
                    handler.resumeFlushing();
                }
            } finally {
                route.gate.unlock();
            }
        }
        pacing.scanned(start,retry,sendWindow.hasNext());
        sendWindow.finish(start,overBudget);
        if(sendWindow.hasNext())progress.markSend();
        if (sent) {
            long elapsed = System.nanoTime() - start;
            ChunkMaintenance.recordSend(elapsed);
            if (stages != null) {
                stages.sendMaintCalls.increment();
                stages.sendMaintNs.add(elapsed);
            }
            if (elapsed > 50_000L) {
                didWork = true;
            }
        }
    }

    private void internalTick() {
        packets();
        terrainCheckpoint(true);
        if (!running || paused) return;
        MinecraftServer server = this.level.getServer();
        this.tickCount++;

        for (Binding binding : snapshot()) {
            Connection connection = binding.connection;
            ServerManager.ConnectionRoute route = binding.route;
            // 主线程跨维度传送 / 命令传送会持 gate 并可能同步等待本维度区块 Future。
            // 这里绝不能阻塞等待 gate，否则本维度 loop 无法 tickConnections 之后的
            // drainChunkTasks，目标区块永远无法完成 → 主线程与维度 worker 互等死锁。
            // 抢不到说明主线程正在处理该连接，本拍直接跳过该连接即可（其余连接与区块任务照常推进）。
            if (!route.gate.tryLock()) {
                continue;
            }
            try {
                if (route.level == this.level && connection.isConnected()) {
                    ((ServerGamePacketListenerImpl) connection.getPacketListener()).suspendFlushing();
                }
            } finally {
                route.gate.unlock();
            }
        }

        try {
            if (this.tickCount % 20 == 0) {
                ((dev.modzuozhi.mixin.MinecraftServerTimeSyncAccessor) server).modzuozhi$invokeSynchronizeTime(this.level);
            }
            long start = stages == null ? 0 : System.nanoTime();
            EventHooks.fireLevelTickPre(this.level, hasTime);
            if (running) this.level.tick(hasTime);
            EventHooks.fireLevelTickPost(this.level, hasTime);
            if (stages != null) {
                long now = System.nanoTime();
                stages.worldNs.add(now - start);
                start = now;
            }
            terrainCheckpoint(false);
            if(stages!=null)start=System.nanoTime();
            if (running) this.tickConnections();
            if (stages != null) stages.connectionNs.add(System.nanoTime() - start);
        } finally {
            long start = stages == null ? 0 : System.nanoTime();
            finishConnections();
            if (stages != null) stages.sendNs.add(System.nanoTime() - start);
        }
    }

    private void finishConnections() {
        for (Binding binding : snapshot()) {
            Connection connection = binding.connection;
            ServerManager.ConnectionRoute route = binding.route;
            // 同上：主线程持 gate 期间跳过本连接，避免维度 worker 卡在 gate 上
            if (!route.gate.tryLock()) {
                continue;
            }
            try {
                // 连接可能已迁移到其它维度 loop：旧 loop 快照必须跳过，避免两个 worker 并发序列化同一区块
                if (route.level != this.level || !connection.isConnected()) {
                    continue;
                }
                ServerGamePacketListenerImpl handler = (ServerGamePacketListenerImpl) connection.getPacketListener();
                try {
                    if (running) handler.chunkSender.sendNextChunks(handler.player);
                } finally {
                    handler.resumeFlushing();
                }
            } finally {
                route.gate.unlock();
            }
        }
    }

    /** tick 本维度玩家的连接（正是这里触发原版 {@code ServerPlayer.doTick()}）。 */
    private void tickConnections() {
        for (Binding binding : snapshot()) {
            if (!running) break;
            Connection connection = binding.connection;
            ServerManager.ConnectionRoute route = binding.route;
            // 主线程可能正持有该连接的 gate 执行 changeDimension（内部同步等待本维度区块 Future）。
            // 若在此阻塞等 gate，本拍就无法进入 drainChunkTasks → 区块 Future 永不完成 → 死锁。
            // 抢锁失败仅跳过本连接这一拍（不 remove），让其它连接与区块系统继续推进；
            // 主线程完成传送并释放 gate 后下一拍自然恢复。
            if (!route.gate.tryLock()) {
                continue;
            }
            try {
                if (route.level != this.level) {
                    // 已迁移到其它维度 loop（旧迭代快照残留）：移出本 loop，绝不重复 tick
                    discard(binding);
                    continue;
                }
                if (connection.isConnected()) {
                    try {
                        connection.tick();
                    } catch (Exception e) {
                        // 区块未就绪类瞬时异常（玩家 tick 请求尚未加载的位置区块，常见于首次传送进
                        // 全新维度、玩家位置 ticket 尚未登记）：跳过本拍，下一 tick 区块就绪后自愈，
                        // 不执行断线（原行为会把玩家踢成 "Internal server error"）。
                        if (isChunkNotReady(e)) {
                            ModZuozhi.LOGGER.warn("维度 {} 玩家 tick 跳过（区块未就绪）：{}",
                                    this.level.dimension().location(), e.getMessage());
                            continue;
                        }
                        ModZuozhi.LOGGER.warn("维度 {} 玩家连接 tick 失败 {}",
                                this.level.dimension().location(), connection.getLoggableAddress(serverTelemetry()), e);
                        Component message = Component.literal("Internal server error");
                        connection.send(new ClientboundDisconnectPacket(message),
                                PacketSendListener.thenRun(() -> connection.disconnect(message)));
                        connection.setReadOnly();
                    }
                } else {
                    discard(binding);
                    // 只停止本维度的 tick。监听列表由服务器线程移除并触发断线回调。
                }
            } finally {
                route.gate.unlock();
            }
        }
    }

    /** 是否为"区块未就绪"（Chunk not there when requested）瞬时异常（遍历 cause 链）。 */
    private static boolean isChunkNotReady(Throwable t) {
        while (t != null) {
            if (t instanceof IllegalStateException
                    && t.getMessage() != null
                    && t.getMessage().contains("Chunk not there when requested")) {
                return true;
            }
            t = t.getCause();
        }
        return false;
    }

    private boolean serverTelemetry() {
        return this.level.getServer().logIPs();
    }
}