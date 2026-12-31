package dev.modzuozhi.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.modzuozhi.core.dimthread.*;
import net.minecraft.server.level.*;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.spongepowered.asm.mixin.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.*;

/** Same atomic slots as the public lookup API. Never create a second outstanding future per stage. */
@Mixin(GenerationChunkHolder.class)
public abstract class HolderDemandMixin {
    @Shadow private volatile ChunkStatus highestAllowedStatus;
    @Shadow @Final private AtomicReference<ChunkGenerationTask> task;
    @Shadow @Final private AtomicReferenceArray<CompletableFuture<ChunkResult<ChunkAccess>>> futures;
    @Shadow @Final public static CompletableFuture<ChunkResult<ChunkAccess>> UNLOADED_CHUNK_FUTURE;
    @Shadow @Final public static ChunkResult<ChunkAccess> UNLOADED_CHUNK;
    @Shadow private CompletableFuture<ChunkResult<ChunkAccess>> getOrCreateFuture(ChunkStatus s){throw new AssertionError();}
    @Shadow private void failAndClearPendingFuture(int i,CompletableFuture<ChunkResult<ChunkAccess>> f){throw new AssertionError();}
    @Shadow private void rescheduleChunkTask(ChunkMap map,ChunkStatus s){throw new AssertionError();}
    @Shadow private ChunkStatus findHighestStatusWithPendingFuture(ChunkStatus cap){throw new AssertionError();}
    @Unique private static int modzuozhi$index(ChunkStatus s){return s==null?-1:s.getIndex();}

    @Unique private ChunkStatus modzuozhi$remaining(ChunkStatus cap){
        if(cap==null)return null;
        if(!HolderLife.ENABLED)return findHighestStatusWithPendingFuture(cap);
        var statuses=ChunkStatus.getStatusList();
        for(int i=cap.getIndex();i>=0;i--){
            var pending=futures.get(i);
            if(pending!=null && !pending.isDone())return statuses.get(i);
        }
        return null;
    }

    @WrapMethod(method="scheduleChunkGenerationTask")
    private CompletableFuture<ChunkResult<ChunkAccess>> modzuozhi$request(ChunkStatus status,ChunkMap map,
            Operation<CompletableFuture<ChunkResult<ChunkAccess>>> vanilla){
        if(!TerrainScheduler.enabled(map))return vanilla.call(status,map);
        int index=status.getIndex();
        if(index>modzuozhi$index(highestAllowedStatus))return UNLOADED_CHUNK_FUTURE;
        var future=HolderLife.ENABLED ? HolderLife.slot(futures,index):getOrCreateFuture(status);
        if(HolderLife.ENABLED && index>modzuozhi$index(highestAllowedStatus)){
            HolderLife.retire(futures,index,future,UNLOADED_CHUNK);
            return UNLOADED_CHUNK_FUTURE;
        }
        if(future.isDone())return future;
        var running=task.get();
        if(HolderMachine.needsTask(index,modzuozhi$index(highestAllowedStatus),
                running==null?-1:running.targetStatus.getIndex()) && !future.isDone())
            rescheduleChunkTask(map,status);
        return future;
    }

    @WrapMethod(method="updateHighestAllowedStatus")
    private void modzuozhi$setCeiling(ChunkMap map,Operation<Void> vanilla){
        if(!TerrainScheduler.enabled(map)){vanilla.call(map);return;}
        var holder=(GenerationChunkHolder)(Object)this;
        var old=highestAllowedStatus;
        var next=ChunkLevel.generationStatus(holder.getTicketLevel());
        if(old==next)return;
        int ceiling=modzuozhi$index(next);
        highestAllowedStatus=next;
        if(ceiling>=modzuozhi$index(old))return;
        for(int i=old.getIndex();i>ceiling;i--){
            var f=futures.get(i);
            if(f!=null && !f.isDone()){
                if(HolderLife.ENABLED)HolderLife.retire(futures,i,f,UNLOADED_CHUNK);
                else failAndClearPendingFuture(i,f);
                if(highestAllowedStatus!=next)return;
            }
        }
        // Completion callbacks can change the ticket or publish a replacement task.
        var current=task.get();
        if(highestAllowedStatus==next && current!=null && current.targetStatus.getIndex()>ceiling){
            var remaining=modzuozhi$remaining(next);
            if(task.get()==current && highestAllowedStatus==next)rescheduleChunkTask(map,remaining);
        }
    }
}
