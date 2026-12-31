package dev.modzuozhi.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.modzuozhi.core.dimthread.*;
import net.minecraft.server.level.*;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

@Mixin(value=ChunkHolder.class,priority=1100)
public abstract class HolderMachineMixin implements HolderMachine.Slots {
    @Shadow @Final private static CompletableFuture<ChunkResult<LevelChunk>> UNLOADED_LEVEL_CHUNK_FUTURE;
    @Shadow @Final public static ChunkResult<LevelChunk> UNLOADED_LEVEL_CHUNK;
    @Shadow private volatile CompletableFuture<ChunkResult<LevelChunk>> fullChunkFuture;
    @Shadow private volatile CompletableFuture<ChunkResult<LevelChunk>> tickingChunkFuture;
    @Shadow private volatile CompletableFuture<ChunkResult<LevelChunk>> entityTickingChunkFuture;
    @Shadow private CompletableFuture<?> pendingFullStateConfirmation;
    @Unique private final HolderLife modzuozhi$life=HolderLife.ENABLED?new HolderLife():null;
    @Shadow private int oldTicketLevel;
    @Shadow private int ticketLevel;
    @Shadow private boolean wasAccessibleSinceLastSave;
    @Shadow @Final private ChunkHolder.LevelChangeListener onLevelChange;
    @Shadow private void setQueueLevel(int value){throw new AssertionError();}
    @Shadow private void scheduleFullChunkPromotion(ChunkMap map,CompletableFuture<ChunkResult<LevelChunk>> f,
            Executor executor,FullChunkStatus status){throw new AssertionError();}
    @Shadow private void demoteFullChunk(ChunkMap map,FullChunkStatus status){throw new AssertionError();}
    @Shadow private void addSaveDependency(CompletableFuture<?> f){throw new AssertionError();}

    @Unique private static int modzuozhi$rank(FullChunkStatus s){
        if(s==FullChunkStatus.ENTITY_TICKING)return 3;
        if(s==FullChunkStatus.BLOCK_TICKING)return 2;
        return s==FullChunkStatus.FULL?1:0;
    }

    @WrapMethod(method="updateFutures")
    private void modzuozhi$transition(ChunkMap map,Executor executor,Operation<Void> original){
        if(!TerrainScheduler.enabled(map)){
            if(modzuozhi$life!=null)modzuozhi$life.revoke();
            original.call(map,executor);return;
        }
        ChunkHolder self=(ChunkHolder)(Object)this;
        int target=ticketLevel;
        FullChunkStatus next=ChunkLevel.fullStatus(target);
        int before=modzuozhi$rank(ChunkLevel.fullStatus(oldTicketLevel)),after=modzuozhi$rank(next);
        wasAccessibleSinceLastSave |= after>0;
        Executor owner=executor instanceof ChunkDriver.TicketExecutor ticket?ticket.original():executor;
        if(modzuozhi$life!=null && before!=after){
            modzuozhi$life.revoke();
            if(pendingFullStateConfirmation!=null)pendingFullStateConfirmation.cancel(false);
        }
        HolderMachine.transition(before,after,this,map,owner);
        if(after<before){
            if(modzuozhi$life==null)demoteFullChunk(map,next);
            else ((HolderStatusAccess)(Object)map).modzuozhi$publishStatus(self.getPos(),next);
        }
        onLevelChange.onLevelChange(self.getPos(),self::getQueueLevel,target,this::setQueueLevel);
        oldTicketLevel=target;
    }

    @Override public void modzuozhi$enter(int slot,Object source,Executor owner){
        ChunkMap map=(ChunkMap)source;
        ChunkHolder self=(ChunkHolder)(Object)this;
        CompletableFuture<ChunkResult<LevelChunk>> future;
        FullChunkStatus status;
        if(slot==1){
            future=fullChunkFuture=map.prepareAccessibleChunk(self);
            status=FullChunkStatus.FULL;
        }else if(slot==2){
            future=tickingChunkFuture=map.prepareTickingChunk(self);
            status=FullChunkStatus.BLOCK_TICKING;
        }else{
            future=entityTickingChunkFuture=map.prepareEntityTickingChunk(self);
            status=FullChunkStatus.ENTITY_TICKING;
        }
        addSaveDependency(future);
        if(modzuozhi$life==null)scheduleFullChunkPromotion(map,future,owner,status);
        else if(status==ChunkLevel.fullStatus(ticketLevel)){
            pendingFullStateConfirmation=modzuozhi$life.promote(future,ChunkResult::isSuccess,owner,()->{
                if(ChunkLevel.fullStatus(self.getTicketLevel())==status)
                    ((HolderStatusAccess)(Object)map).modzuozhi$publishStatus(self.getPos(),status);
            });
        }
    }

    @Override public void modzuozhi$exit(int slot){
        CompletableFuture<ChunkResult<LevelChunk>> retiring;
        if(slot==3){retiring=entityTickingChunkFuture;entityTickingChunkFuture=UNLOADED_LEVEL_CHUNK_FUTURE;}
        else if(slot==2){retiring=tickingChunkFuture;tickingChunkFuture=UNLOADED_LEVEL_CHUNK_FUTURE;}
        else{retiring=fullChunkFuture;fullChunkFuture=UNLOADED_LEVEL_CHUNK_FUTURE;}
        retiring.complete(UNLOADED_LEVEL_CHUNK);
    }
}
