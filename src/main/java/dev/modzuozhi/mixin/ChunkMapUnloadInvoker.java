package dev.modzuozhi.mixin;

import net.minecraft.server.level.ChunkMap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

import java.util.function.BooleanSupplier;

/** 暴露 {@code ChunkMap.processUnloads(BooleanSupplier)} 给维护切片调用。 */
@Mixin(ChunkMap.class)
public interface ChunkMapUnloadInvoker {
    @Invoker("processUnloads")
    void modzuozhi$processUnloads(BooleanSupplier hasTime);
}
