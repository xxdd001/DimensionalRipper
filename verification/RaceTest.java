package dev.modzuozhi.core.dimthread;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import net.minecraft.server.level.*;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import dev.modzuozhi.core.collection.*;

public class RaceTest {
    static void waitFor(java.util.function.BooleanSupplier test)throws Exception{
        long limit=System.nanoTime()+5_000_000_000L;
        while(!test.getAsBoolean()){if(System.nanoTime()>limit)throw new AssertionError("timeout");Thread.sleep(1);}
    }
    static void await(CountDownLatch gate){
        try{if(!gate.await(5,TimeUnit.SECONDS))throw new AssertionError("latch timeout");}
        catch(InterruptedException e){throw new AssertionError(e);}
    }
    static void collection()throws Exception{
        var q=new UnloadSet();
        q.add(-1L);var it=q.iterator();assert it.nextLong()==-1L;
        q.remove(-1L);q.add(-1L);it.remove();assert q.contains(-1L);
        var dirty=new DirtySections();
        var work=new ArrayList<CompletableFuture<Void>>();
        var start=new CountDownLatch(1);
        for(int k=0;k<4;k++){
            int offset=k*25000;
            work.add(CompletableFuture.runAsync(()->{
                await(start);
                for(int j=offset;j<offset+25000;j++){
                    q.add(j);q.remove(j);q.add(j);dirty.add((long)j);
                }
            }));
        }
        start.countDown();
        var all=CompletableFuture.allOf(work.toArray(CompletableFuture[]::new));
        var seen=new HashSet<Long>();
        do{
            var cur=q.iterator();while(cur.hasNext()){cur.nextLong();cur.remove();}
            while(!dirty.isEmpty()){long k=dirty.firstLong();assert seen.add(k);assert dirty.remove(k);}
        }while(!all.isDone()||!dirty.isEmpty()||!q.isEmpty());
        all.join();assert seen.size()==100000;
        System.out.println("PASS collection churn 100000, registration identity and dirty FIFO");
    }
    static void writes(){
        var w=new UnloadWrites();var owner=new ArrayDeque<Runnable>();
        var seq=new ArrayList<Integer>();var first=new CompletableFuture<Void>();
        w.enqueue(7,owner::add,f->first.thenRun(()->{seq.add(1);f.complete(null);}));
        owner.remove().run();
        var read=w.after(7,owner::add,()->{seq.add(3);return CompletableFuture.completedFuture(3);});
        w.enqueue(7,owner::add,f->{seq.add(2);f.complete(null);});
        assert !read.isDone();
        first.complete(null);
        w.drain(check->{while(!check.getAsBoolean())owner.remove().run();});
        while(!owner.isEmpty())owner.remove().run();
        assert read.join()==3 && seq.equals(List.of(1,2,3)):seq;
        w.enqueue(8,Runnable::run,f->{throw new IllegalStateException();});
        assert w.after(8,Runnable::run,()->{throw new AssertionError();}).isCompletedExceptionally();
        try{w.drain(check->{});throw new AssertionError();}catch(CompletionException expected){}
        System.out.println("PASS save ordering, reload gate, failure propagation, flush");
    }
    static void driver()throws Exception{
        var level=new ServerLevel();var dm=new DistanceManager();
        var in=new CountDownLatch(1);var release=new CountDownLatch(1);
        level.cache.step=()->{in.countDown();await(release);};
        ChunkDriver.register(level,dm);ChunkDriver.activate(level);await(in);
        ChunkDriver.pause(level);assert ChunkDriver.busy(level);release.countDown();
        waitFor(()->!ChunkDriver.busy(level));
        ChunkDriver.resume(level);
        var ticket=new ChunkDriver.TicketExecutor(dm,r->{throw new AssertionError();});
        var gate=new CountDownLatch(1);var done=new CountDownLatch(1);
        var job=CompletableFuture.runAsync(()->ticket.execute(()->{gate.countDown();await(done);}));
        await(gate);ChunkDriver.deactivate(level);assert ChunkDriver.busy(level);
        var idle=new AtomicInteger();ChunkDriver.whenIdle(level,idle::incrementAndGet);
        assert idle.get()==0;done.countDown();job.join();waitFor(()->idle.get()==1);
        ChunkDriver.unregister(level);
        System.out.println("PASS driver pause and in-flight ticket retirement");
    }
    static void scheduler()throws Exception{
        var owner=new Probe.MapOwner();var status=new Object();
        var outer=TerrainScheduler.beginReschedule(owner,status,1);
        var inner=TerrainScheduler.beginReschedule(owner,status,2);
        assert TerrainScheduler.matching(owner,status,1)==null;
        inner.restore();assert TerrainScheduler.matching(owner,status,1)==outer;
        var count=new AtomicInteger();var gate=new CompletableFuture<Void>();
        var task=new ChunkGenerationTask(){public CompletableFuture<?> runUntilWait(){return count.incrementAndGet()==1?gate:null;}};
        outer.capture(task);outer.restore();outer.publish();
        waitFor(()->gate.getNumberOfDependents()==1);
        for(int i=0;i<10000;i++)TerrainScheduler.submit(owner,task);
        gate.complete(null);waitFor(()->count.get()==2);
        TerrainScheduler.retire(owner.level);
        TerrainScheduler.submit(owner,task);
        assert ((AtomicInteger)Probe.field(TerrainScheduler.class,"QUEUED")).get()==0;
        assert count.get()==2;
        System.out.println("PASS scoped capture, 10000 duplicate offers, single resume, retirement");
    }
    static void terrain()throws Exception{
        var l=new ServerLevel();var gate=new CompletableFuture<ChunkAccess>();
        var in=new CountDownLatch(2);var near=new AtomicInteger();
        var a=TerrainCompute.run(l,new ChunkPos(0,0),"surface",1,()->{in.countDown();return gate;});
        var b=TerrainCompute.run(l,new ChunkPos(1,1),"carvers",1,()->{near.incrementAndGet();return CompletableFuture.completedFuture(null);});
        var c=TerrainCompute.run(l,new ChunkPos(4,4),"surface",1,()->{in.countDown();return gate;});
        await(in);assert near.get()==0;TerrainCompute.reset();gate.complete(null);
        CompletableFuture.allOf(a,b,c).get(5,TimeUnit.SECONDS);
        assert near.get()==1 && ((AtomicInteger)Probe.field(TerrainCompute.class,"ACTIVE")).get()==0;
        System.out.println("PASS independent terrain overlap, adjacent exclusion and reset");
    }
    public static void main(String[] args)throws Exception{collection();writes();driver();scheduler();terrain();}
}
