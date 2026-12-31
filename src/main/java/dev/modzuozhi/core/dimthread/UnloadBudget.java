package dev.modzuozhi.core.dimthread;

import java.util.concurrent.atomic.LongAdder;

/** Optional maintenance only. Vanilla tick, forced saves and closing remain unconditional. */
public final class UnloadBudget {
    public static final boolean ENABLED=!Boolean.getBoolean("dimensionalripper.disableUnloadBudget");
    private static final LongAdder skipped=new LongAdder(), busy=new LongAdder();
    private long last;
    private boolean started;
    public boolean allow(boolean queued,long now){
        return allow(queued,now,false);
    }
    public boolean allow(boolean queued,long now,boolean spare){
        // The normal world tick already has time to save. This timer covers extra passes only.
        if(queued || !started || now-last>=(spare?1_000_000_000L:25_000_000L)){
            last=now;started=true;
            if(queued)busy.increment();
            return true;
        }
        skipped.increment();return false;
    }
    static void reset(){skipped.reset();busy.reset();}
    static String report(){return "维护空闲跳过 "+skipped.sum()+"，有卸载需求 "+busy.sum();}
}
