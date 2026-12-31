package dev.modzuozhi.mixin;

import dev.modzuozhi.core.dimthread.ChunkWire;
import io.netty.channel.ChannelHandlerContext;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Connection.class)
public abstract class ChunkWireMixin {
    @Inject(method="channelActive",at=@At("RETURN"))
    private void modzuozhi$install(ChannelHandlerContext ctx,CallbackInfo ci){
        var connection=(Connection)(Object)this;
        if(connection.getReceiving()==PacketFlow.SERVERBOUND && !connection.isMemoryConnection())
            ctx.pipeline().addBefore(ctx.name(),"dimensionalripper_chunk_order",new ChunkWire());
    }
}
