package dev.modzuozhi.mixin;

import net.minecraft.server.level.ThreadedLevelLightEngine;
import net.minecraft.world.level.ChunkPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** 暴露受保护的 {@code updateChunkStatus(ChunkPos)} 给卸载收尾逻辑。 */
@Mixin(ThreadedLevelLightEngine.class)
public interface ThreadedLevelLightEngineInvoker {
    @Invoker("updateChunkStatus")
    void modzuozhi$updateChunkStatus(ChunkPos pos);
}
