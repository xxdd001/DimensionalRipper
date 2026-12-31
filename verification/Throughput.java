package dev.modzuozhi.core.dimthread;
import java.util.concurrent.*;
import net.minecraft.server.level.*;
public class Throughput {
    static class World extends ChunkMap implements TerrainScheduler.LevelOwner {
        final ServerLevel world=new ServerLevel();
        public ServerLevel modzuozhi$terrainSchedulerLevel(){return world;}
    }
    static class Job extends ChunkGenerationTask {
        final CountDownLatch latch;
        int step;
        Job(CountDownLatch latch){this.latch=latch;}
        public CompletableFuture<?> runUntilWait(){
            if(step++==0)return CompletableFuture.completedFuture(null);
            latch.countDown();return null;
        }
    }
    public static void main(String[] args)throws Exception{
        var world=new World();
        long[] samples=new long[7];
        for(int round=-3;round<7;round++){
            var latch=new CountDownLatch(20000);
            long start=System.nanoTime();
            for(int j=0;j<20000;j++)TerrainScheduler.submit(world,new Job(latch));
            if(!latch.await(10,TimeUnit.SECONDS))throw new AssertionError();
            if(round>=0)samples[round]=System.nanoTime()-start;
        }
        java.util.Arrays.sort(samples);
        System.out.println("Synthetic scheduler 20000 jobs x2, min/median/max ms="+samples[0]/1000000.0+"/"+samples[3]/1000000.0+"/"+samples[6]/1000000.0);
    }
}
