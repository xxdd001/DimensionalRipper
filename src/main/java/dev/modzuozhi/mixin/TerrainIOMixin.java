package dev.modzuozhi.mixin;

import dev.modzuozhi.ModZuozhi;
import dev.modzuozhi.core.dimthread.TerrainIO;
import net.minecraft.world.level.chunk.storage.IOWorker;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import java.util.concurrent.Executor;

@Mixin(IOWorker.class)
public abstract class TerrainIOMixin implements TerrainIO.Owner {
    @Unique private TerrainIO modzuozhi_io;
    @ModifyArg(method="<init>",at=@At(value="INVOKE",target="Lnet/minecraft/util/thread/ProcessorMailbox;<init>(Lnet/minecraft/util/thread/StrictQueue;Ljava/util/concurrent/Executor;Ljava/lang/String;)V"),index=1,require=0)
    private Executor modzuozhi_ioDispatcher(Executor original){
        if(!TerrainIO.ENABLED)return original;
        return modzuozhi_io=new TerrainIO(original,ModZuozhi::isEnabled);
    }
    @Override public void modzuozhi$bindTerrainIO(){if(modzuozhi_io!=null)modzuozhi_io.bind();}
}
