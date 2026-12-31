package dev.modzuozhi.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.modzuozhi.core.dimthread.ChunkDriver;
import dev.modzuozhi.core.dimthread.DistanceManagerLock;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.DistanceManager;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.Ticket;
import net.minecraft.server.level.TicketType;
import net.minecraft.util.thread.ProcessorHandle;
import net.minecraft.world.level.ChunkPos;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.concurrent.Executor;
import java.util.function.Consumer;

/**
 * {@code DistanceManager}（区块 ticket 调度）并发保护。
 * <p>
 * 维度并行下，维度 worker / 细粒度 subtask 的 {@code getChunk} 会在同步路径里调用
 * {@code addTicket/removeTicket} 修改 ticket，而主线程 executor 里的
 * {@code PlayerTicketTracker.onLevelChange}（玩家移动/跨维度传送触发）也在修改同一
 * {@code DistanceManager}，两者并发导致内部 {@code SortedArraySet.first()} 读到空集等
 * NPE 竞态。
 * <p>
 * 这里的锁覆盖所有 ticket 写操作、tracker 读操作与 runAllUpdates，使「维度侧 getChunk 的
 * ticket 修改」「玩家 ticket 变更」「独立 {@link ChunkDriver} 距离传播」全部互斥。
 * <p>
 * 另外把玩家 ticket 节流器的执行器替换为 {@link ChunkDriver.TicketExecutor}：
 * 驱动激活时 ticket 变更在持锁状态下直接执行，不再排到维度线程的 mainThreadProcessor 队列，
 * 从而玩家移动产生的新区块需求不依赖维度 tick 的 poll 频率。
 */
@Mixin(DistanceManager.class)
public class DistanceManagerMixin implements DistanceManagerLock.Owner {
    @Unique private final DistanceManagerLock modzuozhi_guard = DistanceManagerLock.create();
    @Unique private Executor modzuozhi_ticketExecutor;

    @Shadow @Final @Mutable private Executor mainThreadExecutor;

    @Override
    public DistanceManagerLock modzuozhi_distanceLock() {
        return modzuozhi_guard;
    }

    @WrapOperation(method = "<init>",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/util/thread/ProcessorHandle;of(Ljava/lang/String;Ljava/util/function/Consumer;)Lnet/minecraft/util/thread/ProcessorHandle;"))
    @SuppressWarnings("unchecked")
    private ProcessorHandle<Runnable> modzuozhi_wrapTicketHandle(
            String name, Consumer<Runnable> executor, Operation<ProcessorHandle<Runnable>> original) {
        DistanceManager self = (DistanceManager) (Object) this;
        ChunkDriver.TicketExecutor wrapped = new ChunkDriver.TicketExecutor(self, executor::accept);
        this.modzuozhi_ticketExecutor = wrapped;
        return original.call(name, (Consumer<Runnable>) wrapped::execute);
    }

    @Inject(method = "<init>", at = @At("RETURN"))
    private void modzuozhi_installTicketExecutor(CallbackInfo ci) {
        Executor wrapped = this.modzuozhi_ticketExecutor;
        if (wrapped == null) {
            wrapped = new ChunkDriver.TicketExecutor((DistanceManager) (Object) this, this.mainThreadExecutor);
        }
        this.mainThreadExecutor = wrapped;
    }

    /** 嵌套调用（如 addRegionTicket → addTicket）只在最外层锁释放后唤醒一次驱动。 */
    private void modzuozhi_wake() {
        if (!DistanceManagerLock.held()) {
            ChunkDriver.wake((DistanceManager) (Object) this);
        }
    }

    @WrapMethod(method = "addTicket(JLnet/minecraft/server/level/Ticket;)V")
    private void modzuozhi_lockAddTicket(long chunkPos, Ticket<?> ticket, Operation<Void> original) {
        modzuozhi_guard.lock();
        try {
            original.call(chunkPos, ticket);
        } finally {
            modzuozhi_guard.unlock();
        }
        modzuozhi_wake();
    }

    @WrapMethod(method = "removeTicket(JLnet/minecraft/server/level/Ticket;)V")
    private void modzuozhi_lockRemoveTicket(long chunkPos, Ticket<?> ticket, Operation<Void> original) {
        modzuozhi_guard.lock();
        try {
            original.call(chunkPos, ticket);
        } finally {
            modzuozhi_guard.unlock();
        }
        modzuozhi_wake();
    }

    @WrapMethod(method = "addTicket(Lnet/minecraft/server/level/TicketType;Lnet/minecraft/world/level/ChunkPos;ILjava/lang/Object;)V")
    private void modzuozhi_lockAddTicketTyped(
            TicketType<?> type, ChunkPos pos, int level, Object key, Operation<Void> original) {
        modzuozhi_guard.lock();
        try {
            original.call(type, pos, level, key);
        } finally {
            modzuozhi_guard.unlock();
        }
        modzuozhi_wake();
    }

    @WrapMethod(method = "removeTicket(Lnet/minecraft/server/level/TicketType;Lnet/minecraft/world/level/ChunkPos;ILjava/lang/Object;)V")
    private void modzuozhi_lockRemoveTicketTyped(
            TicketType<?> type, ChunkPos pos, int level, Object key, Operation<Void> original) {
        modzuozhi_guard.lock();
        try {
            original.call(type, pos, level, key);
        } finally {
            modzuozhi_guard.unlock();
        }
        modzuozhi_wake();
    }

    @WrapMethod(method = "addRegionTicket")
    private void modzuozhi_lockAddRegionTicket(
            TicketType<?> type, ChunkPos pos, int level, Object key, Operation<Void> original) {
        modzuozhi_guard.lock();
        try {
            original.call(type, pos, level, key);
        } finally {
            modzuozhi_guard.unlock();
        }
        modzuozhi_wake();
    }

    @WrapMethod(method = "removeRegionTicket")
    private void modzuozhi_lockRemoveRegionTicket(
            TicketType<?> type, ChunkPos pos, int level, Object key, Operation<Void> original) {
        modzuozhi_guard.lock();
        try {
            original.call(type, pos, level, key);
        } finally {
            modzuozhi_guard.unlock();
        }
        modzuozhi_wake();
    }

    @WrapMethod(method = "updateChunkForced")
    private void modzuozhi_lockUpdateChunkForced(ChunkPos pos, boolean add, Operation<Void> original) {
        modzuozhi_guard.lock();
        try {
            original.call(pos, add);
        } finally {
            modzuozhi_guard.unlock();
        }
        modzuozhi_wake();
    }

    @WrapMethod(method = "removeTicketsOnClosing")
    private void modzuozhi_lockRemoveTicketsOnClosing(Operation<Void> original) {
        modzuozhi_guard.lock();
        try {
            original.call();
        } finally {
            modzuozhi_guard.unlock();
        }
        modzuozhi_wake();
    }

    /**
     * 维度循环模型下，主线程 {@code ServerChunkCache.pollTask} 与维度 worker 的
     * {@code level.tick → ServerChunkCache.tick} 会<b>并发</b>调用 {@code runAllUpdates}，
     * 遍历 {@code chunksToUpdateFutures}（普通 HashSet）时抛 {@code ConcurrentModificationException}。
     * 用同一把锁串行化，彻底消除该竞态。
     */
    @WrapMethod(method = "runAllUpdates")
    private boolean modzuozhi_lockRunAllUpdates(ChunkMap chunkMap, Operation<Boolean> original) {
        modzuozhi_guard.lock();
        try {
            return original.call(chunkMap);
        } finally {
            modzuozhi_guard.unlock();
        }
    }

    /** {@code purgeStaleTickets} 无锁遍历 + 修改 {@code tickets}，与主线程 ticket 写并发时需要串行化。 */
    @WrapMethod(method = "purgeStaleTickets")
    private void modzuozhi_lockPurgeStaleTickets(Operation<Void> original) {
        modzuozhi_guard.lock();
        try {
            original.call();
        } finally {
            modzuozhi_guard.unlock();
        }
        modzuozhi_wake();
    }

    /** 玩家登录/跨维度在 worker 或主线程改 {@code playersPerChunk}，与 runAllUpdates 并发时串行化。 */
    @WrapMethod(method = "addPlayer")
    private void modzuozhi_lockAddPlayer(SectionPos pos, ServerPlayer player, Operation<Void> original) {
        modzuozhi_guard.lock();
        try {
            original.call(pos, player);
        } finally {
            modzuozhi_guard.unlock();
        }
        // The outer ChunkMap mutation still holds the reentrant distance lock.
        // Signal now; the driver acquires the same lock before reading the final state.
        if (ChunkDriver.FAST_PLAYER_WAKE) ChunkDriver.wake((DistanceManager)(Object)this);
        else modzuozhi_wake();
    }

    @WrapMethod(method = "removePlayer")
    private void modzuozhi_lockRemovePlayer(SectionPos pos, ServerPlayer player, Operation<Void> original) {
        modzuozhi_guard.lock();
        try {
            original.call(pos, player);
        } finally {
            modzuozhi_guard.unlock();
        }
        // The outer ChunkMap mutation still holds the reentrant distance lock.
        // Signal now; the driver acquires the same lock before reading the final state.
        if (ChunkDriver.FAST_PLAYER_WAKE) ChunkDriver.wake((DistanceManager)(Object)this);
        else modzuozhi_wake();
    }

    @WrapMethod(method = "updatePlayerTickets")
    private void modzuozhi_lockUpdatePlayerTickets(int viewDistance, Operation<Void> original) {
        modzuozhi_guard.lock();
        try {
            original.call(viewDistance);
        } finally {
            modzuozhi_guard.unlock();
        }
        // The outer ChunkMap mutation still holds the reentrant distance lock.
        // Signal now; the driver acquires the same lock before reading the final state.
        if (ChunkDriver.FAST_PLAYER_WAKE) ChunkDriver.wake((DistanceManager)(Object)this);
        else modzuozhi_wake();
    }

    @WrapMethod(method = "updateSimulationDistance")
    private void modzuozhi_lockUpdateSimulationDistance(int simulationDistance, Operation<Void> original) {
        modzuozhi_guard.lock();
        try {
            original.call(simulationDistance);
        } finally {
            modzuozhi_guard.unlock();
        }
        modzuozhi_wake();
    }

    @WrapMethod(method = "getNaturalSpawnChunkCount")
    private int modzuozhi_lockNaturalSpawnCount(Operation<Integer> original) {
        modzuozhi_guard.lock();
        try {
            return original.call();
        } finally {
            modzuozhi_guard.unlock();
        }
    }

    @WrapMethod(method = "hasPlayersNearby")
    private boolean modzuozhi_lockHasPlayersNearby(long pos, Operation<Boolean> original) {
        modzuozhi_guard.lock();
        try {
            return original.call(pos);
        } finally {
            modzuozhi_guard.unlock();
        }
    }

    @WrapMethod(method = "inEntityTickingRange")
    private boolean modzuozhi_lockInEntityTickingRange(long pos, Operation<Boolean> original) {
        modzuozhi_guard.lock();
        try {
            return original.call(pos);
        } finally {
            modzuozhi_guard.unlock();
        }
    }

    @WrapMethod(method = "inBlockTickingRange")
    private boolean modzuozhi_lockInBlockTickingRange(long pos, Operation<Boolean> original) {
        modzuozhi_guard.lock();
        try {
            return original.call(pos);
        } finally {
            modzuozhi_guard.unlock();
        }
    }

    @WrapMethod(method = "hasTickets")
    private boolean modzuozhi_lockHasTickets(Operation<Boolean> original) {
        modzuozhi_guard.lock();
        try {
            return original.call();
        } finally {
            modzuozhi_guard.unlock();
        }
    }
}
