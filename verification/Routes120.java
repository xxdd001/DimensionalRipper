package dev.modzuozhi.core.dimthread;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

public class Routes120 {
    static void life() throws Exception {
        var life=new HolderLife();
        var queue=new ArrayDeque<Runnable>();
        var calls=new AtomicInteger();
        var a=new CompletableFuture<Boolean>();
        var first=life.promote(a,Boolean::booleanValue,queue::add,calls::incrementAndGet);
        a.complete(true);
        life.revoke();
        queue.remove().run();
        assert first.isCancelled() && calls.get()==0;
        var old=new CompletableFuture<Boolean>();
        life.promote(old,Boolean::booleanValue,queue::add,calls::incrementAndGet);
        var fresh=life.promote(CompletableFuture.completedFuture(true),Boolean::booleanValue,queue::add,calls::incrementAndGet);
        old.complete(true);
        queue.remove().run();
        assert queue.isEmpty() && fresh.isDone() && calls.get()==1;
        var no=life.promote(CompletableFuture.completedFuture(false),Boolean::booleanValue,queue::add,calls::incrementAndGet);
        assert no.isCancelled() && queue.isEmpty();
        System.out.println("PASS stale promotion before and after dispatch, downgrade, replacement, unloaded result");
        var save=new CompletableFuture<Void>();
        var send=new CompletableFuture<Void>();
        var barrier=HolderLife.fence(save,send);
        send.complete(null);assert !barrier.isDone();save.complete(null);assert barrier.isDone();
        var refs=new AtomicInteger(1);HolderLife.release(refs);
        try{HolderLife.release(refs);throw new AssertionError();}catch(IllegalStateException expected){}
        assert refs.get()==0;
        System.out.println("PASS dependency fence, refcount underflow protection");
        try(var pool=Executors.newFixedThreadPool(2)){
            for(int i=0;i<10000;i++){
                var slots=new AtomicReferenceArray<CompletableFuture<Integer>>(1);
                var pending=HolderLife.slot(slots,0);
                var actual=new CompletableFuture<Integer>();
                var claim=HolderLife.publish(slots,0,actual);
                var done=pool.submit(()->actual.complete(42));
                HolderLife.retire(slots,0,pending,-1);
                done.get();
                assert claim.join()==42 && pending.isDone() && slots.get(0).get(1,TimeUnit.SECONDS)==42;
            }
        }
        System.out.println("PASS 10000 request retirement vs completion races, no orphaned claims");
    }
    static void body()throws Exception{
        var sections=new CompletableFuture<Void>();
        var registry=new Object();var type=new Object();
        var thread=Thread.currentThread();
        var next=new AtomicInteger();
        var job=new PacketBody(registry,type,sections,()->{
            assert Thread.currentThread()!=thread && sections.isDone();
            next.incrementAndGet();return new byte[]{1,2,3,4};
        });
        assert next.get()==0 && job.peek(registry,type)==null;
        sections.complete(null);job.ready().get(3,TimeUnit.SECONDS);
        assert next.get()==1 && Arrays.equals(job.peek(registry,type),new byte[]{1,2,3,4});
        assert job.peek(new Object(),type)==null && job.peek(registry,new Object())==null;
        var failed=new PacketBody(registry,type,null,()->{throw new IllegalArgumentException();});
        failed.ready().get(3,TimeUnit.SECONDS);assert failed.peek(registry,type)==null;
        var upstream=new PacketBody(registry,type,CompletableFuture.failedFuture(new RuntimeException()),()->{throw new AssertionError();});
        assert upstream.ready().isCompletedExceptionally();
        System.out.println("PASS section-before-body, worker identity, registry and connection mismatch, failure fallback");
    }
    public static void main(String[] args)throws Exception{
        life();body();
        var memo=new ViewMemo();var view=new Object();
        memo.put(view,-1,2,true);assert memo.read(view,-1,2)==1 && memo.read(new Object(),-1,2)==-1;
        memo.put(view,63,2,false);assert memo.read(view,-1,2)==-1 && memo.read(view,63,2)==0;
        System.out.println("PASS immutable view key, collision, negative coordinates");
    }
}
