package dev.modzuozhi.mixin;

import dev.modzuozhi.ModZuozhi;
import dev.modzuozhi.core.dimthread.ChunkLock;
import dev.modzuozhi.core.dimthread.DimThreadCore;
import dev.modzuozhi.core.dimthread.EntityTickParallel;
import dev.modzuozhi.core.dimthread.FaultGuard;
import dev.modzuozhi.core.dimthread.FineGrainScheduler;
import dev.modzuozhi.core.dimthread.PostExecuteQueue;
import dev.modzuozhi.core.dimthread.ShardGate;
import dev.modzuozhi.core.dimthread.MachineBatch;
import dev.modzuozhi.core.filter.SerDesFilter;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.TickingBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/** 先收集符合条件的机器，循环返回时按批量选择串行或并行。延迟写入在全部分片结束后执行。 */
@Mixin(Level.class)
public abstract class TickingBlockEntityParallelMixin implements ChunkLock.Owner {
    @Shadow
    private void addBlockEntityTicker(TickingBlockEntity ticker) {
    }

    @Shadow
    private void addFreshBlockEntities(Collection<BlockEntity> entities) {
    }

    @Unique private boolean modzuozhi_teParallel;
    @Unique private final List<TickingBlockEntity> modzuozhi_pendingTe = new ArrayList<>();
    @Unique private MachineBatch modzuozhi_teParts;
    @Unique private final ChunkLock modzuozhi_locks = new ChunkLock();

    @Override
    public ChunkLock modzuozhi_chunkLocks() {
        return modzuozhi_locks;
    }

    @Unique
    private boolean modzuozhi_shouldParallel() {
        if (!FineGrainScheduler.isEnabled()) {
            return false;
        }
        if (!((Object) this instanceof ServerLevel serverLevel)) {
            return false;
        }
        MinecraftServer server = serverLevel.getServer();
        return server != null && FaultGuard.allows(serverLevel.dimension())
                && DimThreadCore.MANAGER.isActive(server)
                && DimThreadCore.owns(Thread.currentThread());
    }

    @Inject(method = "tickBlockEntities", at = @At("HEAD"))
    private void modzuozhi_teBegin(CallbackInfo ci) {
        this.modzuozhi_teParallel = modzuozhi_shouldParallel();
        this.modzuozhi_pendingTe.clear();
    }

    @Redirect(method = "tickBlockEntities",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/world/level/block/entity/TickingBlockEntity;tick()V"))
    private void modzuozhi_teTick(TickingBlockEntity ticker) {
        if (this.modzuozhi_teParallel && SerDesFilter.INSTANCE.isParallel(ticker)
                && !FaultGuard.isolated(ticker.getType())) {
            this.modzuozhi_pendingTe.add(ticker);
        } else {
            ticker.tick();
        }
    }

    @Inject(method = "tickBlockEntities", at = @At("RETURN"))
    private void modzuozhi_teEnd(CallbackInfo ci) {
        if (!this.modzuozhi_teParallel) return;
        this.modzuozhi_teParallel = false;
        List<TickingBlockEntity> pending = this.modzuozhi_pendingTe;
        if (pending.isEmpty()) return;
        var batchStats = dev.modzuozhi.core.dimthread.PerfStats.owner();
        long batchStart = batchStats == null ? 0L : System.nanoTime();
        try {
            int groups = dev.modzuozhi.core.dimthread.AdaptiveBatch.groups(pending.size(), 16, ShardGate.SHARDS);
            if (groups == 1) {
                try {
                    modzuozhi_tickTeShard(pending);
                } finally {
                    pending.clear();
                }
                return;
            }
            ServerLevel level = (ServerLevel) (Object) this;
            MinecraftServer server = level.getServer();
            FineGrainScheduler.Barrier barrier = FineGrainScheduler.beginBarrier(level.dimension());
            try {
                if (EntityTickParallel.isSharded()) {
                    if (modzuozhi_teParts == null) modzuozhi_teParts = new MachineBatch();
                    MachineBatch batch = modzuozhi_teParts;
                    ShardGate gate = ShardGate.teGate(level.dimension());
                    int lanes = batch.split(pending, barrier.plan(gate, pending.size(), groups));
                    for (int i = 0; i < lanes; i++) {
                        int lane = i;
                        if (!gate.tryAcquire(i)) throw new IllegalStateException("Block entity shard still active");
                        barrier.submitShard(server, gate, i, () -> modzuozhi_runLane(batch, lane, pending));
                    }
                } else {
                    for (TickingBlockEntity ticker : pending) {
                        barrier.submit(modzuozhi_locks, () -> modzuozhi_runTicker(ticker), ChunkLock.key(ticker.getPos()));
                    }
                }
            } finally {
                barrier.await();
                barrier.drain();
                if (pending.size() > 65536) modzuozhi_teParts = null;
                pending.clear();
            }
        } finally {
            if (batchStats != null) batchStats.machineBatchNs.add(System.nanoTime() - batchStart);
        }
    }

    @Unique
    private void modzuozhi_runLane(MachineBatch batch, int lane, List<TickingBlockEntity> pending) {
        long start = System.nanoTime();
        for (int group = batch.head(lane); group >= 0; group = batch.following(group)) {
            var lock = modzuozhi_locks.acquire(batch.key(group));
            try {
                for (int i = batch.first(group); i >= 0; i = batch.next(i)) {
                    modzuozhi_runTicker(pending.get(i));
                }
            } finally {
                lock.unlock();
            }
        }
        if (System.nanoTime() - start > ShardGate.TICK_BUDGET_NS) ShardGate.bumpTeMissed();
    }

    @Unique
    private void modzuozhi_runTicker(TickingBlockEntity ticker) {
        try {
            if (!ticker.isRemoved()) ticker.tick();
        } catch (Throwable t) {
            FaultGuard.isolate(ticker.getType());
            ModZuozhi.LOGGER.error("[TE] 方块实体转串行", t);
        }
    }

    // 小批量在维度线程按原顺序执行。
    @Unique
    private void modzuozhi_tickTeShard(List<TickingBlockEntity> list) {
        long t0 = System.nanoTime();
        for (TickingBlockEntity ticker : list) {
            try {
                var lock = modzuozhi_locks.acquire(ChunkLock.key(ticker.getPos()));
                try {
                    modzuozhi_runTicker(ticker);
                } finally {
                    lock.unlock();
                }
            } catch (Throwable t) {
                ModZuozhi.LOGGER.error("[TE] 分片子任务异常", t);
                FaultGuard.onSubTaskFailure();
            }
        }
        // 观测型掉拍：本片负载没能在单 tick 预算内处理完（慢片），累计一次。
        if (System.nanoTime() - t0 > ShardGate.TICK_BUDGET_NS) {
            ShardGate.bumpTeMissed();
        }
    }

    @Inject(method = "addBlockEntityTicker", at = @At("HEAD"), cancellable = true)
    private void modzuozhi_deferTicker(TickingBlockEntity ticker, CallbackInfo ci) {
        PostExecuteQueue queue = FineGrainScheduler.currentQueue();
        if (queue != null) {
            queue.post(() -> this.addBlockEntityTicker(ticker));
            ci.cancel();
        }
    }

    @Inject(method = "addFreshBlockEntities", at = @At("HEAD"), cancellable = true)
    private void modzuozhi_deferFresh(Collection<BlockEntity> entities, CallbackInfo ci) {
        PostExecuteQueue queue = FineGrainScheduler.currentQueue();
        if (queue != null) {
            queue.post(() -> this.addFreshBlockEntities(entities));
            ci.cancel();
        }
    }
}
