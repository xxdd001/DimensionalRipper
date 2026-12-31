package dev.modzuozhi.mixin;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.modzuozhi.ModZuozhi;
import dev.modzuozhi.core.dimthread.SendPlan;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.PlayerChunkSender;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import java.util.*;

@Mixin(PlayerChunkSender.class)
public abstract class SendPlanMixin {
    @Shadow @Final private LongSet pendingChunks;
    @Shadow @Final private boolean memoryConnection;
    @Shadow private float batchQuota;
    @Unique private final SendPlan modzuozhi_plan=new SendPlan();

    @Inject(method="markChunkPendingToSend",at=@At("HEAD"))
    private void modzuozhi_markPlan(LevelChunk chunk,CallbackInfo ci){modzuozhi_plan.changed();}
    @Inject(method="dropChunk",at=@At("HEAD"))
    private void modzuozhi_dropPlan(ServerPlayer player,ChunkPos pos,CallbackInfo ci){modzuozhi_plan.changed();}

    @WrapMethod(method="collectChunksToSend")
    private List<LevelChunk> modzuozhi_collect(ChunkMap map,ChunkPos pos,Operation<List<LevelChunk>> original) {
        if(!SendPlan.ENABLED || memoryConnection || !ModZuozhi.isEnabled())return original.call(map,pos);
        int quota=(int)batchQuota;
        long center=pos.toLong();
        long[] keys=modzuozhi_plan.ready(center,pendingChunks.size(),quota);
        if(keys!=null){
            int from=modzuozhi_plan.cursor();
            List<LevelChunk> selected=new ArrayList<>(quota);
            for(int i=from;i<from+quota;i++){
                if(!pendingChunks.contains(keys[i]))break;
                LevelChunk chunk=map.getChunkToSend(keys[i]);
                if(chunk==null || chunk.getPos().toLong()!=keys[i])break;
                selected.add(chunk);
            }
            // Commit only a fully valid prefix, keeping the vanilla batch/ack protocol.
            if(selected.size()==quota && modzuozhi_plan.ready(center,pendingChunks.size(),quota)==keys){
                for(int i=from;i<from+quota;i++)pendingChunks.remove(keys[i]);
                modzuozhi_plan.consumed(quota);
                return selected;
            }
            modzuozhi_plan.invalidate();
        }
        List<LevelChunk> sent=original.call(map,pos);
        if(pendingChunks.size()>=128)
            modzuozhi_plan.prepare(center,pendingChunks.size(),pendingChunks::toLongArray);
        return sent;
    }
}
