package dev.modzuozhi.core.dimthread;

import java.util.concurrent.*;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;

/** Workers never wait on a connection or a world. Reserve capacity before copying palettes. */
public final class PacketWork {
    public interface Ready { CompletableFuture<Void> modzuozhi$encoded(); }
    public interface Section { short modzuozhi$count(); }
    public static final int THREADS=Math.clamp(Runtime.getRuntime().availableProcessors()/6,1,3);
    private static final Semaphore free=new Semaphore(THREADS*3);
    private static final LongAdder scheduled=new LongAdder(),done=new LongAdder(),errors=new LongAdder(),
            fallback=new LongAdder(),deferred=new LongAdder();
    private static final class Pool {
        static final ThreadPoolExecutor pool=new ThreadPoolExecutor(THREADS,THREADS,20,TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(THREADS*3),r->{
                    Thread t=new Thread(r,"dimensionalripper-chunk-wire");
                    t.setDaemon(true);t.setPriority(Thread.NORM_PRIORITY-1);return t;
                });
        static {pool.allowCoreThreadTimeOut(true);}
    }
    public static CompletableFuture<Void> tryEncode(Supplier<Runnable> capture){
        if(!free.tryAcquire()){fallback.increment();return null;}
        boolean accepted=false;
        try {
            Runnable job=capture.get();
            if(job==null){fallback.increment();return null;}
            var ready=new CompletableFuture<Void>();
            try {
                Pool.pool.execute(()->{
                    Throwable failure=null;
                    try{job.run();done.increment();}
                    catch(Throwable t){errors.increment();failure=t;}
                    finally{free.release();}
                    // Release first so a section completion can reserve the body job.
                    if(failure==null)ready.complete(null);
                    else ready.completeExceptionally(failure);
                });
            }catch(RejectedExecutionException rejected){fallback.increment();return null;}
            accepted=true; scheduled.increment();return ready;
        }finally{if(!accepted)free.release();}
    }
    public static void deferred(){deferred.increment();}
    static void reset(){scheduled.reset();done.reset();fallback.reset();errors.reset();deferred.reset();}
    static String report(){return "区块后台编码 提交 "+scheduled.sum()+"，完成 "+done.sum()+"，直通 "+fallback.sum()+
            "，异常 "+errors.sum()+"，网络延后 "+deferred.sum();}
}
