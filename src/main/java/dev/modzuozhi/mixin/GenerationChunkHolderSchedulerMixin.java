package dev.modzuozhi.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.modzuozhi.core.dimthread.TerrainScheduler;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ChunkGenerationTask;
import dev.modzuozhi.core.dimthread.HolderLife;
import java.util.concurrent.atomic.AtomicReference;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Final;
import net.minecraft.server.level.GenerationChunkHolder;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.spongepowered.asm.mixin.Mixin;

import javax.annotation.Nullable;

/**
 * 在 {@code rescheduleChunkTask} 完成新任务创建与旧任务取消（{@code task.getAndSet}）之后，
 * 立即把新任务提交给 {@link TerrainScheduler}。
 * <p>
 * 必须在所有权切换完成后才提交，否则调度线程可能在新任务尚未写入 holder 时就把任务跑完并
 * {@code removeTask}，导致 holder 残留一个已结束的任务、后续生成请求永远不再被调度。
 */
@Mixin(GenerationChunkHolder.class)
public abstract class GenerationChunkHolderSchedulerMixin {
    @Shadow @Final private AtomicReference<ChunkGenerationTask> task;
    @WrapMethod(method = "rescheduleChunkTask")
    private void modzuozhi$rescheduleChunkTask(
            ChunkMap map, @Nullable ChunkStatus status, Operation<Void> original) {
        // A disabled nested call must mask its parent's capture scope too.
        boolean enabled = status != null && TerrainScheduler.enabled(map);
        var scope = TerrainScheduler.beginReschedule(enabled ? map : null, status,
                enabled ? ((GenerationChunkHolder)(Object)this).getPos().toLong() : 0L);
        try {
            if(HolderLife.ENABLED && TerrainScheduler.enabled(map)){
                ChunkGenerationTask replacement=status==null?null:
                        map.scheduleGenerationTask(status,((GenerationChunkHolder)(Object)this).getPos());
                var previous=task.getAndSet(replacement);
                if(previous!=null && previous!=replacement)previous.markForCancellation();
            }else original.call(map, status);
        } finally {
            scope.restore();
        }
        scope.publish();
    }
}
