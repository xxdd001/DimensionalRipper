"""JDK 21 + Python 3, no network. Compile the actual scheduler/collections against minimal fixtures."""
from pathlib import Path
import tempfile, subprocess, sys
root=Path(__file__).resolve().parents[1]
src=root/'src/main/java/dev/modzuozhi/core'
test=root/'verification'
legacy=len(sys.argv)>1
if legacy:src=Path(sys.argv[1]).resolve()/'main/java/dev/modzuozhi/core'
with tempfile.TemporaryDirectory() as tmp:
 w=Path(tmp)
 def stub(pkg,n,s):
  (w/(n+'.java')).write_text('package '+pkg+'; '+s)
 a='dev.modzuozhi.core.dimthread'
 b='net.minecraft.server.level'
 c='it.unimi.dsi.fastutil.longs'
 stub('net.minecraft.server','MinecraftServer','public class MinecraftServer {}')
 stub('dev.modzuozhi','ModZuozhi','public class ModZuozhi {public static boolean isEnabled(){return true;} public static final ModZuozhi LOGGER=new ModZuozhi(); public volatile int warnings; public void warn(String s,Object...o){warnings++;} public void info(String s,Object...o){} public void error(String s,Throwable t){throw new AssertionError(t);} }')
 stub(a,'DimThreadCore','public class DimThreadCore {public static final DimThreadCore LOGGER=new DimThreadCore(); public void warn(String s,Throwable t){throw new AssertionError(t);} public static final DimThreadCore MANAGER=new DimThreadCore(); public boolean isClientPaused(){return false;} public boolean isActive(Object s){return true;}}')
 stub(a,'FaultGuard','public class FaultGuard {static boolean allows(Object s){return true;}}')
 if not legacy:stub(a,'FullChunkConversion','import java.util.concurrent.*; public class FullChunkConversion {static boolean ENABLED=true;static DecodeLane decoder(ThreadPoolExecutor pool){return new DecodeLane(pool,pool,0);}}')
 if legacy:stub(a,'PerfStats','public class PerfStats {static PerfStats current(){return null;} java.util.concurrent.atomic.LongAdder distance,distanceBusy,distanceNs;}')
 stub('dev.modzuozhi.mixin','ServerChunkCacheDistanceInvoker','public interface ServerChunkCacheDistanceInvoker {boolean modzuozhi$invokeRunDistanceUpdates();}')
 stub(b,'ServerChunkCache','public class ServerChunkCache implements dev.modzuozhi.mixin.ServerChunkCacheDistanceInvoker { public Runnable step=()->{}; public boolean modzuozhi$invokeRunDistanceUpdates(){step.run();return false;} }')
 stub(b,'ServerLevel','import net.minecraft.server.MinecraftServer; public class ServerLevel { final MinecraftServer server=new MinecraftServer(); public final ServerChunkCache cache=new ServerChunkCache(); public ServerChunkCache getChunkSource(){return cache;} public Object dimension(){return this;} public MinecraftServer getServer(){return server;} }')
 stub(b,'DistanceManager','import '+a+'.DistanceManagerLock; public class DistanceManager implements DistanceManagerLock.Owner {final DistanceManagerLock lock=DistanceManagerLock.create(); public DistanceManagerLock modzuozhi_distanceLock(){return lock;}}')
 stub(b,'ChunkMap','public class ChunkMap {}')
 stub(b,'ChunkGenerationTask','public class ChunkGenerationTask {public ChunkGenerationTask getCenter(){return this;} public int getQueueLevel(){return 1;} public java.util.concurrent.CompletableFuture<?> runUntilWait(){return null;}}')
 stub('net.minecraft.world.level','ChunkPos','public record ChunkPos(int x,int z){public long toLong(){return (x&0xffffffffL)|((long)z<<32);} public static int getX(long p){return (int)p;}public static int getZ(long p){return (int)(p>>32);}}')
 stub('net.minecraft.world.level.chunk','ChunkAccess','public class ChunkAccess {}')
 stub('net.minecraft','Util','public class Util {public static java.util.concurrent.ExecutorService backgroundExecutor(){return java.util.concurrent.ForkJoinPool.commonPool();}}')
 stub(c,'LongIterator','public interface LongIterator extends java.util.PrimitiveIterator.OfLong {}')
 stub(c,'AbstractLongSet','public abstract class AbstractLongSet {public abstract LongIterator iterator(); public abstract boolean isEmpty(); public abstract boolean add(long p); public abstract boolean remove(long p); public abstract boolean contains(long p); public abstract int size(); public abstract void clear();}')
 stub(c,'LongLinkedOpenHashSet','public class LongLinkedOpenHashSet extends java.util.LinkedHashSet<Long> { public boolean add(long p){return super.add(p);} public boolean remove(long p){return super.remove(p);} public boolean contains(long p){return super.contains(p);} public long firstLong(){return iterator().next();}}')
 names=['ChunkDriver','TerrainScheduler','TerrainCompute','DistanceManagerLock']
 extra=[] if legacy else [src/'dimthread/PerfStats.java',src/'dimthread/PipelineSample.java',src/'dimthread/DecodeLane.java',src/'dimthread/LightPulse.java',src/'dimthread/SendWindow.java',test/'Pipeline.java',src/'dimthread/UnloadWrites.java',src/'dimthread/StallProbe.java',src/'collection/UnloadSet.java',src/'collection/DirtySections.java',test/'StallTest.java',test/'RaceTest.java']
 if not legacy:
  extra.extend(src/'dimthread'/(n+'.java') for n in ['TerrainPacing','ProgressLane','PlayerPacketQueue','ViewMemo','HolderLife','PacketBody','MoveGrid','ChunkPump','HolderMachine','TrackingBounds','PacketWork','WireOrder','LayerMachine','TerrainIO','UnloadBudget','MaintenanceCpu','SendPlan','LightLayers'])
  extra.extend([test/'Routes118.java',test/'Routes119.java',test/'Routes120.java',test/'Routes121.java',test/'Routes122.java',test/'Routes123.java'])
 files=[src/'dimthread'/(n+'.java') for n in names]+list(w.glob('*.java'))+extra+[test/'Probe.java',test/'Throughput.java']
 subprocess.run(['java','-m','jdk.compiler/com.sun.tools.javac.Main','-d',str(w),*map(str,files)],check=True)
 if not legacy:
  for g in ['true','false','true']:
   subprocess.run(['java','-ea','-cp',str(w),a+'.Routes123'],check=True,timeout=30)
   subprocess.run(['java','-ea','-cp',str(w),a+'.Routes122'],check=True,timeout=30)
   subprocess.run(['java','-ea','-cp',str(w),a+'.Routes121'],check=True,timeout=30)
   subprocess.run(['java','-ea','-cp',str(w),a+'.Routes120'],check=True,timeout=30)
   subprocess.run(['java','-ea','-cp',str(w),a+'.Routes119'],check=True,timeout=30)
   subprocess.run(['java','-ea','-Ddimensionalripper.experimentalLayerMachine=true','-Ddimensionalripper.experimentalLightLayers=true','-Ddimensionalripper.disableDependencyGroups='+g,'-cp',str(w),a+'.Routes118'],check=True,timeout=30)
 for i in range(3):
  for name in (['Probe'] if legacy else ['Probe','RaceTest']):
   subprocess.run(['java','-ea','-Ddimensionalripper.chunkDriverPollMs=60000','-Ddimensionalripper.terrainThreads=4','-cp',str(w),a+'.'+name,str(legacy)],check=True,timeout=35)
 subprocess.run(['java','-ea','-cp',str(w),a+'.Throughput'],check=True,timeout=45)
 if not legacy:subprocess.run(['java','-ea','-cp',str(w),a+'.StallTest'],check=True,timeout=20)
 if not legacy:
  for i in range(3):
   for flag in (['false','true'] if i%2==0 else ['true','false']):
    switches=['-Ddimensionalripper.disable'+n+'='+flag for n in ['SendWindow','DependencyGroups','DirectTerrain','LightPulse','DecodeLane','PlayerWake']]
    subprocess.run(['java','-ea','-Ddimensionalripper.terrainThreads=4',*switches,'-cp',str(w),a+'.Pipeline',str(flag=='false')],check=True,timeout=45)

if not legacy: subprocess.run([sys.executable,str(test/"hooks118.py")],check=True,timeout=40)

if not legacy: subprocess.run([sys.executable,str(test/"checkpoints121.py")],check=True,timeout=60)
if not legacy: subprocess.run([sys.executable,str(test/"idle122.py")],check=True,timeout=40)
if not legacy: subprocess.run([sys.executable,str(test/"entity124.py")],check=True,timeout=360)
