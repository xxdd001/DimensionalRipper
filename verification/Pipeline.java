package dev.modzuozhi.core.dimthread;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import net.minecraft.server.level.*;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;

public class Pipeline {
    static void shared(boolean fast,int outcome)throws Exception{
        var map=new Probe.MapOwner();
        int n=1025;
        var f=new CompletableFuture<Void>();
        var calls=new AtomicInteger();
        var resumed=new CountDownLatch(n);
        for(int i=0;i<n;i++){
            TerrainScheduler.submit(map,new ChunkGenerationTask(){
                int count;
                public CompletableFuture<?> runUntilWait(){
                    calls.incrementAndGet();
                    if(count++==0)return f;
                    resumed.countDown();
                    return null;
                }
            });
        }
        int want=fast?(n+31)/32:n;
        RaceTest.waitFor(()->f.getNumberOfDependents()==want && calls.get()==n);
        if(outcome==0)f.complete(null);
        if(outcome==1)f.completeExceptionally(new IllegalStateException());
        if(outcome==2)f.cancel(false);
        RaceTest.await(resumed);
        assert calls.get()==2*n;
        assert ((AtomicInteger)Probe.field(TerrainScheduler.class,"WAITING")).get()==0;
        TerrainScheduler.retire(map.level);
        System.out.println("PASS shared tasks="+n+" callbacks="+want+" outcome="+outcome);
    }
    static void send(boolean fast){
        var w=new SendWindow();
        Object view=new Object();
        for(int i=0;i<100;i++){
            w.begin(view,100);
            assert w.take(100)==(fast?i:0);
            w.finish(1,false);
            assert w.due(1_000_001)==(fast && i<99);
        }
        w.begin(new Object(),2);assert w.take(2)<2;
        w.finish(1,true);assert !w.due(1_000_001);
        w.begin(new Object(),0);assert !w.hasNext();
        System.out.println("PASS send window distinct under one slot="+(fast?100:1));
    }
    static void pulse(){
        var queue=new ArrayDeque<Runnable>();
        var count=new AtomicInteger();
        var pulse=new LightPulse(queue::add,count::incrementAndGet,()->true,queue::add,queue::add);
        var requests=new ArrayList<CompletableFuture<Void>>();
        for(int i=0;i<1000;i++){var f=new CompletableFuture<Void>();requests.add(f);pulse.watch(f);}
        assert queue.size()==1;
        while(!queue.isEmpty())queue.remove().run();
        assert count.get()==3;
        for(var f:requests)f.cancel(false);
        var done=new CompletableFuture<Void>();
        pulse.watch(done);done.complete(null);queue.remove().run();assert queue.isEmpty();
        pulse.watch(new CompletableFuture<>());queue.remove().run();pulse.close();queue.remove().run();
        assert count.get()==3;
        System.out.println("PASS light mailbox 1000 pending, three checks, cancel, completed and closed");
    }
    static void decode()throws Exception {
        var a=(ThreadPoolExecutor)Executors.newFixedThreadPool(1);
        var b=(ThreadPoolExecutor)Executors.newFixedThreadPool(2);
        var lane=new DecodeLane(a,b,2);
        var gate=new CountDownLatch(1);var other=new CountDownLatch(1);
        var count=new AtomicInteger();
        try {
            a.execute(()->RaceTest.await(gate));a.execute(()->{});
            var in=new CountDownLatch(1);
            lane.execute(()->{count.incrementAndGet();in.countDown();RaceTest.await(other);});
            RaceTest.await(in);
            lane.execute(count::incrementAndGet);
            var full=new CountDownLatch(1);
            b.execute(full::countDown);RaceTest.await(full);
            assert count.get()==1;
            other.countDown(); b.shutdown();assert b.awaitTermination(3,TimeUnit.SECONDS);
            lane.execute(count::incrementAndGet);
            gate.countDown();a.shutdown();assert a.awaitTermination(3,TimeUnit.SECONDS);
            assert count.get()==3;
            System.out.println("PASS decode relief, FULL reserve and rejection exactly once");
        }finally{gate.countDown();other.countDown();a.shutdownNow();b.shutdownNow();}
    }
    static void conflict(boolean fast)throws Exception{
        var level=new ServerLevel();var pos=new ChunkPos(-1,5);
        var stop=new CompletableFuture<ChunkAccess>();
        var active=new CountDownLatch(1);
        TerrainCompute.run(level,pos,"surface",1,()->{active.countDown();return stop;});
        RaceTest.await(active);
        var serial=new AtomicInteger();
        int total=3000;
        var jobs=new CompletableFuture<?>[total];
        long start=System.nanoTime();
        for(int k=0;k<total;k++){
            int expected=k;
            jobs[k]=TerrainCompute.run(level,pos,"surface",1,()->{
                if(serial.getAndIncrement()!=expected)throw new AssertionError("FIFO");
                return CompletableFuture.completedFuture(null);
            });
        }
        long ns=System.nanoTime()-start;
        assert serial.get()==0;
        var far=TerrainCompute.run(level,new ChunkPos(20,20),"carvers",1,()->CompletableFuture.completedFuture(null));
        far.get(3,TimeUnit.SECONDS);
        assert serial.get()==0;
        stop.complete(null);
        CompletableFuture.allOf(jobs).get(15,TimeUnit.SECONDS);
        assert serial.get()==total;
        System.out.printf(Locale.ROOT,"PASS dense admission fast=%s, %d blocked offers %.3f ms, FIFO and independent progress%n",fast,total,ns/1e6);
    }
    static void sample(){
        var window=PerfStats.beginSample(List.of("A","B"));
        var a=PipelineSample.get("A");var b=PipelineSample.get("B");
        Object first=new Object(), second=new Object();
        a.view(first,7);a.view(second,7);a.mark(first,7);b.view(first,7);
        a.finish(first,7,true);a.finish(second,7,false);
        a.observe(false,CompletableFuture.completedFuture(null));
        var late=new CompletableFuture<Void>();b.observe(true,late);
        PerfStats.finishSample(window);
        late.complete(null);
        assert a.report(1).contains("视野请求至发送返回 1 项");
        assert a.report(1).contains("撤销 1") && a.report(1).contains("光照步骤返回后等待 1 项");
        assert b.report(1).contains("FULL 步骤返回后等待 无完成样本");
        assert b.report(1).contains("区块发送返回 0");
        System.out.println("PASS per-dimension window, sender identity, cancellation and late completion");
    }
    public static void main(String[] args)throws Exception{
        boolean fast=Boolean.parseBoolean(args[0]);
        for(int i=0;i<3;i++)shared(fast,i);
        send(fast);
        if(fast){pulse();decode();sample();}
        conflict(fast);
    }
}
