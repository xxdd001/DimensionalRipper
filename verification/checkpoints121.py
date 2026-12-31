"""Compile the production checkpoints and FULL mailbox handoff against isolated endpoints."""
from pathlib import Path
import tempfile,subprocess
root=Path(__file__).resolve().parents[1]
d=root/'src/main/java/dev/modzuozhi/core/dimthread'
s=(d/'LevelTickLoop.java').read_text()
methods=s[s.index('    final ProgressLane progress='):s.index('    private int extraTickets;')]
full=(d/'FullChunkConversion.java').read_text()
handoff=full[full.index('        final LevelChunk levelchunk = built;'):full.index('    private static void finish(')]
with tempfile.TemporaryDirectory() as tmp:
 w=Path(tmp)
 java=w/'CheckpointIntegration.java'
 java.write_text('''package dev.modzuozhi.core.dimthread;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;
class DimThreadCore extends CheckpointIntegration.DimThreadCore{}
class CheckpointIntegration{
    boolean running=true,paused,didWork,packetBacklog;
    int rounds;
    final SendWindow sendWindow=new SendWindow();
    static final class ChunkMaintenance{static boolean ENABLED=true;}
    static class ServerChunkCache{
        Object chunkMap=new Object();
        int calls;
        public boolean pollTask(){calls++;return false;}
    }
    static class World implements IPlayerPacketQueue{
        PlayerPacketQueue q=new PlayerPacketQueue();
        ServerChunkCache cache=new ServerChunkCache();
        public PlayerPacketQueue modzuozhi$playerPacketQueue(){return q;}
        ServerChunkCache getChunkSource(){return cache;}
        Object getServer(){return this;}
        Object dimension(){return this;}
    }
    World level=new World();
    PerfStats.Stages stages=new PerfStats.Stages(new PerfStats());
    static class DimThreadCore{
        static final DimThreadCore MANAGER=new DimThreadCore(),LOGGER=MANAGER;
        static CheckpointIntegration owner;
        CheckpointIntegration scheduledOwner(Object level){return owner;}
        boolean isActive(Object s){return true;}
        void warn(String msg,Throwable t){throw new AssertionError(t);}
    }
    static class FaultGuard{static boolean allows(Object o){return true;}}
    static class DistanceManagerLock{static boolean locked; static boolean held(){return locked;}}
    static class PerfStats{
        static Stages owner(){return DimThreadCore.owner.stages;}
        static class Stages{
            Stages(PerfStats p){}
            LongAdder packets=new LongAdder(),packetNs=new LongAdder(),packetCuts=new LongAdder(),backlogs=new LongAdder(),
            checkpoints=new LongAdder(),earlyFull=new LongAdder(),earlyPumps=new LongAdder(),earlySends=new LongAdder(),
            progressNs=new LongAdder(),maintenanceNs=new LongAdder(),maintenanceCpuNs=new LongAdder(),cpuSamples=new LongAdder(),
            fullQueueCount=new LongAdder(),fullQueueNs=new LongAdder();
            AtomicLong fullPeak=new AtomicLong();
        }
    }
    void sendMaintenance(long until){assert !PlayerPacketQueue.isExecuting();rounds++;progress.beginSend();}
''' +methods+'''
    static class LevelChunk{}
    static class LevelTickLoop extends CheckpointIntegration{void wake(){}}
    static class FullChunkConversion{
        static final LongAdder FAILED=new LongAdder(),REGISTERED=new LongAdder(),REGISTER_NANOS=new LongAdder();
        static class DimThreadCore{
            static final DimThreadCore MANAGER=new DimThreadCore();
            LevelTickLoop terrainLoop(LevelTickLoop level){return level;}
        }
        static class ChunkTaskPriorityQueueSorter{
            static Runnable message(Runnable r,long key,IntSupplier priority){return r;}
        }
        static class Context{
            Runnable task;
            Context mainThreadMailBox(){return this;}
            void tell(Runnable task){this.task=task;}
            int getTicketLevel(){return 0;}
            long toLong(){return 1;}
        }
        static void finish(LevelTickLoop l,Context holder,LevelChunk built){assert !PlayerPacketQueue.isExecuting();}
        static void register(LevelTickLoop level,Context ctx,CompletableFuture<LevelChunk> result){
            Context pos=ctx,holder=ctx;
            LevelChunk built=new LevelChunk();
''' +handoff+'''
    }
    static void attempt(CheckpointIntegration x){x.terrainCheckpoint(true);}
    public static void main(String[] args)throws Exception{
        var x=new LevelTickLoop();DimThreadCore.owner=x;
        var ctx=new FullChunkConversion.Context();
        var result=new CompletableFuture<LevelChunk>();
        FullChunkConversion.register(x,ctx,result);
        x.paused=true;attempt(x);x.paused=false;
        x.running=false;attempt(x);x.running=true;
        DistanceManagerLock.locked=true;attempt(x);DistanceManagerLock.locked=false;
        DimThreadCore.owner=null;attempt(x);DimThreadCore.owner=x;
        assert !result.isDone() && x.level.cache.calls==0;
        x.level.q.offer(()->{attempt(x);assert !result.isDone();});
        for(int i=1;i<128;i++)x.level.q.offer(()->{});
        ((CheckpointIntegration)x).packets();
        if(!ProgressLane.ENABLED){assert !result.isDone() && x.level.cache.calls==0;}
        else if(ProgressLane.PRIORITY){
            for(int i=0;i<12 && !result.isDone();i++){Thread.sleep(6);attempt(x);}
            assert result.isDone();
        }else {
            for(int i=0;i<12 && x.level.cache.calls==0;i++){Thread.sleep(6);attempt(x);}
            assert !result.isDone() && x.level.cache.calls>0;
        }
        ctx.task.run();
        assert result.isDone() && FullChunkConversion.REGISTERED.sum()==1 && x.level.q.isEmpty();
        var y=new LevelTickLoop();DimThreadCore.owner=y;y.progress.markSend();
        ((CheckpointIntegration)y).terrainCheckpoint(false);assert y.rounds==0;
        for(int i=0;i<12 && y.rounds==0;i++){Thread.sleep(6);attempt(y);}
        assert y.rounds==(ProgressLane.ENABLED?1:0);
        System.out.println("PASS checkpoint integration guards, registration and send enabled="+ProgressLane.ENABLED+" priority="+ProgressLane.PRIORITY);
    }
}''')
 sources=[str(d/(name+'.java')) for name in 'ProgressLane ChunkPump SendWindow PlayerPacketQueue IPlayerPacketQueue MoveGrid MaintenanceCpu'.split()]
 subprocess.run(['java','-m','jdk.compiler/com.sun.tools.javac.Main','-d',tmp,str(java),*sources],check=True)
 for flag in ['disableProgressLane','experimentalFullPriority','baseline']:
  subprocess.run(['java','-ea','-Ddimensionalripper.'+flag+'=true','-cp',tmp,'dev.modzuozhi.core.dimthread.CheckpointIntegration'],check=True,timeout=10)
