package dev.modzuozhi.core.dimthread;

import java.util.concurrent.atomic.LongAdder;

/** Per-loop round robin. At most one visit per binding in a round, even across slices. */
final class SendWindow {
    static final boolean ENABLED=!Boolean.getBoolean("dimensionalripper.disableSendWindow");
    private static final LongAdder cuts=new LongAdder(),continuations=new LongAdder();
    private Object snapshot;
    private int next, remaining;
    private long due;

    boolean due(long now){return due==0 || now-due>=0;}
    void begin(Object view,int length){
        if(!ENABLED || snapshot!=view || remaining==0){
            remaining=length;
            if(!ENABLED || next>=length) next=0;
        } else continuations.increment();
        snapshot=view;
    }
    boolean hasNext(){return remaining!=0;}
    int take(int length) {
        int at=next;
        if(++next==length)next=0;
        remaining--;
        return at;
    }
    void finish(long start,boolean pressure) {
        boolean partial=remaining>0;
        if(partial)cuts.increment();
        if(!partial || !ENABLED)snapshot=null;
        due=start+(partial && ENABLED && !pressure ? 1_000_000L : 5_000_000L);
    }
    void release(){snapshot=null;remaining=0;}
    static void reset(){cuts.reset();continuations.reset();}
    static String report(){return "发送轮转 "+ENABLED+"，预算中断 "+cuts.sum()+"，断点续发 "+continuations.sum();}
}
