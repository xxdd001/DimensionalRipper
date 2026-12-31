package dev.modzuozhi.mixin;

import dev.modzuozhi.core.dimthread.*;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import java.util.concurrent.CompletableFuture;

@Mixin(ClientboundLevelChunkWithLightPacket.class)
public abstract class FullPacketMixin implements PacketBody.Owner {
    @Unique private volatile PacketBody modzuozhi$body;
    @Unique private Object modzuozhi$registry,modzuozhi$type;
    @Unique private volatile PacketBody.Demand modzuozhi$consumer;
    @Unique private CompletableFuture<Void> modzuozhi$sections(){
        var packet=(ClientboundLevelChunkWithLightPacket)(Object)this;
        return (Object)packet.getChunkData() instanceof PacketWork.Ready r?r.modzuozhi$encoded():null;
    }
    @Override public CompletableFuture<Void> modzuozhi$encoded(){
        var body=modzuozhi$body;
        return body==null?modzuozhi$sections():body.ready();
    }
    @Override public void modzuozhi$prepareBody(Object registry,Object type){
        modzuozhi$registry=registry;
        modzuozhi$type=type;
        PacketBody.offered();
    }
    @Override public synchronized void modzuozhi$outbound(PacketBody.Demand demand){
        if(modzuozhi$registry==null || modzuozhi$consumer!=null)return;
        modzuozhi$consumer=demand;
        if(!demand.admit())return;
        var packet=(ClientboundLevelChunkWithLightPacket)(Object)this;
        Object registry=modzuozhi$registry,type=modzuozhi$type;
        modzuozhi$body=new PacketBody(registry,type,modzuozhi$sections(),()->BodyCodec.encode(packet,registry,type));
    }
    @Inject(method="write",at=@At("HEAD"),cancellable=true)
    private void modzuozhi$useWireBody(RegistryFriendlyByteBuf out,CallbackInfo ci){
        var body=modzuozhi$body;
        // The worker calls the same codec before publication. It must never wait on itself.
        if(body==null){
            var consumer=modzuozhi$consumer;
            if(consumer!=null && modzuozhi$registry==out.registryAccess()
                    && modzuozhi$type==out.getConnectionType() && !BodyCodec.inWorker())consumer.consumed();
            return;
        }
        byte[] bytes=body.peek(out.registryAccess(),out.getConnectionType());
        if(bytes!=null){out.writeBytes(bytes);modzuozhi$consumer.consumed();ci.cancel();}
    }
}
