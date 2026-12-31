package dev.modzuozhi.mixin;
import dev.modzuozhi.core.dimthread.LayerMachine;
import net.minecraft.server.level.ChunkGenerationTask;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.spongepowered.asm.mixin.*;
import java.util.concurrent.CompletableFuture;

/** Keep the platform's pyramids, missing-chunk restart, holder futures and claim protocol. */
@Mixin(ChunkGenerationTask.class)
public abstract class LayerMachineMixin implements LayerMachine.Port {
    @Shadow private volatile boolean markedForCancellation;
    @Shadow private ChunkStatus scheduledStatus;
    @Shadow @Final public ChunkStatus targetStatus;
    @Shadow private boolean needsGeneration;
    @Shadow private boolean canLoadWithoutGeneration(){throw new AssertionError();}
    @Shadow private void scheduleLayer(ChunkStatus status,boolean generate){throw new AssertionError();}
    @Unique private static volatile java.util.List<ChunkStatus> modzuozhi_statuses;
    @Shadow private CompletableFuture<?> waitForScheduledLayer(){throw new AssertionError();}
    @Shadow private void releaseClaim(){throw new AssertionError();}
    @Override public boolean modzuozhi$cancelled(){return markedForCancellation;}
    @Override public int modzuozhi$targetIndex(){return targetStatus.getIndex();}
    @Override public boolean modzuozhi$canLoad(){return canLoadWithoutGeneration();}
    @Override public boolean modzuozhi$compatible(){
        if(scheduledStatus!=null || needsGeneration)return false;
        var path=modzuozhi_statuses;
        if(path==null){
            path=java.util.List.copyOf(ChunkStatus.getStatusList());
            if(path.isEmpty() || path.get(0)!=ChunkStatus.EMPTY)return false;
            for(int i=0;i<path.size();i++)if(path.get(i).getIndex()!=i)return false;
            modzuozhi_statuses=path;
        }
        int target=targetStatus.getIndex();
        return target>=0 && target<path.size() && path.get(target)==targetStatus;
    }
    @Override public void modzuozhi$dispatch(int index,boolean generate){
        var path=modzuozhi_statuses;
        ChunkStatus layer=path.get(index);
        needsGeneration=generate;
        scheduleLayer(layer,generate);
        scheduledStatus=layer;
    }
    @Override public CompletableFuture<?> modzuozhi$awaitLayer(){return waitForScheduledLayer();}
    @Override public void modzuozhi$release(){releaseClaim();}
}
