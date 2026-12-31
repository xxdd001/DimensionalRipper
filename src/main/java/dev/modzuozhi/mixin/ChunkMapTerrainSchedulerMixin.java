package dev.modzuozhi.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.modzuozhi.core.dimthread.TerrainScheduler;
import net.minecraft.server.level.ChunkGenerationTask;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.GeneratingChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

import java.util.ArrayList;
import dev.modzuozhi.core.dimthread.PipelineSample;
import net.minecraft.server.level.GenerationChunkHolder;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.chunk.status.ChunkStep;
import net.minecraft.util.StaticCache2D;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import java.util.concurrent.CompletableFuture;
import java.util.List;

/**
 * 把区块生成任务从原版 {@code pendingGenerationTasks → worldgenMailbox} 路径接入
 * {@link TerrainScheduler}，使任务启动与状态机推进不再等待维度 tick。
 * <p>
 * 调度器开启时 {@code scheduleGenerationTask} 不再写入 {@code pendingGenerationTasks}，
 * 任务在 {@code GenerationChunkHolder.rescheduleChunkTask} 完成所有权切换后立即提交；
 * 若调度器被关闭（全局降级），退回原版路径。
 */
@Mixin(ChunkMap.class)
public abstract class ChunkMapTerrainSchedulerMixin implements TerrainScheduler.LevelOwner {
    @Shadow
    @Final
    private ServerLevel level;

    @Shadow
    @Final
    private List<ChunkGenerationTask> pendingGenerationTasks;

    @Override
    public ServerLevel modzuozhi$terrainSchedulerLevel() {
        return this.level;
    }

    @WrapMethod(method = "scheduleGenerationTask")
    private ChunkGenerationTask modzuozhi$scheduleGenerationTask(
            ChunkStatus status, ChunkPos pos, Operation<ChunkGenerationTask> original) {
        // 仅当调用来自 rescheduleChunkTask 且该次调度决定走调度器时，才跳过原版 pending 列表；
        // 任务由 rescheduleChunkTask 在完成 task.getAndSet 所有权切换后立即提交。
        // 其它直接调用保持原版延后到 runGenerationTasks，避免任务在调用方持有前就被步进。
        var scope = TerrainScheduler.matching((ChunkMap)(Object)this, status, pos.toLong());
        if (scope == null) return original.call(status, pos);
        var created = ChunkGenerationTask.create((GeneratingChunkMap)(Object)this, status, pos);
        scope.capture(created);
        return created;
    }

    @WrapMethod(method = "runGenerationTasks")
    private void modzuozhi$runGenerationTasks(Operation<Void> original) {
        ChunkMap self = (ChunkMap) (Object) this;
        if (!TerrainScheduler.enabled(self)) {
            original.call();
            return;
        }
        if (!this.pendingGenerationTasks.isEmpty()) {
            // 收口开关切换前遗留的任务（正常情况下该列表在调度器开启期间保持为空）
            List<ChunkGenerationTask> pending = new ArrayList<>(this.pendingGenerationTasks);
            this.pendingGenerationTasks.clear();
            for (ChunkGenerationTask task : pending) {
                TerrainScheduler.submit(self, task);
            }
        }
    }

    @Inject(method="markChunkPendingToSend(Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/world/level/ChunkPos;)V",at=@At("HEAD"),require=0)
    private void modzuozhi_viewRequested(ServerPlayer player, ChunkPos pos, CallbackInfo ci) {
        PipelineSample sample=PipelineSample.get(level.dimension());
        if(sample!=null && player.connection!=null)sample.view(player.connection.chunkSender,pos.toLong());
    }

    @Inject(method="applyStep",at=@At("RETURN"),require=0)
    private void modzuozhi_stepWaiting(GenerationChunkHolder holder,ChunkStep step,
            StaticCache2D<GenerationChunkHolder> neighbors,CallbackInfoReturnable<CompletableFuture<?>> ci) {
        ChunkStatus target=step.targetStatus();
        if(target!=ChunkStatus.FULL && target!=ChunkStatus.LIGHT && target!=ChunkStatus.INITIALIZE_LIGHT)return;
        PipelineSample sample=PipelineSample.get(level.dimension());
        if(sample!=null)sample.observe(target==ChunkStatus.FULL,ci.getReturnValue());
    }
}
