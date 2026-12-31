package dev.modzuozhi.mixin;
import net.minecraft.server.level.*;
import net.minecraft.world.level.ChunkPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(ChunkMap.class)
public interface HolderStatusAccess {
    @Invoker("onFullChunkStatusChange")
    void modzuozhi$publishStatus(ChunkPos position,FullChunkStatus status);
}
