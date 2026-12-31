package dev.modzuozhi.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.*;
import dev.modzuozhi.ModZuozhi;
import dev.modzuozhi.core.dimthread.*;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;
import java.util.concurrent.CompletableFuture;

@Mixin(ClientboundLevelChunkPacketData.class)
public abstract class ChunkPayloadMixin implements PacketWork.Ready {
    @Unique private volatile CompletableFuture<Void> modzuozhi$ready;
    @Override public CompletableFuture<Void> modzuozhi$encoded(){return modzuozhi$ready;}

    @WrapOperation(method="<init>(Lnet/minecraft/world/level/chunk/LevelChunk;)V",at=@At(value="INVOKE",
        target="Lnet/minecraft/network/protocol/game/ClientboundLevelChunkPacketData;extractChunkData(Lnet/minecraft/network/FriendlyByteBuf;Lnet/minecraft/world/level/chunk/LevelChunk;)V"),require=0)
    private void modzuozhi$encode(FriendlyByteBuf out,LevelChunk chunk,Operation<Void> original){
        if(ModZuozhi.isEnabled() && DimThreadCore.owns(Thread.currentThread()) && out.hasArray()
                && out.arrayOffset()==0 && out.writerIndex()==0 && out.array().length==out.capacity()){
            byte[] bytes=out.array();
            modzuozhi$ready=PacketWork.tryEncode(()->SectionPayload.snapshot(chunk,bytes));
            if(modzuozhi$ready!=null){out.writerIndex(bytes.length);return;}
        }
        original.call(out,chunk);
    }
    // Local connections and third-party packet readers can bypass the network handler.
    @Inject(method="write",at=@At("HEAD"))
    private void modzuozhi$beforeWrite(CallbackInfo ci){
        if(modzuozhi$ready!=null)modzuozhi$ready.join();
    }
    @Inject(method="getReadBuffer",at=@At("HEAD"))
    private void modzuozhi$beforeRead(CallbackInfoReturnable<FriendlyByteBuf> ci){
        if(modzuozhi$ready!=null)modzuozhi$ready.join();
    }
}
