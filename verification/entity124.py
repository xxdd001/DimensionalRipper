"""JDK 21, actual entity scheduler with fake game endpoints. Optional argument points to 1.1.23 root."""
from pathlib import Path
import tempfile,subprocess,sys,os
test=Path(__file__).resolve().parent
root=Path(sys.argv[1]) if len(sys.argv)>1 else test.parent
d=root/'src/main/java/dev/modzuozhi/core/dimthread'
pkg='dev.modzuozhi.core.dimthread'
with tempfile.TemporaryDirectory() as t:
 w=Path(t)
 def stub(p,n,s): (w/(n+'.java')).write_text('package '+p+'; '+s)
 stub('net.minecraft.resources','ResourceKey','public class ResourceKey<T>{}')
 stub('net.minecraft.core','BlockPos','public record BlockPos(int getX,int getY,int getZ){}')
 stub('net.minecraft.world.level','Level','public class Level {final net.minecraft.resources.ResourceKey<Level> dim=new net.minecraft.resources.ResourceKey<>(); public net.minecraft.resources.ResourceKey<Level> dimension(){return dim;}}')
 stub('net.minecraft.server.level','ServerLevel','public class ServerLevel extends net.minecraft.world.level.Level{}')
 stub('net.minecraft.server','MinecraftServer','public class MinecraftServer{}')
 stub('net.minecraft.world.entity','Entity','''public class Entity {
 public int count, commits;public long value=17;public boolean removed;
 final int id;final net.minecraft.world.level.Level l;
 public Entity(int i,net.minecraft.world.level.Level v){id=i;l=v;}
 public int getId(){return id;}public boolean isRemoved(){return removed;}
 public net.minecraft.world.level.Level level(){return l;}public Object getType(){return this;}
 }''')
 stub('dev.modzuozhi','ModZuozhi','public class ModZuozhi{public static final ModZuozhi LOGGER=new ModZuozhi();public void info(String s,Object...o){} public void error(String s,Throwable t){throw new AssertionError(t);}}')
 stub(pkg,'DimThreadCore','''class DimThreadCore{static final String MOD_ID="test";
 static final dev.modzuozhi.ModZuozhi LOGGER=dev.modzuozhi.ModZuozhi.LOGGER;
 static final DimThreadCore MANAGER=new DimThreadCore();
 void invalidateThreadCount(){} LevelTickLoop getLoop(Object o){return null;}boolean retired(Object o){return false;}}
 class LevelTickLoop{void tryExecute(Runnable r){throw new AssertionError();}}
 class ChunkLock{java.util.concurrent.locks.Lock acquire(long key){throw new AssertionError();}}
 class FaultGuard{static void isolate(Object o){throw new AssertionError();}
 static void markFailedStage(){throw new AssertionError();}
 static void onBarrierTimeout(){throw new AssertionError();}}''')
 names='EntityTickParallel AdaptiveBatch ShardGate ShardTuner ShardBuffers FineGrainScheduler WorkFence DimensionQueue PostExecuteQueue PerfStats PipelineSample'.split()
 more=[]
 if len(sys.argv)==1:
  names.append('EntityBatchPolicy')
  more.append(test/'Adaptive124.java')
 sources=[d/(n+'.java') for n in names]+list(w.glob('*.java'))+more+[test/'EntityRun124.java']
 subprocess.run(['java','-m','jdk.compiler/com.sun.tools.javac.Main','-d',t,*map(str,sources)],check=True)
 def run(name,*opts):
  subprocess.run(['java','-ea','-XX:ActiveProcessorCount=4',*opts,'-cp',t,pkg+'.'+name],check=True,timeout=60)
 if more:
  run('Adaptive124')
  run('Adaptive124','-Ddimensionalripper.disableAdaptiveEntities=true')
 export=os.environ.get('DR_TEST_CLASSES')
 if export:
  import shutil
  shutil.copytree(w,export)
 else:
  for _ in range(3):run('EntityRun124')
