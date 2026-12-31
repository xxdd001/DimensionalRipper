package dev.modzuozhi.core.dimthread;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;

/** Owner manages cursor and invalidation. Worker sees only packed coordinates. */
public final class SendPlan {
    public static final boolean ENABLED=!Boolean.getBoolean("dimensionalripper.disableSendPlan");
    private static final LongAdder submitted=new LongAdder(), used=new LongAdder(), busy=new LongAdder(), stale=new LongAdder();
    private static final class Worker {
        static final Executor POOL=new ThreadPoolExecutor(0,1,20,TimeUnit.SECONDS,new SynchronousQueue<>(),job->{
            Thread t=new Thread(job,"dimensionalripper-send-plan");t.setDaemon(true);
            t.setPriority(Thread.NORM_PRIORITY-2);return t;
        });
    }
    private static final java.util.concurrent.Semaphore SLOTS=new java.util.concurrent.Semaphore(1);
    private CompletableFuture<long[]> result;
    private long center, retryAt;
    private int cursor;
    private volatile long revision;
    private long planned;

    public void changed(){revision++;}
    private void drop(){result=null;cursor=0;}
    public void invalidate(){ drop();retryAt=System.nanoTime()+5_000_000L; }
    public void prepare(long pos,int size,Supplier<long[]> snapshot) {
        if(size>=128 && size<=8192)prepare(pos,size,snapshot,Worker.POOL);
    }
    void prepare(long pos,int size,Supplier<long[]> snapshot,Executor worker){
        if(size<128 || size>8192 || (retryAt!=0 && System.nanoTime()-retryAt<0))return;
        if(result!=null){
            if(!result.isDone())return;
            drop();
        }
        if(!SLOTS.tryAcquire()){busy.increment();invalidate();return;}
        boolean accepted=false;
        try {
            long stamp=revision;
            long[] keys=snapshot.get();
            if(keys.length!=size || stamp!=revision)return;
            var future=new CompletableFuture<long[]>();
            try {
                worker.execute(()->{
                    try {future.complete(sort(keys,pos));}
                    catch(Throwable e){future.completeExceptionally(e);}
                    finally{SLOTS.release();}
                });
                accepted=true;
                submitted.increment();result=future;center=pos;planned=stamp;cursor=0;
            }catch(RejectedExecutionException ex){busy.increment();invalidate();}
        } finally {if(!accepted)SLOTS.release();}
    }
    public long[] ready(long pos,int size,int quota) {
        if(result==null || !result.isDone())return null;
        if(pos!=center || planned!=revision || result.isCompletedExceptionally()){
            stale.increment();drop();return null;
        }
        long[] keys=result.getNow(null);
        if(keys==null || keys.length-cursor!=size || quota<1 || quota>=size){
            drop();return null;
        }
        return keys;
    }
    public int cursor(){return cursor;}
    public void consumed(int count){cursor+=count;used.add(count);}
    static long[] sort(long[] keys,long center){
        long[] ranked=new long[keys.length];
        for(int i=0;i<keys.length;i++){
            long x=(long)(int)keys[i]-(int)center,z=(keys[i]>>32)-(center>>32);
            long distance=Math.abs(x)>46340 || Math.abs(z)>46340?Integer.MAX_VALUE:
                    Math.min(Integer.MAX_VALUE,x*x+z*z);
            ranked[i]=(distance<<32)|(i&0xffffffffL);
        }
        Arrays.sort(ranked);
        for(int i=0;i<ranked.length;i++)ranked[i]=keys[(int)ranked[i]];
        return ranked;
    }
    static void reset(){submitted.reset();used.reset();busy.reset();stale.reset();}
    static String report(){return "后台发送计划 "+submitted.sum()+"，选出区块 "+used.sum()+"，过期 "+stale.sum()+"，忙时直通 "+busy.sum();}
}
