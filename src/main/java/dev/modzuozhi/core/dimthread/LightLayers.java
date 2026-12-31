package dev.modzuozhi.core.dimthread;

import java.util.concurrent.*;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.IntSupplier;

/** At most one extra computation across all dimensions. No queued lighting work. */
public final class LightLayers {
    public static final boolean ENABLED=Boolean.getBoolean("dimensionalripper.experimentalLightLayers");
    private static final LongAdder parallel=new LongAdder(), fallbacks=new LongAdder();
    private static final class Worker {
        static final Executor POOL=new ThreadPoolExecutor(0,1,15L,TimeUnit.SECONDS,
                new SynchronousQueue<>(),r->{
                    Thread t=new Thread(r,"dimensionalripper-light-layer");
                    t.setDaemon(true);t.setPriority(Thread.NORM_PRIORITY-1);return t;
                });
    }
    private long next;
    private int shortRuns;
    public boolean eligible(long now){return next==0 || now-next>=0;}
    public int update(IntSupplier block,IntSupplier sky,IntSupplier vanilla){
        return update(Worker.POOL,block,sky,vanilla);
    }
    int update(Executor executor,IntSupplier block,IntSupplier sky,IntSupplier vanilla){
        var task=new CompletableFuture<Integer>();
        long start=System.nanoTime();
        try {
            executor.execute(()->{
                try {task.complete(sky.getAsInt());}
                catch(Throwable failure){task.completeExceptionally(failure);}
            });
        } catch(RejectedExecutionException full) {
            fallbacks.increment(); next=start+2_000_000L;
            return vanilla.getAsInt();
        }
        parallel.increment();
        // Mailbox must not publish post-update callbacks until BOTH layers stop mutating.
        int blocks;
        try {blocks=block.getAsInt();}
        catch(Throwable failure){
            try {task.join();}catch(Throwable second){if(second!=failure)failure.addSuppressed(second);}
            throw failure;
        }
        int result=blocks+task.join();
        long end=System.nanoTime();
        if(result<128 || end-start<100_000L){
            shortRuns=Math.min(6,shortRuns+1);
            next=end+(1_000_000L<<shortRuns);
        }else{shortRuns=0;next=0;}
        return result;
    }
    static void reset(){parallel.reset();fallbacks.reset();}
    static String report(){return "光照双层 "+ENABLED+"，并行 "+parallel.sum()+"，忙时回退 "+fallbacks.sum();}
}
