package dev.modzuozhi.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.*;
import dev.modzuozhi.core.dimthread.*;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ChunkTrackingView;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(ChunkMap.class)
public abstract class TrackingViewMemoMixin {
    @Unique private static final ThreadLocal<ViewMemo> modzuozhi$viewMemo=ThreadLocal.withInitial(ViewMemo::new);
    @WrapOperation(method="isChunkTracked",at=@At(value="INVOKE",
        target="Lnet/minecraft/server/level/ChunkTrackingView;contains(II)Z"),require=0)
    private boolean modzuozhi$inView(ChunkTrackingView view,int x,int z,Operation<Boolean> original){
        if(!(view instanceof ChunkTrackingView.Positioned) || !PlayerPacketQueue.isExecuting()
                || !DimThreadCore.owns(Thread.currentThread()))return original.call(view,x,z);
        var memo=modzuozhi$viewMemo.get();
        int cached=memo.read(view,x,z);
        if(cached>=0)return cached!=0;
        boolean in=original.call(view,x,z);
        memo.put(view,x,z,in);
        return in;
    }
}
