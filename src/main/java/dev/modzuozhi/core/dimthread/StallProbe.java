package dev.modzuozhi.core.dimthread;

import dev.modzuozhi.ModZuozhi;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** No per-chunk instrumentation. A single delayed check per active server. */
public final class StallProbe {
    private static final boolean ENABLED = !Boolean.getBoolean("dimensionalripper.disableStallProbe");
    private static final AtomicReference<StallProbe> CURRENT = new AtomicReference<>();
    private final Thread owner;
    private volatile long last;
    private long sampled;
    private StallProbe(Thread owner,long now) { this.owner=owner; last=now; }

    public static void beat() {
        if (!ENABLED) return;
        Thread thread=Thread.currentThread();
        StallProbe active=CURRENT.get();
        if (active!=null && active.owner==thread) {
            active.last=System.nanoTime();
            return;
        }
        StallProbe probe=new StallProbe(thread,System.nanoTime());
        CURRENT.set(probe);
        probe.schedule();
    }

    public static void stop() {
        StallProbe probe=CURRENT.get();
        if(probe!=null && probe.owner==Thread.currentThread()) CURRENT.compareAndSet(probe,null);
    }

    private void schedule() {
        CompletableFuture.delayedExecutor(2,TimeUnit.SECONDS).execute(this::check);
    }

    private void check() {
        if(CURRENT.get()!=this) return;
        if(!owner.isAlive()){ CURRENT.compareAndSet(this,null);return; }
        try {
            long stamp=last;
            long elapsed=System.nanoTime()-stamp;
            if(elapsed<5_000_000_000L || sampled==stamp || DimThreadCore.MANAGER.isClientPaused()) return;
            sampled=stamp;
            StringBuilder out=new StringBuilder("[DR-Stall] 主线程 tick 间隔已达 ")
                    .append(elapsed/1_000_000).append(" ms");
            append(out,owner,owner.getStackTrace());
            int budget=16;
            for(var entry:Thread.getAllStackTraces().entrySet()){
                Thread t=entry.getKey();
                if(t!=owner && t.getName().startsWith("dimensionalripper")
                        && t.getState()!=Thread.State.TIMED_WAITING) {
                    append(out,t,entry.getValue());
                    if(--budget==0)break;
                }
            }
            ModZuozhi.LOGGER.warn("{}",out);
        } finally {
            if(CURRENT.get()==this) schedule();
        }
    }
    private static void append(StringBuilder out, Thread t, StackTraceElement[] frames) {
        out.append("\n").append(t.getName()).append(' ').append(t.getState());
        for(int i=0;i<Math.min(32,frames.length);i++)out.append("\n  at ").append(frames[i]);
    }
}
