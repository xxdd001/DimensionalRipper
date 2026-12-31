package dev.modzuozhi.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.modzuozhi.core.dimthread.*;
import net.minecraft.server.level.*;
import net.minecraft.util.StaticCache2D;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ImposterProtoChunk;
import net.minecraft.world.level.chunk.status.*;
import org.spongepowered.asm.mixin.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.*;

@Mixin(GenerationChunkHolder.class)
public abstract class HolderStagesMixin {
    @Shadow @Final private AtomicReferenceArray<CompletableFuture<ChunkResult<ChunkAccess>>> futures;
    @Shadow @Final private AtomicReference<ChunkStatus> startedWork;
    @Shadow @Final private AtomicReference<ChunkGenerationTask> task;
    @Shadow @Final private AtomicInteger generationRefCount;
    @Shadow private volatile ChunkStatus highestAllowedStatus;
    @Shadow @Final public static ChunkResult<ChunkAccess> UNLOADED_CHUNK;
    @Shadow @Final public static CompletableFuture<ChunkResult<ChunkAccess>> UNLOADED_CHUNK_FUTURE;

    @WrapMethod(method="applyStep")
    private CompletableFuture<ChunkResult<ChunkAccess>> modzuozhi$stage(ChunkStep step,GeneratingChunkMap generator,
            StaticCache2D<GenerationChunkHolder> neighbors,Operation<CompletableFuture<ChunkResult<ChunkAccess>>> original){
        if(!(generator instanceof ChunkMap map) || !TerrainScheduler.enabled(map))
            return original.call(step,generator,neighbors);
        var target=step.targetStatus();
        int index=target.getIndex();
        var cap=highestAllowedStatus;
        if(cap==null || index>cap.getIndex())return UNLOADED_CHUNK_FUTURE;
        var requested=HolderLife.slot(futures,index);
        if(requested.isDone())return requested;
        var last=startedWork.get();
        if(last!=null && last.getIndex()>=index)return requested;
        if((last==null?0:last.getIndex()+1)!=index)
            return original.call(step,generator,neighbors);
        if(!startedWork.compareAndSet(last,target))return requested;
        try{
            var actual=generator.applyStep((GenerationChunkHolder)(Object)this,step,neighbors);
            return HolderLife.publish(futures,index,actual.thenApply(ChunkResult::of));
        }catch(Throwable failure){
            startedWork.compareAndSet(target,last);
            requested.completeExceptionally(failure);
            throw failure;
        }
    }

    @WrapMethod(method="replaceProtoChunk")
    private void modzuozhi$bindFull(ImposterProtoChunk wrapper,Operation<Void> original){
        int limit=ChunkStatus.FULL.getIndex();
        // Preflight every slot before replacing anything. Nonstandard pipelines keep their own conversion.
        for(int i=0;i<limit;i++){
            var slot=futures.get(i);
            if(slot==null || !slot.isDone() || slot.isCompletedExceptionally() || !slot.join().isSuccess()){
                original.call(wrapper);
                return;
            }
        }
        CompletableFuture<ChunkResult<ChunkAccess>> bound=CompletableFuture.completedFuture(ChunkResult.of(wrapper));
        for(int i=0;i<limit;i++)futures.set(i,bound);
    }

    @WrapMethod(method="removeTask")
    private void modzuozhi$remove(ChunkGenerationTask finished,Operation<Void> original){
        task.compareAndSet(finished,null);
    }
    @WrapMethod(method="increaseGenerationRefCount")
    private void modzuozhi$claim(Operation<Void> original){generationRefCount.incrementAndGet();}
    @WrapMethod(method="decreaseGenerationRefCount")
    private void modzuozhi$unclaim(Operation<Void> original){HolderLife.release(generationRefCount);}
}
