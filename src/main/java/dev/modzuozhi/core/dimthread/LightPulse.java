package dev.modzuozhi.core.dimthread;

import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;

/** Post bounded nudges to the engine's own mailbox. No light data is accessed by timers. */
public final class LightPulse {
    public static final boolean ENABLED=!Boolean.getBoolean("dimensionalripper.disableLightPulse");
    private static final Executor FIRST=CompletableFuture.delayedExecutor(1,TimeUnit.MILLISECONDS);
    private static final Executor RETRY=CompletableFuture.delayedExecutor(4,TimeUnit.MILLISECONDS);
    private static final LongAdder requests=new LongAdder(), kicks=new LongAdder(), rejected=new LongAdder();
    private final AtomicLong generation=new AtomicLong();
    private final AtomicInteger pending=new AtomicInteger();
    private final AtomicBoolean scheduled=new AtomicBoolean();
    private final Executor mailbox,first,retry;
    private final Runnable kick;
    private final BooleanSupplier enabled;
    private volatile boolean closed;

    public LightPulse(Executor mailbox,Runnable kick,BooleanSupplier enabled) {
        this(mailbox,kick,enabled,FIRST,RETRY);
    }
    LightPulse(Executor mailbox,Runnable kick,BooleanSupplier enabled,Executor first,Executor retry) {
        this.mailbox=mailbox; this.kick=kick; this.enabled=enabled; this.first=first; this.retry=retry;
    }
    public void watch(CompletableFuture<?> future) {
        if(closed || future==null || future.isDone() || !enabled.getAsBoolean())return;
        requests.increment();
        pending.incrementAndGet();
        generation.incrementAndGet();
        future.whenComplete((v,error)->pending.decrementAndGet());
        if(scheduled.compareAndSet(false,true))post(0);
    }
    private boolean live(){return !closed && pending.get()>0;}
    private void post(int attempt) {
        long stamp=generation.get();
        try {
            (attempt==0?first:retry).execute(()->{
                if(!live()){release(stamp);return;}
                try { mailbox.execute(()->run(attempt,stamp)); }
                catch(RejectedExecutionException ex){reject();}
            });
        } catch(RejectedExecutionException ex){reject();}
    }
    private void reject(){scheduled.set(false);rejected.increment();}
    private void release(long stamp) {
        scheduled.set(false);
        // Don't lose requests racing the last check. An unchanged batch stops after three.
        if(generation.get()!=stamp && live() && scheduled.compareAndSet(false,true))post(0);
    }
    private void run(int attempt,long stamp) {
        boolean again=false;
        try {
            if(live() && enabled.getAsBoolean()) {
                kicks.increment();
                kick.run();
                again=attempt<2 && live();
            }
        } finally {
            if(again)post(attempt+1);
            else release(stamp);
        }
    }
    public void close(){closed=true;}
    public static void reset(){requests.reset();kicks.reset();rejected.reset();}
    public static String report(){
        return "光照主动推进 "+ENABLED+"，挂起 "+requests.sum()+"，邮箱检查 "+kicks.sum()+"，拒绝 "+rejected.sum();
    }
}
