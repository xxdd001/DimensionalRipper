package dev.modzuozhi.core.dimthread;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;

/** A complete wire body, without the connection's packet ID, compression or frame header. */
public final class PacketBody {
    public interface Owner extends PacketWork.Ready {
        void modzuozhi$prepareBody(Object registry,Object type);
        void modzuozhi$outbound(Demand demand);
    }
    // A real connection must first reach the network codec without a speculative body.
    // Outstanding attempts are bounded even if a downstream mod consumes the packet.
    public static final class Demand {
        private final java.util.concurrent.atomic.AtomicInteger unverified=new java.util.concurrent.atomic.AtomicInteger(8);
        public boolean admit(){
            for(;;){
                int n=unverified.get();
                if(n>=8){probes.increment();return false;}
                if(unverified.compareAndSet(n,n+1))return true;
            }
        }
        public void consumed(){unverified.set(0);}
    }
    private static final LongAdder probes=new LongAdder(),offered=new LongAdder();
    public static void offered(){offered.increment();}
    private static final LongAdder encoded=new LongAdder(),used=new LongAdder(),fallback=new LongAdder(),
            error=new LongAdder(),mismatch=new LongAdder();
    private final Object registry,type;
    private final CompletableFuture<Void> ready;
    private volatile byte[] bytes;
    public PacketBody(Object registry,Object type,CompletableFuture<Void> sections,Supplier<byte[]> encode){
        this.registry=registry;
        this.type=type;
        ready=sections==null?submit(encode):sections.thenCompose(ignored->submit(encode));
    }
    private CompletableFuture<Void> submit(Supplier<byte[]> encode){
        var job=PacketWork.tryEncode(()->()->{
            try {
                bytes=encode.get();
                encoded.increment();
            }catch(RuntimeException invalid){
                // A codec requiring event-loop context gets one normal write on the sender.
                error.increment();
            }
        });
        if(job!=null)return job;
        fallback.increment();
        return CompletableFuture.completedFuture(null);
    }
    public CompletableFuture<Void> ready(){return ready;}
    public byte[] peek(Object registry,Object type){
        var result=bytes;
        if(result==null)return null;
        if(this.registry!=registry || this.type!=type){mismatch.increment();return null;}
        used.increment();
        return result;
    }
    static void reset(){probes.reset();offered.reset();encoded.reset();used.reset();fallback.reset();error.reset();mismatch.reset();}
    static String report(){return "完整包体 候选 "+offered.sum()+"，出站探测 "+probes.sum()+"，编码 "+encoded.sum()+"，复用 "+used.sum()+"，忙时直通 "+fallback.sum()+
            "，编码回退 "+error.sum()+"，上下文不符 "+mismatch.sum();}
}
