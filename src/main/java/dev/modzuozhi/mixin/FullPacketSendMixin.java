package dev.modzuozhi.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.*;
import dev.modzuozhi.ModZuozhi;
import dev.modzuozhi.core.dimthread.*;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.network.*;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.lighting.LevelLightEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import java.util.BitSet;

@Mixin(PlayerChunkSender.class)
public abstract class FullPacketSendMixin {
    @WrapOperation(method="sendChunk",at=@At(value="NEW",
            target="net/minecraft/network/protocol/game/ClientboundLevelChunkWithLightPacket"))
    private static ClientboundLevelChunkWithLightPacket modzuozhi$fullPacket(LevelChunk source,LevelLightEngine light,
            BitSet sky,BitSet block,Operation<ClientboundLevelChunkWithLightPacket> original,
            ServerGamePacketListenerImpl listener,ServerLevel level,LevelChunk sending){
        var packet=original.call(source,light,sky,block);
        if(ModZuozhi.isEnabled() && !listener.getConnection().isMemoryConnection() && source==sending && DimThreadCore.owns(Thread.currentThread())
                && (Object)packet instanceof PacketBody.Owner owner){
            owner.modzuozhi$prepareBody(level.registryAccess(),listener.getConnectionType());
        }
        return packet;
    }
}
