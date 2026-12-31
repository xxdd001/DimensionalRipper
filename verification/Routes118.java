package dev.modzuozhi.core.dimthread;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import net.minecraft.server.level.*;

public class Routes118 {
    static void storage(){
        var original=new ArrayDeque<Runnable>();var dedicated=new ArrayDeque<Runnable>();
        var io=new TerrainIO(original::add,()->true,dedicated::add);
        List<Integer> order=new ArrayList<>();
        io.execute(()->order.add(0));assert dedicated.isEmpty();original.remove().run();
        io.bind();
        for(int j=1;j<=10000;j++){int k=j;io.execute(()->order.add(k));}
        while(!dedicated.isEmpty())dedicated.remove().run();
        for(int j=0;j<=10000;j++)assert order.get(j)==j;
        var spill=new TerrainIO(original::add,()->true,r->{throw new RejectedExecutionException();});
        spill.bind();spill.execute(()->order.add(10001));assert original.size()==1;original.remove().run();
        var off=new TerrainIO(original::add,()->false,dedicated::add);
        off.bind();off.execute(()->order.add(10002));original.remove().run();
        assert order.size()==10003;
        System.out.println("PASS IO 10000 mailbox turns, bind, reject, disable");
    }
    static void maintenance(){
        var lock=DistanceManagerLock.create();
        assert lock.tryMaintenance() && DistanceManagerLock.held();
        assert !CompletableFuture.supplyAsync(lock::tryMaintenance).join();
        lock.unlock();assert !DistanceManagerLock.held();
        var u=new UnloadBudget();int count=0;
        for(long ns=0;ns<1_000_000_000L;ns+=2_000_000L)if(u.allow(false,ns))count++;
        assert count==39:count;
        assert u.allow(true,1_000_000_000L);
        assert u.allow(true,1_000_000_001L);
        assert !u.allow(false,1_000_000_002L);
        long t=MaintenanceCpu.time();assert t<0 || MaintenanceCpu.time()>=t;
        System.out.println("PASS idle checks 500 -> "+count+" in simulated 1s, immediate demand");
    }
    static long key(int x,int z){return ((long)z<<32)|(x&0xffffffffL);}
    static void send(){
        Random r=new Random(42);
        for(int j=0;j<50;j++){
            long[] xs=new long[1500];long center=key(-500,250);
            for(int i=0;i<xs.length;i++)xs[i]=key(r.nextInt(129)-564,r.nextInt(129)+186);
            long[] expect=Arrays.stream(xs).boxed().sorted(Comparator.comparingLong(k->{
                long x=k.intValue()+500,z=(k>>32)-250;return x*x+z*z;
            })).mapToLong(k->k).toArray();
            var plan=new SendPlan();var worker=new ArrayDeque<Runnable>();
            plan.prepare(center,1500,()->xs,worker::add);
            assert plan.ready(center,1500,12)==null;
            worker.remove().run();
            assert Arrays.equals(plan.ready(center,1500,12),expect);
            plan.consumed(12);
            assert plan.ready(center,1488,8)[plan.cursor()]==expect[12];
            plan.changed();assert plan.ready(center,1488,8)==null;
            plan.prepare(center,1500,()->xs,Runnable::run);
            assert plan.ready(center+1,1500,12)==null;
        }
        var plan=new SendPlan();plan.prepare(1,128,()->new long[128],x->{throw new RejectedExecutionException();});
        var replacement=new SendPlan();
        replacement.prepare(1,128,()->new long[128],Runnable::run);assert replacement.ready(1,128,10)!=null;
        System.out.println("PASS 75000 send positions, ties, cancellation, transfer, rejected plan");
    }
    static class Task extends ChunkGenerationTask implements LayerMachine.Port {
        volatile boolean cancel;
        int layer, releases;
        CompletableFuture<Void> barrier;
        public boolean modzuozhi$cancelled(){return cancel;}
        boolean disk=true;
        final List<Integer> route=new ArrayList<>();
        public int modzuozhi$targetIndex(){return 11;}
        public boolean modzuozhi$canLoad(){return disk;}
        public void modzuozhi$dispatch(int index,boolean generate){
            route.add(index);
            assert generate==(!disk && layer>0);
            layer++;
        }
        public CompletableFuture<?> modzuozhi$awaitLayer(){
            if(layer!=2 || barrier==null)return null;
            if(!barrier.isDone())return barrier;
            if(barrier.isCompletedExceptionally())cancel=true;
            return null;
        }
        public void modzuozhi$release(){assert releases++==0;}
        public CompletableFuture<?> runUntilWait(){throw new AssertionError("old path");}
    }
    static void machine()throws Exception{
        var t=new Task();var m=new LayerMachine();
        int yields=0;
        while(m.advance(t,true)!=null)yields++;
        assert yields==3 && t.releases==1 && t.layer==12;
        assert m.advance(t,true)==null && t.releases==1;
        var missing=new Task();missing.disk=false;
        var cold=new LayerMachine();
        while(cold.advance(missing,true)!=null){}
        assert missing.route.equals(List.of(0,0,1,2,3,4,5,6,7,8,9,10,11));
        assert cold.generating() && missing.releases==1;
        assert t.route.equals(List.of(0,1,2,3,4,5,6,7,8,9,10,11));
        var map=new Probe.MapOwner();
        for(int i=0;i<3;i++){
            var task=new Task();task.barrier=new CompletableFuture<>();
            TerrainScheduler.submit(map,task);
            RaceTest.waitFor(()->task.barrier.getNumberOfDependents()==1);
            assert task.layer==2 && task.releases==0;
            if(i==1)task.cancel=true;
            if(i==2)task.barrier.cancel(false);else task.barrier.complete(null);
            var finished=(LongAdder)Probe.field(TerrainScheduler.class,"FINISHED"); RaceTest.waitFor(()->finished.sum()>0);
            assert task.releases==1 && task.layer==(i==0?12:2);
            TerrainScheduler.reset();
        }
        TerrainScheduler.retire(map.level);
        System.out.println("PASS layer yields, actual scheduler integration, completion, cancellation and release");
    }
    static void lighting()throws Exception{
        var l=new LightLayers();var pool=Executors.newSingleThreadExecutor();
        var done=new AtomicInteger();
        try {
            var start=new CountDownLatch(2);
            int sum=l.update(pool,()->{start.countDown();RaceTest.await(start);return 320;},
                    ()->{start.countDown();RaceTest.await(start);return 440;},()->-1);
            assert sum==760;
            try{
                l.update(pool,()->{throw new IllegalStateException();},()->done.incrementAndGet(),()->-1);
                throw new AssertionError();
            }catch(IllegalStateException expected){assert done.get()==1;}
            try{
                l.update(pool,()->done.incrementAndGet(),()->{throw new IllegalStateException();},()->-1);
                throw new AssertionError();
            }catch(CompletionException expected){assert done.get()==2;}
            pool.shutdown();assert l.update(pool,()->0,()->0,()->99)==99;
            assert !l.eligible(0);
        }finally{pool.shutdownNow();}
        System.out.println("PASS two-layer overlap, error join both directions, busy fallback");
    }
    public static void main(String[] args)throws Exception{storage();maintenance();send();machine();lighting();}
}
