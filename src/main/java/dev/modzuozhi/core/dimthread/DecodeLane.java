package dev.modzuozhi.core.dimthread;

import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Redirect only new decode continuations. Never duplicate work or wait for a spare permit. */
public final class DecodeLane implements Executor {
    static final boolean ENABLED=!Boolean.getBoolean("dimensionalripper.disableDecodeLane");
    private final ThreadPoolExecutor terrain, conversion;
    private final int limit;
    private final AtomicInteger loans=new AtomicInteger();
    private final LongAdder assisted=new LongAdder(), fallback=new LongAdder(), delay=new LongAdder();

    DecodeLane(ThreadPoolExecutor terrain,ThreadPoolExecutor conversion,int capacity) {
        this.terrain=terrain;
        this.conversion=conversion;
        limit=Math.max(0,Math.min(capacity,conversion.getCorePoolSize()-1));
    }
    @Override public void execute(Runnable task) {
        if(limit>0 && terrain.getQueue().size()>=Math.max(1,terrain.getCorePoolSize()/2)
                && conversion.getQueue().isEmpty()
                && conversion.getActiveCount()<conversion.getCorePoolSize()-1 && acquire()) {
            long start=System.nanoTime();
            try {
                conversion.execute(()->{
                    try {
                        delay.add(System.nanoTime()-start);
                        assisted.increment();
                        task.run();
                    } finally { loans.decrementAndGet(); }
                });
                return;
            } catch(RejectedExecutionException rejected) {
                loans.decrementAndGet();
                fallback.increment();
            }
        }
        terrain.execute(task);
    }
    private boolean acquire() {
        int n=loans.get();
        return n<limit && loans.compareAndSet(n,n+1);
    }
    void reset(){assisted.reset();fallback.reset();delay.reset();}
    String report(){
        long n=assisted.sum();
        return "解码借用上限 "+limit+"，分流 "+n+"，拒绝回退 "+fallback.sum()
                +"，分流排队均值 "+(delay.sum()/Math.max(1,n)/1000)+" µs";
    }
}
