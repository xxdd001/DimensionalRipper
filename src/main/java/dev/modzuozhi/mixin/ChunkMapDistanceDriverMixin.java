package dev.modzuozhi.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.modzuozhi.core.dimthread.ChunkDriver;
import dev.modzuozhi.core.dimthread.DistanceManagerLock;
import dev.modzuozhi.core.dimthread.IMutableMainThread;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.server.level.GenerationChunkHolder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.thread.BlockableEventLoop;
import net.minecraft.world.level.ChunkPos;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.function.BooleanSupplier;

/**
 * 让 {@link ChunkDriver} 在独立线程驱动距离更新时，与维度 tick 的 ChunkMap 结构修改共享同一把锁：
 * <ul>
 *     <li>驱动：{@code runDistanceManagerUpdates}（已由 ServerChunkCacheRunDistanceMixin 加锁）会修改
 *         {@code updatingChunkMap / toDrop / pendingUnloads} 并调用 {@code updateFutures}；</li>
 *     <li>维度 tick：{@code processUnloads} 也会修改上述结构，必须与驱动互斥；</li>
 *     <li>{@code getUpdatingChunkIfPresent / acquireGeneration / hasWork} 是上述结构的读入口，
 *         同样在锁内访问，避免并发读写 fastutil 哈希表。</li>
 * </ul>
 */
@Mixin(ChunkMap.class)
public abstract class ChunkMapDistanceDriverMixin implements dev.modzuozhi.core.dimthread.ChunkPump.Source {
    @Override public Object modzuozhi$processor(){return mainThreadExecutor;}

    @Shadow
    @Final
    private ServerLevel level;

    @Shadow
    @Final
    private BlockableEventLoop<Runnable> mainThreadExecutor;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void modzuozhi_registerChunkDriver(CallbackInfo ci) {
        ChunkMap self = (ChunkMap) (Object) this;
        ChunkDriver.register(this.level, self.getDistanceManager());
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void modzuozhi_unregisterChunkDriver(CallbackInfo ci) {
        ChunkDriver.unregister(this.level);
    }

    @Inject(method = "close", at = @At("RETURN"))
    private void modzuozhi_retireGenerator(CallbackInfo ci) {
        dev.modzuozhi.core.dimthread.TerrainScheduler.retire(this.level);
    }

    private DistanceManagerLock modzuozhi_lock() {
        return DistanceManagerLock.of(((ChunkMap) (Object) this).getDistanceManager());
    }

    @WrapMethod(method = "processUnloads")
    private void modzuozhi_lockProcessUnloads(BooleanSupplier hasTime, Operation<Void> original) {
        DistanceManagerLock lock = modzuozhi_lock();
        lock.lock();
        try {
            original.call(hasTime);
        } finally {
            lock.unlock();
        }
    }

    @WrapMethod(method = "getUpdatingChunkIfPresent")
    private ChunkHolder modzuozhi_lockGetUpdating(long pos, Operation<ChunkHolder> original) {
        DistanceManagerLock lock = modzuozhi_lock();
        lock.lock();
        try {
            return original.call(pos);
        } finally {
            lock.unlock();
        }
    }

    @WrapMethod(method = "acquireGeneration")
    private GenerationChunkHolder modzuozhi_lockAcquireGeneration(long pos, Operation<GenerationChunkHolder> original) {
        DistanceManagerLock lock = modzuozhi_lock();
        lock.lock();
        try {
            return original.call(pos);
        } finally {
            lock.unlock();
        }
    }

    @WrapMethod(method = "hasWork")
    private boolean modzuozhi_lockHasWork(Operation<Boolean> original) {
        DistanceManagerLock lock = modzuozhi_lock();
        lock.lock();
        try {
            return original.call();
        } finally {
            lock.unlock();
        }
    }

    /**
     * 玩家移动/登录/视距变更会在 {@code ChunkMap.move/updatePlayerStatus/setServerViewDistance}
     * 中连续执行 removePlayer / addPlayer / updateChunkTracking 多次 ticket 操作。
     * 若驱动线程在这些操作之间插入，会观察到「玩家 ticket 暂时消失」的中间态，
     * 把玩家周围的区块瞬时降级并清空 futures / 标记卸载，表现为区块空洞。
     * 这里把整段玩家 ticket 更新包在同一把锁内，保证驱动只能看到完整的旧状态或新状态。
     */
    @WrapMethod(method = "move")
    private void modzuozhi_lockMove(ServerPlayer player, Operation<Void> original) {
        DistanceManagerLock lock = modzuozhi_lock();
        lock.lock();
        try {
            original.call(player);
        } finally {
            lock.unlock();
        }
    }

    @WrapMethod(method = "updatePlayerStatus")
    private void modzuozhi_lockUpdatePlayerStatus(ServerPlayer player, boolean added, Operation<Void> original) {
        DistanceManagerLock lock = modzuozhi_lock();
        lock.lock();
        try {
            original.call(player, added);
        } finally {
            lock.unlock();
        }
    }

    @WrapMethod(method = "setServerViewDistance")
    private void modzuozhi_lockSetServerViewDistance(int distance, Operation<Void> original) {
        DistanceManagerLock lock = modzuozhi_lock();
        lock.lock();
        try {
            original.call(distance);
        } finally {
            lock.unlock();
        }
    }

    /**
     * 驱动线程调用 {@code DistanceManager.runAllUpdates} 时会同步执行
     * {@code ChunkHolder.demoteFullChunk -> onFullChunkStatusChange}，而该回调会直接修改
     * {@code PersistentEntitySectionManager.chunkVisibility / chunksToUnload}。
     * 维度 tick 同时在 {@code PersistentEntitySectionManager.processUnloads} 中遍历
     * {@code chunksToUnload}，并发修改会触发 fastutil 迭代器 NPE 并让维度循环死亡，
     * 之后保存世界会一直等待已死亡的维度循环。
     * 因此非维度线程触发的状态变更统一投递回维度主线程队列，保持原版单线程语义。
     */
    @WrapMethod(method = "onFullChunkStatusChange")
    private void modzuozhi_routeStatusChange(ChunkPos pos, FullChunkStatus status, Operation<Void> original) {
        if (((IMutableMainThread) this.level).dimThreads$getMainThread() == Thread.currentThread()) {
            original.call(pos, status);
        } else {
            this.mainThreadExecutor.tell(() -> original.call(pos, status));
        }
    }
}
