package dev.modzuozhi.core.dimthread;

import io.netty.channel.*;
import io.netty.util.ReferenceCountUtil;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import java.nio.channels.ClosedChannelException;
import java.util.concurrent.CompletableFuture;

/** Outbound barrier before vanilla encoding. ACK, bundle and batch packets keep their order. */
public final class ChunkWire extends ChannelDuplexHandler {
    private WireOrder order;
    private final PacketBody.Demand demand=new PacketBody.Demand();
    @Override public void handlerAdded(ChannelHandlerContext ctx){order=new WireOrder(ctx.executor());}
    @Override public void handlerRemoved(ChannelHandlerContext ctx){order.close(new ClosedChannelException());}
    @Override public void channelInactive(ChannelHandlerContext ctx){
        order.close(new ClosedChannelException());
        ctx.fireChannelInactive();
    }
    @Override public void write(ChannelHandlerContext ctx,Object msg,ChannelPromise promise){
        if(msg instanceof PacketBody.Owner packetBody)packetBody.modzuozhi$outbound(demand);
        var ready=msg instanceof PacketBody.Owner body?body.modzuozhi$encoded():msg instanceof ClientboundLevelChunkWithLightPacket packet
                && (Object)packet.getChunkData() instanceof PacketWork.Ready gate?gate.modzuozhi$encoded():null;
        if(order.idle() && (ready==null || ready.isDone() && !ready.isCompletedExceptionally())){
            ctx.write(msg,promise);return;
        }
        if(ready!=null)PacketWork.deferred();
        order.add(new WireOrder.Item(){
            public CompletableFuture<Void> ready(){return ready;}
            public void write(){ctx.write(msg,promise);}
            public void discard(Throwable reason){
                ReferenceCountUtil.release(msg);promise.tryFailure(reason);
                if(!(reason instanceof ClosedChannelException))ctx.close();
            }
        });
    }
    @Override public void flush(ChannelHandlerContext ctx){
        ctx.flush();
        if(!order.idle())order.add(new WireOrder.Item(){
            public CompletableFuture<Void> ready(){return null;}
            public void write(){ctx.flush();}
            public void discard(Throwable reason){}
        });
    }
}
