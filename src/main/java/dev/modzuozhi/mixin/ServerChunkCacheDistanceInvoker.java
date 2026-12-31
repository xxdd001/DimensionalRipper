package dev.modzuozhi.mixin;

import net.minecraft.server.level.ServerChunkCache;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** 暴露 {@code ServerChunkCache.runDistanceManagerUpdates()} 给驱动线程调用。 */
@Mixin(ServerChunkCache.class)
public interface ServerChunkCacheDistanceInvoker {
    @Invoker("runDistanceManagerUpdates")
    boolean modzuozhi$invokeRunDistanceUpdates();
}
