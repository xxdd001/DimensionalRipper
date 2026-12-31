package dev.modzuozhi.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.modzuozhi.core.dimthread.ChunkUnloadOffload;
import dev.modzuozhi.core.dimthread.DistanceManagerLock;
import it.unimi.dsi.fastutil.longs.Long2ByteMap;
import it.unimi.dsi.fastutil.longs.Long2LongMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.progress.ChunkProgressListener;
import net.minecraft.util.thread.BlockableEventLoop;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ImposterProtoChunk;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.chunk.status.ChunkType;
import net.minecraft.server.level.ThreadedLevelLightEngine;
import net.neoforged.neoforge.common.CommonHooks;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.level.ChunkDataEvent;
import net.neoforged.neoforge.event.level.ChunkEvent;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import dev.modzuozhi.core.dimthread.UnloadWrites;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import net.minecraft.world.level.chunk.storage.ChunkSerializer;

/**
 * 区块卸载保存跨线程拆分：
 * <ul>
 *     <li>卸载队列回调仍由维度线程触发，移除 {@code pendingUnloads} 并登记「该坐标异步保存中」；</li>
 *     <li>下一批维度主线程任务中（排在 {@code updateFutures} 的 HIDDEN 提升任务之后）执行
 *         {@code setLoaded(false)}、NeoForge Unload 事件、POI flush、可见表移除；</li>
 *     <li>把 {@code ChunkSerializer.write} 交给 {@link ChunkUnloadOffload} 后台池；</li>
 *     <li>序列化完成回维度线程提交磁盘写入、{@code level.unload}、光照状态更新与进度通知；</li>
 *     <li>同坐标重新加载时 {@code scheduleChunkLoad} 等待异步保存完成后再读盘。</li>
 * </ul>
 */
@Mixin(ChunkMap.class)
public abstract class ChunkMapUnloadOffloadMixin {
    @Shadow @Final private ServerLevel level;
    @Shadow @Final private ThreadedLevelLightEngine lightEngine;
    @Shadow @Final private BlockableEventLoop<Runnable> mainThreadExecutor;
    @Shadow @Final private Long2ObjectLinkedOpenHashMap<ChunkHolder> pendingUnloads;
    @Shadow private volatile Long2ObjectLinkedOpenHashMap<ChunkHolder> visibleChunkMap;
    @Shadow @Final private Queue<Runnable> unloadQueue;
    @Shadow @Final private PoiManager poiManager;
    @Shadow @Final private ChunkProgressListener progressListener;
    @Shadow @Final private Long2LongMap chunkSaveCooldowns;
    @Shadow @Mutable private Long2ByteMap chunkTypeCache;
    @Shadow private boolean modified;

    @Shadow private boolean save(ChunkAccess chunk) {
        throw new AssertionError();
    }

    @Shadow private byte markPosition(ChunkPos pos, ChunkType type) {
        throw new AssertionError();
    }

    @Shadow protected abstract boolean promoteChunkMap();

    @Unique
    private final UnloadWrites modzuozhi_pendingUnloadSaves = new UnloadWrites();

    @Inject(method = "close", at = @At("HEAD"))
    private void modzuozhi_releasePendingUnloadSaves(CallbackInfo ci) {
        this.modzuozhi_pendingUnloadSaves.drain(this.mainThreadExecutor::managedBlock);
    }

    @Inject(method = "saveAllChunks", at = @At("RETURN"))
    private void modzuozhi_flushPendingUnloadSaves(boolean flush, CallbackInfo ci) {
        if (flush) this.modzuozhi_pendingUnloadSaves.drain(this.mainThreadExecutor::managedBlock);
    }

    @WrapMethod(method = "scheduleUnload")
    private void modzuozhi_scheduleUnloadOffload(long pos, ChunkHolder holder, Operation<Void> original) {
        if (!ChunkUnloadOffload.enabled(this.level)) {
            original.call(pos, holder);
            return;
        }
        this.modzuozhi_scheduleOffload(pos, holder);
    }

    @Unique
    private void modzuozhi_scheduleOffload(long pos, ChunkHolder holder) {
        holder.getSaveSyncFuture().thenRunAsync(() -> {
            if (!holder.isReadyForSaving()) {
                this.modzuozhi_scheduleOffload(pos, holder);
                return;
            }
            ChunkAccess chunk = holder.getLatestChunk();
            if (this.pendingUnloads.remove(pos, holder) && chunk != null) {
                // 在锁内登记「异步保存中」，与 updateChunkScheduling 的 pendingUnloads.remove 互斥；
                // 新 ticket 触发同坐标加载时 scheduleChunkLoad 会等待该 future。
                // execute() may run inline under the distance lock. tell() always enqueues.
                this.modzuozhi_pendingUnloadSaves.enqueue(pos, this.mainThreadExecutor::tell,
                        done -> this.modzuozhi_startUnload(pos, holder, chunk, done));
            }
        }, this.unloadQueue::add).whenComplete((value, error) -> {
            if (error != null) {
                dev.modzuozhi.ModZuozhi.LOGGER.error("[ChunkUnloadOffload] 调度卸载保存失败 {}",
                        holder.getPos(), error);
            }
        });
    }

    /** 维度主线程：排在 HIDDEN 提升任务之后，此时区块已停止 tick/实体可见性已隐藏。 */
    @Unique
    private void modzuozhi_startUnload(long pos, ChunkHolder holder, ChunkAccess chunk, CompletableFuture<Void> done) {
        DistanceManagerLock lock = DistanceManagerLock.of(((ChunkMap) (Object) this).getDistanceManager());
        lock.lock();
        try {
            if (this.visibleChunkMap.get(pos) == holder) {
                this.modified = true;
                this.promoteChunkMap();
            }
        } finally {
            lock.unlock();
        }
        try {
            if (chunk instanceof LevelChunk levelchunk) {
                levelchunk.setLoaded(false);
                // 仅 LevelChunk 触发 Unload 事件（与原版 NeoForge 补丁一致）；
                // ImposterProtoChunk.getLevel() 为 null，不能直接用 ChunkEvent(chunk)。
                if (levelchunk.getLevel() != null) {
                    NeoForge.EVENT_BUS.post(new ChunkEvent.Unload(levelchunk));
                } else {
                    dev.modzuozhi.ModZuozhi.LOGGER.warn("[ChunkUnloadOffload] 缺少世界引用，跳过卸载事件 {}", chunk.getPos());
                }
            }

            if (!(chunk instanceof LevelChunk || chunk instanceof ImposterProtoChunk)) {
                // 未到 FULL 的 ProtoChunk 卸载较少见，保持原版维度线程同步保存
                this.save(chunk);
                this.modzuozhi_finalizeWorld(pos, chunk);
                done.complete(null);
                return;
            }

            this.poiManager.flush(chunk.getPos());
            if (!chunk.isUnsaved()) {
                this.modzuozhi_finalizeWorld(pos, chunk);
                done.complete(null);
                return;
            }
            chunk.setUnsaved(false);
            ChunkStatus status = chunk.getPersistedStatus();
            this.level.getProfiler().incrementCounter("chunkSave");
            // Block entities may invoke non-thread-safe mod save hooks.
            if (chunk instanceof ImposterProtoChunk ||
                    (chunk instanceof LevelChunk live && !live.getBlockEntities().isEmpty())) {
                this.modzuozhi_finishUnload(pos, chunk, status, null, done);
                return;
            }
            ChunkUnloadOffload.serialize(this.level, chunk, tag -> {
                try {
                    this.mainThreadExecutor.tell(() -> this.modzuozhi_finishUnload(pos, chunk, status, tag, done));
                } catch (Throwable failure) {
                    done.completeExceptionally(failure);
                }
            });
        } catch (Throwable t) {
            dev.modzuozhi.ModZuozhi.LOGGER.error("[ChunkUnloadOffload] 卸载处理失败 {}", chunk.getPos(), t);
            chunk.setUnsaved(true);
            done.completeExceptionally(t);
        }
    }

    /** 维度主线程：提交磁盘写入并完成世界侧收尾。 */
    @Unique
    private void modzuozhi_finishUnload(long pos, ChunkAccess chunk, ChunkStatus status,
                                        CompoundTag tag, CompletableFuture<Void> done) {
        ChunkPos chunkPos = chunk.getPos();
        try {
            // Null also covers a background serializer failure. Retry once on the owner.
            CompoundTag data = tag != null ? tag : ChunkSerializer.write(this.level, chunk);
            if (data == null) throw new IllegalStateException("Missing unload data " + chunkPos);
            NeoForge.EVENT_BUS.post(new ChunkDataEvent.Save(chunk,
                    chunk.getLevel() != null ? chunk.getLevel() : this.level, data));
            this.markPosition(chunkPos, status.getChunkType());
            var write = ((ChunkMap) (Object) this).write(chunkPos, data);
            Throwable cleanup = null;
            try {
                this.modzuozhi_finalizeWorld(pos, chunk);
                ChunkUnloadOffload.recordFinalized();
            } catch (Throwable failure) {
                cleanup = failure;
            }
            Throwable cleanupError = cleanup;
            write.whenComplete((value, error) -> {
                Throwable failure = error != null ? error : cleanupError;
                if (failure == null) done.complete(null);
                else {
                    dev.modzuozhi.ModZuozhi.LOGGER.error("[ChunkUnloadOffload] 保存或收尾失败 {}", chunkPos, failure);
                    done.completeExceptionally(failure);
                }
            });
        } catch (Throwable failure) {
            chunk.setUnsaved(true);
            dev.modzuozhi.ModZuozhi.LOGGER.error("[ChunkUnloadOffload] 提交区块写入失败 {}", chunkPos, failure);
            done.completeExceptionally(failure);
        }
    }

    @Unique
    private void modzuozhi_finalizeWorld(long pos, ChunkAccess chunk) {
        if (chunk instanceof LevelChunk levelchunk) {
            this.level.unload(levelchunk);
        }
        CommonHooks.onChunkUnload(this.poiManager, chunk);
        this.chunkTypeCache.remove(pos);
        ((ThreadedLevelLightEngineInvoker) (Object) this.lightEngine).modzuozhi$updateChunkStatus(chunk.getPos());
        this.lightEngine.tryScheduleUpdate();
        this.progressListener.onStatusChange(chunk.getPos(), null);
        this.chunkSaveCooldowns.remove(pos);
    }

    @WrapMethod(method = "scheduleChunkLoad")
    private CompletableFuture<ChunkAccess> modzuozhi_waitPendingUnloadSave(
            ChunkPos pos, Operation<CompletableFuture<ChunkAccess>> original) {
        if (!ChunkUnloadOffload.ENABLED) {
            return original.call(pos);
        }
        long key = pos.toLong();
        if (this.modzuozhi_pendingUnloadSaves.pending(key) == null) return original.call(pos);
        return this.modzuozhi_pendingUnloadSaves.after(key, this.mainThreadExecutor::tell, () -> original.call(pos));
    }
}
