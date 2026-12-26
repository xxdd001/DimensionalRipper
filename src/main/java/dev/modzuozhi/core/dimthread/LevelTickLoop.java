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

import java.util.Iterator;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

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
public final class LevelTickLoop implements Runnable, java.util.concurrent.Executor {
    private static final Logger LOGGER = LogUtils.getLogger();

    private final ServerLevel level;
    private final ScheduledThreadPoolExecutor masterPool;

    /** 当前维度的玩家连接集合（玩家登录/断开时增删，见连接路由改造）。 */
    private final Set<Connection> connections = ConcurrentHashMap.newKeySet();

    /** 从主线程/跨线程投递回本 loop 执行的任务队列。 */
    private final Queue<Runnable> taskScope = new ConcurrentLinkedQueue<>();

    /** 本 loop 正在调度中的下一次 tick 任务。 */
    private volatile Future<?> currentTickTask;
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
        this.masterPool = masterPool;
    }

    public ServerLevel getLevel() {
        return this.level;
    }

    public boolean isTicking() {
        return this.ticking;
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
            Future<?> task = this.currentTickTask;
            if (task != null && !task.isCancelled()) {
                task.cancel(true);
            }
            if (!this.inRun) {
                // 尚未开始的任务被取消后不会再进入 run()，必须在这里清空引用
                this.currentTickTask = null;
            }
        }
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
            if (delayNanos <= 0L) {
                this.currentTickTask = this.masterPool.submit(this);
            } else {
                this.currentTickTask = this.masterPool.schedule(this, delayNanos, TimeUnit.NANOSECONDS);
            }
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
            Future<?> task = this.currentTickTask;
            if (task != null && !task.isCancelled()) {
                task.cancel(false);
            }
            if (!this.inRun) {
                // 待执行任务被取消后不会再进入 run()，清空引用；正在执行的任务由 run 的 finally 收口
                this.currentTickTask = null;
            }
            return true;
        }
    }

    /** 恢复本维度循环：立即重排下一拍（若当前仍有 run 在执行，则由其 finally 续排，不重复提交）。 */
    public void resume() {
        synchronized (this.scheduleLock) {
            if (!this.paused) {
                return;
            }
            this.paused = false;
            if (this.running && !this.inRun && this.currentTickTask == null) {
                scheduleLocked(0L);
            }
        }
    }

    public void addConnection(Connection connection) {
        this.connections.add(connection);
    }

    public void removeConnection(Connection connection) {
        this.connections.remove(connection);
    }

    @Override
    public void execute(java.lang.Runnable command) {
        this.taskScope.offer(command);
    }

    @Override
    public void run() {
        synchronized (this.scheduleLock) {
            // 暂停/停止期间若仍有取消失败/竞态残留的任务被执行，直接放弃本拍（不进入维度 tick，不续排）
            if (this.paused || !this.running) {
                this.currentTickTask = null;
                return;
            }
            this.inRun = true;
            this.ticking = true;
        }
        DimThreadCore.attach(Thread.currentThread(), this.level);

        MinecraftServer server = this.level.getServer();
        long nspt = server.tickRateManager().nanosecondsPerTick();
        if (server.tickRateManager().isSprinting()) {
            nspt = 0L;
        }

        long tickStart = System.nanoTime();
        long deadline = tickStart + nspt;
        try {
            DimThreadCore.swapThreadsAndRun(() -> {
                // 投递回本维度的任务在本维度 worker 上下文内执行（线程伪装生效，可安全访问本维度区块）。
                this.processPendingTasks();
                long workStart = System.nanoTime();
                this.internalTick();
                long idleNanos = this.drainChunkTasks(deadline);
                // 统计整个维度 loop 的实际工作时间（tick + 连接/区块发送 + 玩家包队列 + 区块任务排空），
                // 并扣除 drainChunkTasks 中主动等到 tick 截止线的空闲等待（parkNanos），避免空闲维度
                // 因“等到 50ms 预算结束”被统计成 19.7 TPS。不能只统计 internalTick：drainChunkTasks
                // 中的玩家移动包处理（handleMovePlayer/实体追踪）与区块排空同样是真实负载，漏计会让
                // 高负载下 TPS 虚高为 20。
                TpsTracker.recordDimension(this.level.dimension(),
                        System.nanoTime() - workStart - idleNanos);
            }, this.level, this.level.getChunkSource());
        } catch (Throwable t) {
            ModZuozhi.LOGGER.error("[DimThread] 维度 {} tick 异常", this.level.dimension().location(), t);
            FaultGuard.onDimTickFailure(t);
        } finally {
            synchronized (this.scheduleLock) {
                this.inRun = false;
                this.ticking = false;
                if (this.running && !this.paused) {
                    long remaining = Math.max(0L, deadline - System.nanoTime());
                    // 在锁内直接续排，与 pause/resume/kill 互斥，保证不会产生第二条并行 tick 链
                    scheduleLocked(remaining);
                } else {
                    this.currentTickTask = null;
                    if (!this.running) {
                        ModZuozhi.LOGGER.info("[DimThread] 维度 {} 独立循环已停止", this.level.dimension().location());
                    }
                }
            }
        }
    }

    /** 执行由 {@link #execute} 投递回来的主线程任务。 */
    private void processPendingTasks() {
        Runnable task;
        while ((task = this.taskScope.poll()) != null) {
            try {
                task.run();
            } catch (Throwable t) {
                ModZuozhi.LOGGER.error("[DimThread] 维度 {} 主线程任务异常", this.level.dimension().location(), t);
            }
        }
    }

    /**
     * 排空本维度区块源任务（距离更新 + 状态提升 + 生成调度 + 光照调度 + 队列）。
     * <p>
     * 原版主线程在 {@code waitUntilNextTick → pollTaskInternal → ServerChunkCache.pollTask} 期间会
     * <b>连续</b>排空这些任务，是区块加载吞吐量的主要来源。切到维度 loop 后主线程那份被
     * {@code ServerChunkCachePollMixin} 跳过，改由本 worker 独占；这里在本 tick 的剩余预算内等价地
     * 连续排空，直到无更多任务或预算耗尽，避免地形加载掉速、卡在未加载区块。
     */
    private long drainChunkTasks(long deadline) {
        ServerChunkCache chunkSource = this.level.getChunkSource();
        long now = System.nanoTime();
        // 低 TPS 时 internalTick 可能已超预算（deadline 已过），若直接退出会与区块加载形成「死亡螺旋」：
        // 区块不加载 → 实体/光照等待区块 → tick 更慢 → 更没有预算排空区块。因此给一个最低保证窗口。
        long effectiveDeadline = Math.max(deadline, now + 2_000_000L); // 最低 2ms
        boolean overBudget = now >= deadline;
        // 空闲轮询退避：无任务时从 0.1ms 指数退避到 1ms，有任务立即重置，降低空转唤醒开销。
        long idleBackoff = 100_000L;
        // 本拍在空闲等待（parkNanos）上花掉的时间，供 TPS 统计扣除。
        long idleNanos = 0L;
        while (this.running && System.nanoTime() < effectiveDeadline) {
            if (chunkSource.pollTask()) {
                idleBackoff = 100_000L;
                continue; // 有就绪任务，继续排空
            }
            // 区块任务空档期补排空一次玩家包（移动/交互等非命令包），减轻其在高负载下的延迟。
            ((IPlayerPacketQueue) this.level).modzuozhi$playerPacketQueue().drain();
            if (overBudget) {
                break; // 超预算窗口内不可忙等，避免继续占用 worker
            }
            // 正常预算内：区块生成是异步的，几毫秒内可能有后台任务完成回调；
            // 空闲时逐步放大退避上限至 1ms，避免 0.1ms 高频空轮询，同时保证管线不被饿死。
            long remaining = effectiveDeadline - System.nanoTime();
            if (remaining <= 0L) {
                break;
            }
            long parkStart = System.nanoTime();
            LockSupport.parkNanos(Math.min(idleBackoff, remaining));
            idleNanos += System.nanoTime() - parkStart;
            idleBackoff = Math.min(idleBackoff << 1, 1_000_000L); // 上限 1ms
        }
        return idleNanos;
    }

    /**
     * 一"拍"的维度内部 tick：排空玩家包（命令）→ 挂起刷新 → 时间同步 → level.tick →
     * 连接 tick（玩家 doTick）→ 区块发送 + 恢复刷新。注意：本阶段暂不把自动保存下沉到 loop，
     * 仍由主线程全局保存，避免与 {@code MinecraftServerSaveMixin} 双保存。
     */
    private void internalTick() {
        // 先排空玩家包队列（命令等），再进沉重的 level.tick：实体/AI 卡顿时命令仍能及时执行，
        // 不会像原来那样被饿死到 level.tick 结束（RETURN）才处理。
        ((IPlayerPacketQueue) this.level).modzuozhi$playerPacketQueue().drain();

        MinecraftServer server = this.level.getServer();
        this.tickCount++;

        for (Connection connection : this.connections) {
            ServerManager.ConnectionRoute route = DimThreadCore.MANAGER.getConnectionRoute(connection);
            if (route == null) {
                continue;
            }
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

        if (this.tickCount % 20 == 0) {
            ((dev.modzuozhi.mixin.MinecraftServerTimeSyncAccessor) server).modzuozhi$invokeSynchronizeTime(this.level);
        }

        EventHooks.fireLevelTickPre(this.level, () -> true);
        try {
            this.level.tick(() -> true);
        } catch (Throwable throwable) {
            ModZuozhi.LOGGER.error("[DimThread] 维度 {} tick 抛异常", this.level.dimension().location(), throwable);
        }
        EventHooks.fireLevelTickPost(this.level, () -> true);

        this.tickConnections();

        for (Connection connection : this.connections) {
            ServerManager.ConnectionRoute route = DimThreadCore.MANAGER.getConnectionRoute(connection);
            if (route == null) {
                continue;
            }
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
                handler.chunkSender.sendNextChunks(handler.player);
                handler.resumeFlushing();
            } finally {
                route.gate.unlock();
            }
        }
    }

    /** tick 本维度玩家的连接（正是这里触发原版 {@code ServerPlayer.doTick()}）。 */
    private void tickConnections() {
        Iterator<Connection> iterator = this.connections.iterator();
        while (iterator.hasNext()) {
            Connection connection = iterator.next();
            ServerManager.ConnectionRoute route = DimThreadCore.MANAGER.getConnectionRoute(connection);
            if (route == null) {
                iterator.remove();
                continue;
            }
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
                    iterator.remove();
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
                    iterator.remove();
                    connection.handleDisconnection();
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