package dev.modzuozhi.core.dimthread;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.LongAdder;

/** State belongs to one generation claim, never to a coordinate or a worker thread. */
public final class LayerMachine {
    public interface Port {
        default boolean modzuozhi$compatible(){return true;}
        boolean modzuozhi$cancelled();
        int modzuozhi$targetIndex();
        boolean modzuozhi$canLoad();
        void modzuozhi$dispatch(int index, boolean generate);
        CompletableFuture<?> modzuozhi$awaitLayer();
        void modzuozhi$release();
    }
    public static final boolean ENABLED=HolderLife.ENABLED || Boolean.getBoolean("dimensionalripper.experimentalLayerMachine") || Boolean.getBoolean("dimensionalripper.experimentalHolderMachine");
    private static final LongAdder advanced=new LongAdder(), yields=new LongAdder(), releases=new LongAdder();
    private static final CompletableFuture<Void> YIELD=CompletableFuture.completedFuture(null);
    public enum Phase { NEW, DISPATCH, WAIT, YIELDED, RELEASED, FAILED }
    private Phase phase=Phase.NEW;
    private int index=-1;
    private boolean generate, checked;
    public int index(){return index;}
    public boolean generating(){return generate;}
    public Phase phase(){return phase;}

    /** Called only by the single dimension drain. Even cancellation waits for borrowed holders. */
    public CompletableFuture<?> advance(Port port,boolean crowded) {
        if(phase==Phase.RELEASED)return null;
        if(phase==Phase.DISPATCH || phase==Phase.FAILED)throw new IllegalStateException("generation state "+phase);
        int burst=0;
        try {
            for(;;){
                phase=Phase.DISPATCH;
                CompletableFuture<?> wait=port.modzuozhi$awaitLayer();
                if(wait!=null){
                    phase=Phase.WAIT;
                    return wait;
                }
                if(port.modzuozhi$cancelled() || index==port.modzuozhi$targetIndex()){
                    phase=Phase.RELEASED;
                    port.modzuozhi$release();
                    releases.increment();
                    return null;
                }
                if(crowded && burst>=3){
                    phase=Phase.YIELDED;
                    yields.increment();
                    return YIELD;
                }
                // EMPTY is a narrow persisted-data probe. Missing neighbours require
                // the generation pyramid's wider EMPTY layer before advancing.
                int next=index+1;
                if(index==0 && !checked){
                    checked=true;
                    generate=!port.modzuozhi$canLoad();
                    if(generate)next=0;
                }
                port.modzuozhi$dispatch(next,generate);
                index=next;
                advanced.increment();
                burst++;
            }
        }catch(Throwable failure){
            phase=Phase.FAILED;
            throw failure;
        }
    }
    static void reset(){advanced.reset();yields.reset();releases.reset();}
    static String report(){return "分层状态机 "+ENABLED+"，派发 "+advanced.sum()+"，让出 "+yields.sum()+"，释放 "+releases.sum();}
}
