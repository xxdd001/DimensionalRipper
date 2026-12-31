package dev.modzuozhi.core.dimthread;

/** Only the owner may drain. A full poll starts every burst and rechecks distance/light. */
public final class ChunkPump {
    public interface Source { Object modzuozhi$processor(); }
    public interface Queue { boolean modzuozhi$runHead(); default boolean modzuozhi$queued(){return false;} }
    public static final int BURST = Math.clamp(Integer.getInteger("dimensionalripper.chunkBurst", 8),1,32);
    public int full, direct, empty, misses;
    private int left;
    public void begin(){ full=direct=empty=misses=left=0; }
    public boolean step(Queue queue,java.util.function.BooleanSupplier normal){
        if(left>0){
            left--;
            if(queue.modzuozhi$runHead()){direct++;return true;}
            misses++;
        }
        // Never interpret an empty task queue as an idle distance/light engine.
        full++;
        boolean work=normal.getAsBoolean();
        if(!work) empty++;
        left=work && queue!=null ? BURST-1 : 0;
        return work;
    }
}
