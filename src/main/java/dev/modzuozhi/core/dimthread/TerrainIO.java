package dev.modzuozhi.core.dimthread;

import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;

/** Move whole storage mailbox turns, never reorder commands inside one region store. */
public final class TerrainIO implements Executor {
    public interface Owner { void modzuozhi$bindTerrainIO(); }
    public static final boolean ENABLED=!Boolean.getBoolean("dimensionalripper.disableTerrainIO");
    private static final AtomicInteger ids=new AtomicInteger();
    private static final LongAdder bound=new LongAdder(), turns=new LongAdder(), spill=new LongAdder();
    private static final int WIDTH=Math.max(1,Math.min(4,Runtime.getRuntime().availableProcessors()/4));
    private static final ThreadPoolExecutor POOL=new ThreadPoolExecutor(WIDTH,WIDTH,30,TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(16),job->{
                Thread t=new Thread(job,"dimensionalripper-region-"+ids.incrementAndGet());
                t.setDaemon(true);t.setPriority(Thread.NORM_PRIORITY-1);return t;
            });
    static { POOL.allowCoreThreadTimeOut(true); }
    private final Executor original, region;
    private final BooleanSupplier enabled;
    private volatile boolean terrain;
    public TerrainIO(Executor original,BooleanSupplier enabled){this(original,enabled,POOL);}
    TerrainIO(Executor original,BooleanSupplier enabled,Executor region){
        this.original=original;this.region=region;this.enabled=enabled;
    }
    public void bind(){terrain=true;bound.increment();}
    @Override public void execute(Runnable task){
        if(terrain && enabled.getAsBoolean()){
            try {region.execute(task);turns.increment();return;}
            catch(RejectedExecutionException busy){spill.increment();}
        }
        original.execute(task);
    }
    static String report(){return "区块 IO 绑定 "+bound.sum()+"，独立执行 "+turns.sum()+"，原池分流 "+spill.sum();}
    static void reset(){turns.reset();spill.reset();}
}
