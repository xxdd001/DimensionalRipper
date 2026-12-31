"""Exercise the actual scheduler delay and send loop with fake connections and a contended gate."""
from pathlib import Path
import tempfile,subprocess
d=Path(__file__).resolve().parents[1]/'src/main/java/dev/modzuozhi/core/dimthread'
s=(d/'LevelTickLoop.java').read_text()
send=s[s.index('    private void sendMaintenance('):s.index('    private void internalTick()')]
delay=s[s.index('    long maintenanceDelay('):s.index('    private long epoch;')]
pump=s[s.index('    private void processSlice('):s.index('    private void processPendingTasks(')]
with tempfile.TemporaryDirectory() as tmp:
 w=Path(tmp)
 accessor=w/'PlayerChunkSenderAccessor.java'
 accessor.write_text('''package dev.modzuozhi.mixin;
public interface PlayerChunkSenderAccessor {java.util.Set<Long> modzuozhi$pendingChunks();}''')
 java=w/'IdleIntegration.java'
 java.write_text('''package dev.modzuozhi.core.dimthread;
import java.util.*;
import java.util.concurrent.atomic.LongAdder;
class IdleIntegration{
    boolean running=true,paused,didWork,overBudget;
    final Object level=new Object();
    boolean packetBacklog,queued;
    static boolean DECOUPLE_TERRAIN=true;
    long deadline=Long.MAX_VALUE;
    int polls,packets,ticks;
    void processPendingTasks(){}
    void terrainCheckpoint(boolean send){}
    void internalTick(){ticks++;}
    void packets(){packets++;}
    void drainChunkTasks(long until){polls++;packets();}
    ChunkPump.Queue chunkQueue(){return new ChunkPump.Queue(){
        public boolean modzuozhi$queued(){return queued;}
        public boolean modzuozhi$runHead(){throw new AssertionError();}
    };}
    static class ChunkDriver{static boolean enabled(Object world){return true;}}
    static class TerrainScheduler extends ChunkDriver{
        static boolean busy;
        static boolean hasOutstanding(Object world){return busy;}
    }
    static class DimThreadCore{
        static DimThreadCore MANAGER=new DimThreadCore();
        boolean waiting;
        boolean isMainThreadChunkWait(){return waiting;}
    }
    final TerrainPacing pacing=new TerrainPacing();
    final ProgressLane progress=new ProgressLane();
    final SendWindow sendWindow=new SendWindow();
    static class PerfStats{
        LongAdder omittedPumps=new LongAdder(),sendScans=new LongAdder(),sendMaintCalls=new LongAdder(),sendMaintNs=new LongAdder(),idle=new LongAdder();
        static PerfStats current(){return null;}
    }
    PerfStats stages=new PerfStats();
    static class ChunkMaintenance{static void recordSend(long n){}}
    class Player{Object serverLevel(){return level;}}
    class Sender{int calls;void sendNextChunks(Player p){calls++;}}
    class Visible extends Sender implements dev.modzuozhi.mixin.PlayerChunkSenderAccessor {
        Set<Long> pending=new HashSet<>();
        public Set<Long> modzuozhi$pendingChunks(){return pending;}
    }
    class ServerGamePacketListenerImpl{
        Player player=new Player();Sender chunkSender=new Visible();
        int depth;
        void suspendFlushing(){depth++;}
        void resumeFlushing(){depth--;}
    }
    class Connection{
        ServerGamePacketListenerImpl handler=new ServerGamePacketListenerImpl();
        boolean isConnected(){return true;}
        Object getPacketListener(){return handler;}
    }
    class Gate{boolean busy;boolean tryLock(){return !busy;}void unlock(){assert !busy;}}
    class ServerManager{class ConnectionRoute{Object level=IdleIntegration.this.level;Gate gate=new Gate();}}
    record Binding(Connection connection,ServerManager.ConnectionRoute route){}
    Binding[] view={new Binding(new Connection(),new ServerManager().new ConnectionRoute())};
    Binding[] snapshot(){return view;}
''' +delay+send+pump+'''
    void run(){
        for(int i=0;i<20;i++)maintenanceDelay(false,true,false);
        assert maintenanceDelay(false,true,false)==(TerrainPacing.ENABLED?16000000:2000000);
        long now=System.nanoTime();
        pacing.polled(now);
        assert canOmitEmptyPump(now)==TerrainPacing.COALESCE;
        processSlice(false);
        assert packets==1 && ticks==0 && polls==(TerrainPacing.COALESCE?0:1);
        processSlice(true);
        assert packets==2 && ticks==1;
        queued=true;assert !canOmitEmptyPump(now);queued=false;
        TerrainScheduler.busy=true;assert !canOmitEmptyPump(now);TerrainScheduler.busy=false;
        overBudget=true;assert !canOmitEmptyPump(now);overBudget=false;
        DimThreadCore.MANAGER.waiting=true;assert !canOmitEmptyPump(now);DimThreadCore.MANAGER.waiting=false;
        progress.markSend();assert !canOmitEmptyPump(now);progress.beginSend();
        var r=progress.wrap(()->{});assert !canOmitEmptyPump(now);r.cancel();
        assert !canOmitEmptyPump(now+50_000_000);
        assert maintenanceDelay(true,true,false)==0;
        System.out.println("PASS production processSlice, tick/packets, mailbox, generation, pressure, main wait, send, FULL, coalescing="+TerrainPacing.COALESCE);
        var h=view[0].connection.handler;
        Visible v=(Visible)h.chunkSender;
        sendMaintenance(Long.MAX_VALUE);
        assert v.calls==0 && !pacing.retry();
        v.pending.add(1L);progress.markSend();
        view[0].route.gate.busy=true;
        sendMaintenance(Long.MAX_VALUE);
        assert pacing.retry() && v.calls==0;
        view[0].route.gate.busy=false;
        sendMaintenance(0);
        assert progress.sendPending() && sendWindow.hasNext();
        sendMaintenance(Long.MAX_VALUE);
        assert v.calls==1 && h.depth==0 && pacing.retry();
        v.pending.clear();
        sendMaintenance(Long.MAX_VALUE);
        assert !pacing.retry() && !progress.sendPending() && v.calls==1;
        System.out.println("PASS production idle delay and send loop, gate contention, partial round and retry, backoff="+TerrainPacing.ENABLED);
    }
    public static void main(String[] args){new IdleIntegration().run();}
}''')
 sources=[str(d/(name+'.java')) for name in 'ProgressLane SendWindow TerrainPacing ChunkPump'.split()]
 subprocess.run(['java','-m','jdk.compiler/com.sun.tools.javac.Main','-d',tmp,str(java),str(accessor),*sources],check=True)
 for disabled in ['disableIdleBackoff=false','disableIdleBackoff=true','disableIdleCoalescing=true']:
  subprocess.run(['java','-ea','-Ddimensionalripper.'+disabled,'-cp',tmp,'dev.modzuozhi.core.dimthread.IdleIntegration'],check=True,timeout=10)
