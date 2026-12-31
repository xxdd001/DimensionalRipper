package dev.modzuozhi.core.dimthread;

import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/** One instance per world loop. Producers can signal, only the loop drains. */
public final class ProgressLane {
    public static final boolean ENABLED=!Boolean.getBoolean("dimensionalripper.disableProgressLane")
            && !Boolean.getBoolean("dimensionalripper.disableTerrainDecouple");
    static final boolean PRIORITY=Boolean.getBoolean("dimensionalripper.experimentalFullPriority");
    private static final long PERIOD=50_000_000L, GAP=5_000_000L;
    private static final int CAP=256;
    private final ConcurrentLinkedQueue<Registration> queue=new ConcurrentLinkedQueue<>();
    private final AtomicInteger size=new AtomicInteger();
    private final AtomicBoolean announced=new AtomicBoolean();
    private final AtomicBoolean send=new AtomicBoolean();
    private final AtomicInteger waiting=new AtomicInteger();
    private final LongSupplier clock;
    private final long budget;
    private final boolean direct;
    private volatile boolean closed;
    private long window, spent, last;
    private boolean started,draining,pressured;
    private int misses;
    private static final boolean ADAPTIVE=!Boolean.getBoolean("dimensionalripper.disableAdaptiveProgress");
    void pressure(boolean overloaded){pressured=ADAPTIVE && overloaded;}
    boolean allowProbe(long now,long lastService){
        return !ADAPTIVE || lastService==0 || now-lastService>=(pressured?25_000_000L:12_000_000L);
    }
    private long allowance(){
        return !pressured || fullPending()?budget:Math.min(budget,500_000L);
    }
    private final LongAdder mailbox=new LongAdder(), early=new LongAdder(), overflows=new LongAdder(),
            waited=new LongAdder();
    ProgressLane(){
        this(System::nanoTime,Math.clamp(Long.getLong("dimensionalripper.progressMicros",1250L),100L,4000L)*1000L,PRIORITY);
    }
    ProgressLane(LongSupplier clock,long budget,boolean direct){
        this.clock=clock;this.budget=budget;this.direct=direct;
    }

    /** The normal mailbox always gets this same object, including during shutdown or managedBlock. */
    final class Registration implements Runnable {
        private final AtomicReference<Runnable> action;
        private final long queuedAt=clock.getAsLong();
        Registration(Runnable job){action=new AtomicReference<>(job);waiting.incrementAndGet();}
        @Override public void run(){claim(false);}
        boolean claim(boolean priority){
            Runnable work=action.getAndSet(null);
            if(work==null)return false;
            if(waiting.decrementAndGet()==0)announced.set(false);
            waited.add(Math.max(0,clock.getAsLong()-queuedAt));
            if(priority)early.increment();else mailbox.increment();
            work.run();
            return true;
        }
        void cancel(){
            if(action.getAndSet(null)!=null && waiting.decrementAndGet()==0)announced.set(false);
        }
    }
    Registration wrap(Runnable job){return new Registration(job);}
    // This is called after successful mailbox submission, never before.
    boolean published(Registration r){
        if(closed || r.action.get()==null)return false;
        if(direct){
            for(int i=0;i<4;i++){
                var old=queue.peek();
                if(old==null || old.action.get()!=null || !queue.remove(old))break;
                size.decrementAndGet();
            }
            if(size.incrementAndGet()<=CAP){
                queue.add(r);
                if(closed && queue.remove(r))size.decrementAndGet();
            }else{size.decrementAndGet();overflows.increment();}
        }
        if(closed || announced.getAndSet(true))return false;
        if(!fullPending())announced.set(false);
        return true;
    }
    boolean markSend(){return !closed && !send.getAndSet(true);}
    void beginSend(){send.set(false);}
    boolean sendPending(){return send.get();}
    boolean fullPending(){return waiting.get()>0;}
    private boolean pump;
    void requestPump(){pump=true;}
    void serviced(){pump=false;}
    boolean pending(){return fullPending() || sendPending() || pump;}
    boolean due(long now){
        if(closed || draining || !pending())return false;
        if(!started)return true;
        long gap=GAP;
        if(ADAPTIVE && !fullPending()){
            if(pressured)gap=sendPending()?12_000_000L:25_000_000L;
            if(misses>=2)gap=Math.max(gap,20_000_000L);
        }
        return now-last>=gap && (now-window>=PERIOD || spent<allowance());
    }
    long begin(long now){
        if(!due(now))return 0;
        if(!started || now-window>=PERIOD){window=now;spent=0;}
        long remaining=allowance()-spent;
        if(remaining<=0)return 0;
        last=now;started=true;draining=true;
        return Math.min(pressured && !fullPending()?180_000L:350_000L,remaining);
    }
    void end(long now){end(now,true);}
    void end(long now,boolean useful){
        spent+=Math.max(0,now-last);draining=false;
        misses=useful?0:Math.min(2,misses+1);
    }
    int runReady(long until,BooleanSupplier live){
        int count=0;
        for(int i=0;i<32 && !closed && live.getAsBoolean() && clock.getAsLong()-until<0;i++){
            Registration r=queue.poll();
            if(r==null)break;
            size.decrementAndGet();
            if(r.claim(true))count++;
        }
        return count;
    }
    void close(){
        closed=true;
        while(queue.poll()!=null)size.decrementAndGet();
        send.set(false);
    }
    long[] counters(){return new long[]{mailbox.sum(),early.sum(),overflows.sum(),waited.sum()};}
}
