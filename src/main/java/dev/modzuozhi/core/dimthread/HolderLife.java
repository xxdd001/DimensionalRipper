package dev.modzuozhi.core.dimthread;

import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.Predicate;

/** No world objects here. Native future slots remain the single source of truth for external readers. */
public final class HolderLife {
    public static final boolean ENABLED=Boolean.getBoolean("dimensionalripper.experimentalHolderLife");
    private static final LongAdder confirmed=new LongAdder(),stale=new LongAdder(),started=new LongAdder(),
            failed=new LongAdder(),retired=new LongAdder();
    private final AtomicReference<CompletableFuture<Void>> token=new AtomicReference<>();
    public static void release(AtomicInteger claims){
        int old;
        do{
            old=claims.get();
            if(old<=0)throw new IllegalStateException("unbalanced generation release");
        }while(!claims.compareAndSet(old,old-1));
    }
    public void revoke(){
        var old=token.getAndSet(null);
        if(old!=null)old.cancel(false);
    }
    public <T> CompletableFuture<Void> promote(CompletableFuture<T> source,Predicate<T> usable,
            Executor owner,Runnable commit){
        var next=new CompletableFuture<Void>();
        var old=token.getAndSet(next);
        if(old!=null)old.cancel(false);
        source.whenComplete((result,error)->{
            if(error!=null){next.completeExceptionally(error);return;}
            if(token.get()!=next || next.isDone()){stale.increment();return;}
            if(!usable.test(result)){next.cancel(false);return;}
            try{
                owner.execute(()->{
                    if(!token.compareAndSet(next,null) || next.isDone()){stale.increment();return;}
                    try{commit.run();confirmed.increment();next.complete(null);}
                    catch(Throwable t){failed.increment();next.completeExceptionally(t);throw t;}
                });
            }catch(Throwable t){failed.increment();next.completeExceptionally(t);}
        });
        return next;
    }
    public static CompletableFuture<?> fence(CompletableFuture<?> prev,CompletableFuture<?> next){
        if(prev==next || next.state()==Future.State.SUCCESS)return prev;
        if(prev.state()==Future.State.SUCCESS)return next;
        return CompletableFuture.allOf(prev,next);
    }
    public static <T> CompletableFuture<T> slot(AtomicReferenceArray<CompletableFuture<T>> slots,int index){
        var existing=slots.get(index);
        while(existing==null){
            var created=new CompletableFuture<T>();
            existing=slots.compareAndExchange(index,null,created);
            if(existing==null)return created;
        }
        return existing;
    }
    public static <T> void retire(AtomicReferenceArray<CompletableFuture<T>> slots,int i,
            CompletableFuture<T> current,T unloaded){
        if(!current.isDone() && slots.compareAndSet(i,current,null)){
            if(!current.complete(unloaded)){
                // Completion won between the done check and detaching its slot.
                current.whenComplete((value,error)->{
                    while(true){
                        var destination=slot(slots,i);
                        if(error==null)destination.complete(value);else destination.completeExceptionally(error);
                        if(slots.get(i)==destination)return;
                    }
                });
            }
            retired.increment();
        }
    }
    // Actual work and the revocable demand are distinct. The task holds the generation
    // claim until work completes, even when the requester was unloaded in the meantime.
    public static <T> CompletableFuture<T> publish(AtomicReferenceArray<CompletableFuture<T>> slots,
            int index,CompletableFuture<T> work){
        started.increment();
        return work.whenComplete((value,error)->{
            if(error!=null)failed.increment();
            for(;;){
                var current=slot(slots,index);
                if(error!=null)current.completeExceptionally(error);else current.complete(value);
                if(slots.get(index)==current)return;
            }
        });
    }
    static void reset(){confirmed.reset();stale.reset();started.reset();failed.reset();retired.reset();}
    static String report(){return "独立生命周期 "+ENABLED+"，阶段 "+started.sum()+"，撤销需求 "+retired.sum()+
            "，确认 "+confirmed.sum()+"，丢弃过期 "+stale.sum()+"，错误 "+failed.sum();}
}
