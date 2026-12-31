package dev.modzuozhi.mixin;
import dev.modzuozhi.core.dimthread.TerrainIO;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.world.level.chunk.storage.ChunkStorage;
import net.minecraft.world.level.chunk.storage.IOWorker;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ChunkStorage.class)
public abstract class ChunkStorageIOMixin {
    @Shadow @Final private IOWorker worker;
    @Inject(method="<init>",at=@At("RETURN"))
    private void modzuozhi_bindChunkIO(CallbackInfo ci){
        if((Object)this instanceof ChunkMap && (Object)worker instanceof TerrainIO.Owner owner)
            owner.modzuozhi$bindTerrainIO();
    }
}
