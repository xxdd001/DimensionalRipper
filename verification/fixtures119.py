def extend(stub,fixtures):
 fixtures["Inject"]=fixtures["Inject"].replace("String method()","String[] method()")
 level='net.minecraft.server.level' 
 chunk='net.minecraft.world.level.chunk'
 core='dev.modzuozhi.core.dimthread'
 net='net.minecraft.network'
 chan='io.netty.channel'
 stub('org.spongepowered.asm.mixin.injection.callback','CallbackInfoReturnable','public class CallbackInfoReturnable<T> {}')
 stub('com.llamalad7.mixinextras.injector.wrapoperation','WrapOperation','public @interface WrapOperation {String method(); org.spongepowered.asm.mixin.injection.At at(); int require() default 1;}')
 stub('net.minecraft.world.entity','Entity','public class Entity {public boolean isVehicle(){return false;} public double getX(){return 0;} public double getZ(){return 0;}}')
 stub(level,'ServerPlayer','public class ServerPlayer extends net.minecraft.world.entity.Entity {public Object connection;}')
 stub(level,'ServerEntity','public class ServerEntity {public static class V {public double x,z;} public V getPositionBase(){return new V();}}')
 stub('net.minecraft.server.network','ServerPlayerConnection','public interface ServerPlayerConnection {}')
 stub(core,'PlayerPacketQueue','public class PlayerPacketQueue {public static boolean isExecuting(){return true;}}')
 stub(core,'PerfStats','public class PerfStats { public java.util.concurrent.atomic.LongAdder pruned,nearby; public static PerfStats owner(){return null;}}')
 stub(core,'ChunkDriver','public class ChunkDriver {public interface TicketExecutor extends java.util.concurrent.Executor{java.util.concurrent.Executor original();}}')
 stub(core,'DimThreadCore','public class DimThreadCore {public static boolean owns(Thread t){return true;}}')
 stub(core,'TerrainScheduler','public class TerrainScheduler {public static boolean enabled(Object o){return true;}}')
 stub(level,'FullChunkStatus','public enum FullChunkStatus {INACCESSIBLE,FULL,BLOCK_TICKING,ENTITY_TICKING}')
 stub(level,'ChunkLevel','public class ChunkLevel {public static FullChunkStatus fullStatus(int i){return null;} public static net.minecraft.world.level.chunk.status.ChunkStatus generationStatus(int i){return null;}}')
 stub(level,'ChunkResult','public interface ChunkResult<T>{}')
 stub(level,'ChunkGenerationTask','public class ChunkGenerationTask {public net.minecraft.world.level.chunk.status.ChunkStatus targetStatus;}')
 stub(level,'GenerationChunkHolder','public class GenerationChunkHolder {public int getTicketLevel(){return 0;}}')
 stub(level,'ChunkHolder','''public class ChunkHolder extends GenerationChunkHolder {
 public interface LevelChangeListener {void onLevelChange(Object p,java.util.function.IntSupplier before,int now,java.util.function.IntConsumer done);}
 public int getQueueLevel(){return 0;}public Object getPos(){return null;}}''')
 fixtures['ChunkMap']=fixtures['ChunkMap'].rstrip()[:-1]+''.join('public java.util.concurrent.CompletableFuture<ChunkResult<net.minecraft.world.level.chunk.LevelChunk>> prepare'+n+'Chunk(ChunkHolder h){return null;}' for n in ['Accessible','Ticking','EntityTicking'])+'}'
 stub(chunk,'ChunkAccess','public class ChunkAccess{}')
 stub(chunk,'LevelChunk','public record LevelChunk(net.minecraft.world.level.ChunkPos getPos,LevelChunkSection[] getSections){}')
 stub(chunk,'LevelChunkSection','public class LevelChunkSection {public PalettedContainer<String> getStates(){return null;} public Object getBiomes(){return null;}}')
 stub(chunk,'PalettedContainer','public class PalettedContainer<T> {public PalettedContainer<T> copy(){return this;}public void write(net.minecraft.network.FriendlyByteBuf buf){}}')
 stub(net,'FriendlyByteBuf','''public class FriendlyByteBuf {public FriendlyByteBuf(Object b){} public void writeShort(int v){} public boolean hasArray(){return true;}
 public int arrayOffset(){return 0;}public byte[] array(){return null;}public int capacity(){return 0;}public int writerIndex(){return 0;}public void writerIndex(int n){} public void release(){}}''')
 stub('io.netty.buffer','Unpooled','public class Unpooled {public static Unpooled wrappedBuffer(byte[] b){return null;}public Object writerIndex(int i){return null;}}')
 stub(net+'.protocol.game','ClientboundLevelChunkPacketData','public class ClientboundLevelChunkPacketData{}')
 stub(net+'.protocol.game','ClientboundLevelChunkWithLightPacket','public class ClientboundLevelChunkWithLightPacket {public ClientboundLevelChunkPacketData getChunkData(){return null;}}')
 stub(net+'.protocol','PacketFlow','public enum PacketFlow {SERVERBOUND, CLIENTBOUND}')
 stub(net,'Connection','public class Connection { public net.minecraft.network.protocol.PacketFlow getReceiving(){return null;}public boolean isMemoryConnection(){return false;}}')
 stub('io.netty.util','ReferenceCountUtil','public class ReferenceCountUtil {public static boolean release(Object o){return false;}}')
 stub(chan,'ChannelPromise','public interface ChannelPromise {boolean tryFailure(Throwable e);}')
 stub(chan,'ChannelHandlerContext','''public interface ChannelHandlerContext {java.util.concurrent.Executor executor();void fireChannelInactive(); void write(Object msg,ChannelPromise p); void close();void flush();
 String name(); ChannelHandlerContext pipeline();void addBefore(String name,String id,ChannelDuplexHandler h);}''')
 stub(chan,'ChannelDuplexHandler','''public class ChannelDuplexHandler {public void handlerAdded(ChannelHandlerContext c){} public void handlerRemoved(ChannelHandlerContext c){}
 public void channelInactive(ChannelHandlerContext c){} public void write(ChannelHandlerContext ctx,Object msg,ChannelPromise promise){} public void flush(ChannelHandlerContext ctx){}}''')
