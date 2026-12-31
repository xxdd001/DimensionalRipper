package dev.modzuozhi.core.dimthread;
import java.util.ArrayList;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
public class Routes121 {
    public static void main(String[] args)throws Exception{
        AtomicLong clock=new AtomicLong(100);
        ProgressLane lane=new ProgressLane(clock::get,1_250_000,true);
        assert !lane.pending() && lane.begin(clock.get())==0;
        assert lane.markSend() && !lane.markSend();
        for(int i=0;i<4;i++){
            long budget=lane.begin(clock.get());
            assert budget==(i==3?200_000:350_000);
            assert lane.begin(clock.get())==0;
            lane.end(clock.get()+budget);
            clock.addAndGet(5_000_000);
        }
        assert !lane.due(clock.get());
        clock.addAndGet(30_000_000);assert lane.due(clock.get());
        lane.beginSend();assert !lane.pending();
        System.out.println("PASS demand-only progress, nested rejection and 1.25 ms/50 ms replenishment");
        AtomicInteger runs=new AtomicInteger();
        var list=new ArrayList<ProgressLane.Registration>();
        for(int i=0;i<500;i++){
            var item=lane.wrap(runs::incrementAndGet);list.add(item);
            assert lane.published(item)==(i==0);
        }
        assert lane.runReady(Long.MAX_VALUE,()->false)==0;
        assert lane.runReady(Long.MAX_VALUE,()->true)==32;
        lane.close();
        list.forEach(Runnable::run);
        assert runs.get()==500 && lane.counters()[2]==244 && !lane.fullPending();
        System.out.println("PASS registration cap, pause, unload and mailbox fallback 500/500");
        ProgressLane race=new ProgressLane(System::nanoTime,1_250_000,true);
        var calls=new AtomicInteger();
        try(var pool=Executors.newFixedThreadPool(3)){
            for(int i=0;i<10000;i++){
                var item=race.wrap(calls::incrementAndGet);
                var future=pool.submit(item);
                race.published(item);
                race.runReady(Long.MAX_VALUE,()->true);
                future.get();
            }
        }
        assert !race.pending() && calls.get()==10000;
        var bad=race.wrap(calls::incrementAndGet);bad.cancel();bad.run();
        assert calls.get()==10000 && !race.pending();
        System.out.println("PASS 10000 registration races exactly once and failed enqueue cancellation");
        var packets=new PlayerPacketQueue();
        AtomicInteger seq=new AtomicInteger();
        for(int i=0;i<4096;i++){
            int expected=i;
            packets.offer(()->{
                assert PlayerPacketQueue.isExecuting();
                assert packets.drainBatch(1)==0;
                assert seq.getAndIncrement()==expected;
            });
        }
        int count=0;
        while(!packets.isEmpty()){
            assert packets.drainBatch(4096,()->true)==32;
            assert !PlayerPacketQueue.isExecuting();count++;
        }
        assert count==128 && seq.get()==4096;
        System.out.println("PASS 4096 FIFO packets, 128 cuts, no reentrant drain or leaked packet scope");
        for(int ms:new int[]{50,125,200,500}){
            clock.set(0);
            var timeline=new ProgressLane(clock::get,1_250_000,true);
            var finished=new AtomicLong(-1);
            var reg=timeline.wrap(()->finished.set(clock.get()));
            timeline.published(reg);
            var burst=new PlayerPacketQueue();
            for(int i=0;i<ms*10;i++)burst.offer(()->clock.addAndGet(100000));
            while(!burst.isEmpty()){
                burst.drainBatch(4096,()->clock.get()>=5000000 && timeline.due(clock.get()));
                if(timeline.begin(clock.get())>0){
                    timeline.runReady(clock.get()+350000,()->true);
                    timeline.end(clock.get());
                }
            }
            reg.run();
            assert finished.get()==6400000 && clock.get()==ms*1000000L;
        }
        System.out.println("PASS simulated 50/125/200/500ms packet bursts, first eligible checkpoint 6.4ms (not game latency)");
    }
}
