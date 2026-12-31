package dev.modzuozhi.mixin;

import dev.modzuozhi.core.dimthread.TerrainScheduler;
import net.minecraft.server.level.ChunkMap;
import dev.modzuozhi.core.dimthread.LightPulse;
import net.minecraft.server.level.ThreadedLevelLightEngine;
import net.minecraft.util.thread.ProcessorMailbox;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import java.util.concurrent.CompletableFuture;

@Mixin(ThreadedLevelLightEngine.class)
public abstract class LightPulseMixin {
    @Shadow @Final private ProcessorMailbox<Runnable> taskMailbox;
    @Shadow @Final private ChunkMap chunkMap;
    @Unique private LightPulse modzuozhi_lightPulse;

    @Inject(method="<init>",at=@At("RETURN"))
    private void modzuozhi_initPulse(CallbackInfo ci) {
        if(LightPulse.ENABLED)
            modzuozhi_lightPulse=new LightPulse(taskMailbox::tell,((ThreadedLevelLightEngine)(Object)this)::tryScheduleUpdate,
                    ()->TerrainScheduler.enabled(chunkMap));
    }
    @Inject(method={"initializeLight","lightChunk"},at=@At("RETURN"),require=0)
    private void modzuozhi_afterLighting(CallbackInfoReturnable<CompletableFuture<?>> ci) {
        if(modzuozhi_lightPulse!=null)modzuozhi_lightPulse.watch(ci.getReturnValue());
    }
    @Inject(method="close",at=@At("HEAD"),require=0)
    private void modzuozhi_closePulse(CallbackInfo ci) {
        if(modzuozhi_lightPulse!=null)modzuozhi_lightPulse.close();
    }
}
