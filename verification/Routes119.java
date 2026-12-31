package dev.modzuozhi.core.dimthread;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
public class Routes119 {
    static void pump(){
        var q=new ArrayDeque<Integer>();
        for(int i=0;i<10000;i++)q.add(i);
        var expected=new AtomicInteger();
        ChunkPump.Queue port=()->{
            if(q.isEmpty())return false;
            int next=q.removeFirst(); assert next==expected.getAndIncrement(); return true;
        };
        var pump=new ChunkPump();
        pump.begin();
        while(pump.step(port,port::modzuozhi$runHead)){}
        assert expected.get()==10000 && pump.empty==1 && pump.full==1251 && pump.direct==8750;
        pump.begin();
        assert pump.step(port,()->true);
        assert pump.step(port,()->true);
        assert pump.misses==1;
        pump.begin();
        assert !pump.step(null,()->false);
        System.out.println("PASS owner pump 10000 FIFO entries, 1251 full checks, 8750 direct, empty recheck, fallback");
    }
    static class Avatar implements MoveGrid.Node {
        double x,z;
        Object conn=new Object();
        Set<Object> links=new HashSet<>();
        public Object modzuozhi$player(){return this;}
        public Object modzuozhi$connection(){return conn;}
        public double modzuozhi$x(){return x;}
        public double modzuozhi$z(){return z;}
        public int modzuozhi$radius(){return 528;}
        public Set<?> modzuozhi$observers(){return links;}
    }
    static void grid(){
        List<Avatar> all=new ArrayList<>();
        Random rng=new Random(11);
        for(int i=0;i<512;i++){
            Avatar p=new Avatar();p.x=rng.nextInt(24000)-12000;p.z=rng.nextInt(24000)-12000;
            all.add(p);
        }
        all.get(511).links.add(all.get(0).conn);
        var grid=MoveGrid.acquire(all,all);
        int checked=0;
        for(int i=0;i<all.size();i++){
            Avatar p=all.get(i);
            var bits=grid.select(p,p.conn,p.x,p.z);
            assert bits!=null && bits.get(i) && (i!=0 || bits.get(511));
            checked+=bits.cardinality();
            for(int j=0;j<all.size();j++){
                Avatar other=all.get(j);
                if(Math.hypot(other.x-p.x,other.z-p.z)<=528)assert bits.get(j);
            }
        }
        var first=all.get(0);var last=all.get(511);
        assert grid.select(first,new Object(),0,0)==null;
        MoveGrid.changed(last);last.x=first.x;last.z=first.z;
        assert grid.select(first,first.conn,first.x,first.z).get(511);
        assert MoveGrid.crossed(-0.01,0,0,0);
        MoveGrid.clear();
        for(var p:all){p.x=0;p.z=0;}
        assert MoveGrid.acquire(all,all).select(first,first.conn,0,0)==null;
        MoveGrid.clear();
        System.out.println("PASS spread grid candidates "+checked+"/262144, prior link, reconnect, cell edge, dense fallback");
    }
    static void track(){
        var rng=new Random(1211);
        int skipped=0;
        for(int i=0;i<500000;i++){
            int range=rng.nextInt(1024);
            double x=rng.nextDouble(-2000,2000),z=rng.nextDouble(-2000,2000);
            boolean skip=TrackingBounds.outside(x,z,0,0,range);
            assert skip==(Math.hypot(x,z)>range);
            if(skip)skipped++;
        }
        assert !TrackingBounds.outside(-3,-4,0,0,5);
        assert !TrackingBounds.outside(Double.NaN,-4,0,0,5);
        System.out.println("PASS 500000 distance tests, far="+skipped+", exact boundary and NaN");
    }
    static final class Slots implements HolderMachine.Slots {
        int active;
        public void modzuozhi$enter(int slot,Object map,Executor ex){assert active+1==slot;active++;}
        public void modzuozhi$exit(int slot){assert active==slot;active--;}
    }
    static void holder(){
        Slots slots=new Slots();
        for(int repeat=0;repeat<10000;repeat++)for(int from=0;from<=3;from++)for(int to=0;to<=3;to++){
            slots.active=from;HolderMachine.transition(from,to,slots,null,null);assert slots.active==to;
        }
        for(int request=0;request<12;request++)for(int cap=-1;cap<12;cap++)for(int running=-1;running<12;running++)
            assert HolderMachine.needsTask(request,cap,running)==(request>running && cap>=request);
        System.out.println("PASS 160000 holder transitions, 2028 ceiling and reuse combinations");
    }
    record Frame(int seq,CompletableFuture<Void> ready,List<Integer> sent,List<Integer> lost) implements WireOrder.Item{
        public void write(){sent.add(seq);}
        public void discard(Throwable reason){lost.add(seq);}
    }
    static void send(){
        ArrayDeque<Runnable> events=new ArrayDeque<>();
        var sent=new ArrayList<Integer>();var lost=new ArrayList<Integer>();
        var queue=new WireOrder(events::add);
        var pending=new ArrayList<CompletableFuture<Void>>();
        for(int i=0;i<1500;i++){
            var future=new CompletableFuture<Void>();pending.add(future);
            queue.add(new Frame(i,i%3==1?null:future,sent,lost));
        }
        for(int i=1499;i>=0;i--)pending.get(i).complete(null);
        assert sent.isEmpty();
        while(!events.isEmpty())events.remove().run();
        for(int i=0;i<1500;i++)assert sent.get(i)==i;
        assert lost.isEmpty() && queue.idle();
        var fail=new CompletableFuture<Void>();
        queue.add(new Frame(1500,fail,sent,lost));
        queue.add(new Frame(1501,null,sent,lost));
        fail.completeExceptionally(new IllegalStateException());
        events.remove().run();
        assert lost.equals(List.of(1500,1501));
        queue=new WireOrder(events::add);
        var late=new CompletableFuture<Void>();
        queue.add(new Frame(1502,late,sent,lost));
        queue.close(new IllegalStateException());
        late.complete(null);events.remove().run();
        assert lost.size()==3 && sent.size()==1500;
        queue=new WireOrder(events::add);
        var hold=new CompletableFuture<Void>();
        queue.add(new Frame(1503,hold,sent,lost));
        for(int i=0;i<4096;i++)queue.add(new Frame(1504+i,null,sent,lost));
        assert sent.size()==1500 && queue.size()==4097;
        hold.complete(null);events.remove().run();
        assert sent.size()==5597 && queue.idle();
        System.out.println("PASS 4097 queued frames without blocking the event loop");
        System.out.println("PASS 1500 reverse completions with flushes, failed head, close and late completion");
    }
    static void encode() throws Exception{
        var latch=new CountDownLatch(1);
        var tasks=new ArrayList<CompletableFuture<Void>>();
        for(int i=0;i<PacketWork.THREADS*3;i++){
            var next=PacketWork.tryEncode(()->()->{try{latch.await();}catch(Exception e){throw new RuntimeException(e);}});
            assert next!=null;tasks.add(next);
        }
        assert PacketWork.tryEncode(()->{throw new AssertionError();})==null;
        latch.countDown();
        CompletableFuture.allOf(tasks.toArray(CompletableFuture[]::new)).get(5,TimeUnit.SECONDS);
        assert PacketWork.tryEncode(()->null)==null;
        var failure=PacketWork.tryEncode(()->()->{throw new IllegalStateException();});
        try{failure.join();throw new AssertionError();}catch(CompletionException expected){}
        System.out.println("PASS packet reservation, rejected capture, saturation and worker failure");
    }
    public static void main(String[] args)throws Exception{pump();track();grid();holder();send();encode();}
}
