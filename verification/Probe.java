package dev.modzuozhi.core.dimthread;
import net.minecraft.server.level.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.lang.reflect.*;
import java.util.*;

public class Probe {
    static Object field(Object o,String name)throws Exception {
        var f=(o instanceof Class<?> c?c:o.getClass()).getDeclaredField(name);
        f.setAccessible(true);return f.get(o);
    }
    static final class MapOwner extends ChunkMap implements TerrainScheduler.LevelOwner {
        final ServerLevel level=new ServerLevel();
        public ServerLevel modzuozhi$terrainSchedulerLevel(){return level;}
    }
    public static void main(String[] args)throws Exception {
        boolean legacy=Boolean.parseBoolean(args[0]);
        var level=new ServerLevel();var dm=new DistanceManager();
        var calls=new AtomicInteger();level.cache.step=calls::incrementAndGet;
        ChunkDriver.register(level,dm);
        var state=((Map<?,?>)field(ChunkDriver.class,"BY_LEVEL")).get(level);
        var run=Arrays.stream(ChunkDriver.class.getDeclaredMethods()).filter(m->m.getName().equals("run")).findFirst().orElseThrow();
        run.setAccessible(true);
        synchronized(state){
            ChunkDriver.activate(level);
            long old=legacy?0:(Long)field(state,"epoch");
            ChunkDriver.pause(level); ChunkDriver.resume(level);
            // Simulate a cancelled timer that was waiting to enter the state monitor.
            if(legacy)run.invoke(null,state);else run.invoke(null,state,old);
            assert calls.get()==(legacy?1:0);
            ChunkDriver.pause(level);
        }
        ChunkDriver.unregister(level);
        var owner=new MapOwner();
        var f=new CompletableFuture<Void>();
        var task=new ChunkGenerationTask(){public CompletableFuture<?> runUntilWait(){return f;}};
        TerrainScheduler.submit(owner,task);
        var waiting=(AtomicInteger)field(TerrainScheduler.class,"WAITING");
        long end=System.nanoTime()+3_000_000_000L;
        while(f.getNumberOfDependents()==0 && System.nanoTime()<end)Thread.sleep(1);
        assert waiting.get()==1;
        TerrainScheduler.clear(); f.complete(null);
        assert waiting.get()==(legacy?-1:0);
        System.out.println((legacy?"REPRO":"PASS")+" stale timer calls="+calls.get()+" late completion waiting="+waiting.get());
    }
}
