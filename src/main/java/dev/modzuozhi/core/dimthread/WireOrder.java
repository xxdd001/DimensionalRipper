package dev.modzuozhi.core.dimthread;

import java.util.ArrayDeque;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

/** Per-channel FIFO. All mutation is confined to its Netty event loop. */
public final class WireOrder {
    public interface Item {
        CompletableFuture<Void> ready();
        void write();
        void discard(Throwable reason);
    }
    private final ArrayDeque<Item> pending=new ArrayDeque<>();
    private boolean waiting,draining;
    private Throwable closed;
    private final Executor event;
    public WireOrder(Executor event){this.event=event;}
    public boolean idle(){return pending.isEmpty() && !draining && closed==null;}
    public int size(){return pending.size();}
    public void add(Item item){
        if(closed!=null){item.discard(closed);return;}
        pending.addLast(item);
        if(pending.size()>32768){
            close(new IllegalStateException("outbound chunk backlog limit"));
            return;
        }
        drain();
    }
    private void drain(){
        if(draining || waiting || closed!=null)return;
        draining=true;
        try {
            while(!pending.isEmpty()){
                Item head=pending.peekFirst();
                var ready=head.ready();
                if(ready!=null && !ready.isDone()){
                    waiting=true;
                    ready.orTimeout(10,java.util.concurrent.TimeUnit.SECONDS).whenComplete((v,t)->event.execute(()->{if(pending.peekFirst()==head){waiting=false;drain();}}));
                    return;
                }
                pending.removeFirst();
                try {
                    if(ready!=null)ready.join();
                    head.write();
                } catch(Throwable failure){
                    head.discard(failure);
                    close(failure);
                    return;
                }
            }
        }finally{draining=false;}
    }
    public void close(Throwable reason){
        if(closed!=null)return;
        closed=reason;
        while(!pending.isEmpty())pending.removeFirst().discard(reason);
    }
}
