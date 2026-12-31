def extend(stub,f):
 def append(name,s):f[name]=f[name].rstrip()[:-1]+s+'}'
 a='net.minecraft.server.level'
 m='dev.modzuozhi.core.dimthread'
 n='net.minecraft.network'
 c='net.minecraft.world.level.chunk'
 t='net.neoforged.neoforge.network.connection'
 stub('org.spongepowered.asm.mixin','Mutable','public @interface Mutable{}')
 stub('org.spongepowered.asm.mixin.gen','Invoker','public @interface Invoker{String value();}')
 stub('javax.annotation','Nullable','public @interface Nullable{}')
 append('CallbackInfo','public void cancel(){}')
 append('ChunkResult','boolean isSuccess(); static <T> ChunkResult<T> of(T obj){return null;}')
 append('ChunkGenerationTask','public void markForCancellation(){}')
 append('GenerationChunkHolder','public int getGenerationRefCount(){return 0;}public net.minecraft.world.level.ChunkPos getPos(){return null;}')
 f['ChunkHolder']=f['ChunkHolder'].replace('public Object getPos(){return null;}','')
 append('ChunkMap','public ChunkGenerationTask scheduleGenerationTask(net.minecraft.world.level.chunk.status.ChunkStatus s,net.minecraft.world.level.ChunkPos p){return null;}')
 append('TerrainScheduler','public static TerrainScheduler beginReschedule(Object a,Object b,long l){return null;} public void restore(){} public void publish(){}')
 stub('net.minecraft.util','StaticCache2D','public class StaticCache2D<T>{}')
 stub(c+'.status','ChunkStep','public record ChunkStep(ChunkStatus targetStatus){}')
 stub(a,'GeneratingChunkMap','public interface GeneratingChunkMap {java.util.concurrent.CompletableFuture<net.minecraft.world.level.chunk.ChunkAccess> applyStep(GenerationChunkHolder h,net.minecraft.world.level.chunk.status.ChunkStep s,net.minecraft.util.StaticCache2D<GenerationChunkHolder> n);}')
 stub(a,'ChunkTrackingView','public interface ChunkTrackingView {record Positioned() implements ChunkTrackingView{}}')
 stub(a,'ServerLevel','public class ServerLevel {public net.minecraft.core.RegistryAccess registryAccess(){return null;}}')
 stub(t,'ConnectionType','public enum ConnectionType{ VANILLA,NEOFORGE }')
 stub('net.minecraft.core','RegistryAccess','public interface RegistryAccess{}')
 stub('net.minecraft.nbt','CompoundTag','public class CompoundTag {public CompoundTag copy(){return new CompoundTag();}}')
 stub('net.minecraft.server.network','ServerGamePacketListenerImpl','public class ServerGamePacketListenerImpl {public net.minecraft.network.Connection getConnection(){return null;} public net.neoforged.neoforge.network.connection.ConnectionType getConnectionType(){return null;}}')
 stub(n,'RegistryFriendlyByteBuf','''import net.neoforged.neoforge.network.connection.ConnectionType;import net.minecraft.core.RegistryAccess;
 public class RegistryFriendlyByteBuf extends FriendlyByteBuf {public RegistryFriendlyByteBuf(Object buf,RegistryAccess r,ConnectionType t){super(buf);}
 public RegistryAccess registryAccess(){return null;}public ConnectionType getConnectionType(){return null;}public void writeBytes(byte[] b){}}''')
 append('Unpooled','public static Unpooled buffer(int a,int b){return new Unpooled();}public int readableBytes(){return 0;}public void readBytes(byte[] b){} public void release(){}')
 append('ClientboundLevelChunkWithLightPacket','public static final ClientboundLevelChunkWithLightPacket STREAM_CODEC=new ClientboundLevelChunkWithLightPacket(); public void encode(net.minecraft.network.RegistryFriendlyByteBuf out,ClientboundLevelChunkWithLightPacket packet){}')

 append('ChunkStatus','public static final ChunkStatus FULL=new ChunkStatus();')
 stub(c,'ImposterProtoChunk','public class ImposterProtoChunk extends ChunkAccess{}')
