package dev.modzuozhi.core.dimthread;

import java.util.concurrent.atomic.LongAdder;

/** The three slots are nested. Every change updates the same futures exposed to mods. */
public final class HolderMachine {
    public static boolean needsTask(int request,int ceiling,int running){
        return request>=0 && request<=ceiling && running<request;
    }
    public interface Slots {
        void modzuozhi$enter(int slot,Object map,java.util.concurrent.Executor executor);
        void modzuozhi$exit(int slot);
    }
    private static final LongAdder up=new LongAdder(),down=new LongAdder(),same=new LongAdder();
    public static void transition(int from,int to,Slots owner,Object map,java.util.concurrent.Executor executor) {
        if(from<0 || to<0 || from>3 || to>3)throw new IllegalArgumentException("invalid holder state");
        if(from==to){same.increment();return;}
        if(to>from){
            for(int i=from+1;i<=to;i++)owner.modzuozhi$enter(i,map,executor);
            up.increment();
        }else{
            for(int i=from;i>to;i--)owner.modzuozhi$exit(i);
            down.increment();
        }
    }
    static void reset(){up.reset();down.reset();same.reset();}
    static String report(){return "Holder 提升 "+up.sum()+"，降级 "+down.sum()+"，同级 "+same.sum();}
}
