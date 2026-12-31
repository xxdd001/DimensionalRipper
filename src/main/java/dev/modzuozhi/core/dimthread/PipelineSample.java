package dev.modzuozhi.core.dimthread;

import java.util.Locale;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** One dimension, one diagnostic window. Never retain player, future or level references. */
public final class PipelineSample {
    private static final int LIMIT=65536;
    private record Key(int sender,long pos) {}
    private final ConcurrentHashMap<Key,Long> views=new ConcurrentHashMap<>(),ready=new ConcurrentHashMap<>();
    private final LongAdder sent=new LongAdder(),dropped=new LongAdder(),cap=new LongAdder();
    private final Times viewToSend=new Times(), readyToSend=new Times(), light=new Times(),full=new Times();
    private final PerfStats owner;
    PipelineSample(PerfStats owner){this.owner=owner;}
    public static PipelineSample get(Object dimension) {
        PerfStats active=PerfStats.current();
        return active==null?null:active.stages(dimension).pipeline;
    }
    private void start(ConcurrentHashMap<Key,Long> map,Object sender,long pos){
        if(map.size()>=LIMIT){cap.increment();return;}
        map.putIfAbsent(new Key(System.identityHashCode(sender),pos),System.nanoTime());
    }
    public void view(Object sender,long pos){start(views,sender,pos);}
    public void mark(Object sender,long pos){start(ready,sender,pos);}
    public void finish(Object sender,long pos,boolean success){
        Key key=new Key(System.identityHashCode(sender),pos);
        Long a=views.remove(key),b=ready.remove(key);
        if(!success){dropped.increment();return;}
        sent.increment();
        long now=System.nanoTime();
        if(a!=null)viewToSend.add(now-a);
        if(b!=null)readyToSend.add(now-b);
    }
    public void observe(boolean isFull,CompletableFuture<?> work) {
        if(work==null)return;
        long start=System.nanoTime();
        Times times=isFull?full:light;
        work.whenComplete((v,e)->{
            if(PerfStats.current()!=owner)return;
            if(e==null)times.add(System.nanoTime()-start);
            else times.failed.increment();
        });
    }
    private static final class Times {
        static final int[] MS={1,2,5,10,20,50,100,200,500,1000,2000,5000,10000,20000};
        final AtomicLongArray bins=new AtomicLongArray(MS.length+1);
        final LongAdder total=new LongAdder(), failed=new LongAdder();
        void add(long ns){
            int i=0;
            while(i<MS.length && ns>MS[i]*1_000_000L)i++;
            bins.incrementAndGet(i);total.add(ns);
        }
        public String toString(){
            long count=0;
            for(int i=0;i<bins.length();i++)count+=bins.get(i);
            if(count==0)return "无完成样本，失败或取消 "+failed.sum();
            long target=(count*95+99)/100;
            int i=0;
            while(i<MS.length && (target-=bins.get(i))>0)i++;
            String p=i<MS.length?"≤"+MS[i]:">20000";
            return String.format(Locale.ROOT,"%d 项，均值 %.2f ms，P95 %s ms，失败或取消 %d",count,total.sum()/1e6/count,p,failed.sum());
        }
    }
    String report(double seconds){
        return String.format(Locale.ROOT,"%n区块发送返回 %d，%.2f 个/秒，撤销 %d，容量跳过 %d",
                sent.sum(),sent.sum()/Math.max(0.001,seconds),dropped.sum(),cap.sum())
            +"\n视野请求至发送返回 "+viewToSend+"\n标记待发至发送返回 "+readyToSend
            +"\n光照步骤返回后等待 "+light+"\nFULL 步骤返回后等待 "+full;
    }
}
