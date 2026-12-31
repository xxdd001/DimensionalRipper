package dev.modzuozhi.mixin;

import dev.modzuozhi.core.dimthread.PerfStats;
import net.minecraft.server.network.PlayerChunkSender;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(PlayerChunkSender.class)
public abstract class TerrainSendStatsMixin {
    @Inject(method = "markChunkPendingToSend", at = @At("RETURN"), require = 0)
    private void modzuozhi$pending(LevelChunk chunk, CallbackInfo ci) {
        var stats = PerfStats.owner();
        if (dev.modzuozhi.core.dimthread.ProgressLane.ENABLED && (Object)chunk.getLevel() instanceof ServerLevel level)
            dev.modzuozhi.core.dimthread.DimThreadCore.MANAGER.signalChunkSend(level);
        if (stats != null) stats.pipeline.mark(this,chunk.getPos().toLong());
    }

    @Inject(method = "dropChunk", at = @At("RETURN"), require = 0)
    private void modzuozhi$drop(ServerPlayer player, ChunkPos pos, CallbackInfo ci) {
        var stats = PerfStats.owner();
        if (stats != null) stats.pipeline.finish(this,pos.toLong(),false);
    }

    @Inject(method = "sendChunk", at = @At("RETURN"), require = 0)
    private static void modzuozhi$countTerrainSend(ServerGamePacketListenerImpl listener,
            ServerLevel level, LevelChunk chunk, CallbackInfo ci) {
        var stats = PerfStats.owner();
        if (stats != null) {
            stats.pipeline.finish(listener.chunkSender,chunk.getPos().toLong(),true);
        }
    }
}
