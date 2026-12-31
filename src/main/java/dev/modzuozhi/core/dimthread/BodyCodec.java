package dev.modzuozhi.core.dimthread;

import io.netty.buffer.Unpooled;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.neoforged.neoforge.network.connection.ConnectionType;

public final class BodyCodec {
    private BodyCodec(){}
    private static final ThreadLocal<Boolean> WORKER=new ThreadLocal<>();
    public static boolean inWorker(){return WORKER.get()==Boolean.TRUE;}
    public static byte[] encode(ClientboundLevelChunkWithLightPacket packet,Object registry,Object connectionType){
        var raw=Unpooled.buffer(32768,8388608);
        try{
            WORKER.set(Boolean.TRUE);
            var buffer=new RegistryFriendlyByteBuf(raw,(RegistryAccess)registry,(ConnectionType)connectionType);
            ClientboundLevelChunkWithLightPacket.STREAM_CODEC.encode(buffer,packet);
            byte[] bytes=new byte[raw.readableBytes()];
            raw.readBytes(bytes);
            return bytes;
        }finally{WORKER.remove();raw.release();}
    }
}
