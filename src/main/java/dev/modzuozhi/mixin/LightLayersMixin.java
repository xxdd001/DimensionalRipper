package dev.modzuozhi.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.modzuozhi.ModZuozhi;
import dev.modzuozhi.core.dimthread.LightLayers;
import net.minecraft.server.level.ThreadedLevelLightEngine;
import net.minecraft.world.level.lighting.*;
import org.spongepowered.asm.mixin.*;

@Mixin(LevelLightEngine.class)
public abstract class LightLayersMixin {
    @Shadow @Final private LightEngine<?,?> blockEngine;
    @Shadow @Final private LightEngine<?,?> skyEngine;
    @Unique private final LightLayers modzuozhi_split=new LightLayers();

    @WrapMethod(method="runLightUpdates")
    private int modzuozhi_splitLayers(Operation<Integer> original){
        if(!LightLayers.ENABLED || !ModZuozhi.isEnabled()
                || ((Object)this).getClass()!=ThreadedLevelLightEngine.class
                || blockEngine==null || skyEngine==null
                || blockEngine.getClass()!=BlockLightEngine.class || skyEngine.getClass()!=SkyLightEngine.class
                || !modzuozhi_split.eligible(System.nanoTime())
                || !blockEngine.hasLightWork() || !skyEngine.hasLightWork())return original.call();
        return modzuozhi_split.update(blockEngine::runLightUpdates,skyEngine::runLightUpdates,()->original.call());
    }
}
