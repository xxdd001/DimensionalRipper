package dev.modzuozhi.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.modzuozhi.core.dimthread.*;
import net.minecraft.server.level.ServerEntity;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerPlayerConnection;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.*;
import java.util.Set;

@Mixin(targets="net.minecraft.server.level.ChunkMap$TrackedEntity")
public abstract class PlayerRangeMixin implements MoveGrid.Node {
    @Shadow @Final private Entity entity;
    @Shadow @Final private ServerEntity serverEntity;
    @Shadow @Final private int range;
    @Shadow @Final private Set<ServerPlayerConnection> seenBy;
    @Shadow private int scaledRange(int base){throw new AssertionError();}

    @Override public Object modzuozhi$player(){return entity instanceof ServerPlayer ? entity:null;}
    @Override public Object modzuozhi$connection(){return entity instanceof ServerPlayer p?p.connection:null;}
    @Override public double modzuozhi$x(){return entity.getX();}
    @Override public double modzuozhi$z(){return entity.getZ();}
    @Override public int modzuozhi$radius(){
        if(entity.isVehicle())return -1;
        var base=serverEntity.getPositionBase();
        if(TrackingBounds.outside(entity.getX(),entity.getZ(),base.x,base.z,16))return -1;
        int scaled=scaledRange(range);
        return scaled<0 || scaled>1008?-1:scaled+16;
    }
    @Override public Set<?> modzuozhi$observers(){return seenBy;}

    // No passenger traversal or stream allocation on the common single-rider-free path.
    @WrapMethod(method="getEffectiveRange")
    private int modzuozhi$directRange(Operation<Integer> original){
        if(entity instanceof ServerPlayer && !entity.isVehicle() && PlayerPacketQueue.isExecuting())
            return scaledRange(range);
        return original.call();
    }

    @Unique private int modzuozhi$retained;

    // Both directions of ChunkMap.move ultimately call updatePlayer.
    @WrapMethod(method="updatePlayer")
    private void modzuozhi$testPair(ServerPlayer viewer,Operation<Void> original){
        if(entity!=viewer && entity instanceof ServerPlayer && !entity.isVehicle()
                && PlayerPacketQueue.isExecuting() && viewer.connection!=null){
            int retained=modzuozhi$retained;
            modzuozhi$retained=TrackingBounds.retained(retained);
            if(!TrackingBounds.probe(retained)){
                original.call(viewer);
                return;
            }
            double x=viewer.getX(),z=viewer.getZ();
            int limit=scaledRange(range);
            var stats=PerfStats.owner();
            if(TrackingBounds.outside(entity.getX(),entity.getZ(),x,z,limit)){
                var base=serverEntity.getPositionBase();
                if(TrackingBounds.outside(base.x,base.z,x,z,limit) && !seenBy.contains(viewer.connection)){
                    modzuozhi$retained=0;
                    if(stats!=null)stats.pruned.increment();
                    return;
                }
            }
            if(stats!=null)stats.nearby.increment();
        }
        original.call(viewer);
    }
}
