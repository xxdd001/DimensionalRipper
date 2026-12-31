package dev.modzuozhi.core.dimthread;

import java.util.*;
import java.util.concurrent.atomic.LongAdder;

/**
 * A packet-drain-local index of player trackers. Bits follow the input snapshot order.
 * Any uncertain tracker remains in every result. No Level or connection survives the drain.
 */
public final class MoveGrid {
    // Only a negative decision may survive the drain. Never retain players or seenBy across callbacks.
    public static final class Admission {
        private long retry;
        private int weak,attempts;
        public boolean allow(long now){
            if(retry==0 || now-retry>=0)return true;
            bypass.increment();return false;
        }
        public void noGrid(long now){retry=now+100_000_000L;weak=attempts=0;}
        public boolean useful(int size,int retained,long now){
            attempts++;
            if((long)(size-retained)*16<size)weak++;
            if(attempts==16){
                if(weak>=15)noGrid(now);
                else weak=attempts=0;
            }
            return retained<size;
        }
    }
    public boolean active(){return active;}
    private static final LongAdder bypass=new LongAdder();
    private static final LongAdder built=new LongAdder(),small=new LongAdder(),dense=new LongAdder(),
            linked=new LongAdder(),used=new LongAdder(),invalid=new LongAdder();
    static void reset(){bypass.reset();built.reset();small.reset();dense.reset();linked.reset();used.reset();invalid.reset();}
    static String report(){return "移动网格 "+ENABLED+"，建表 "+built.sum()+"，查询 "+used.sum()+"，人数不足 "+small.sum()+
            "，跨度不足 "+dense.sum()+"，已有关系过多 "+linked.sum()+"，身份变化 "+invalid.sum()+"，低收益跳过 "+bypass.sum();}
    public interface Node {
        Object modzuozhi$player();
        Object modzuozhi$connection();
        double modzuozhi$x();
        double modzuozhi$z();
        int modzuozhi$radius();
        Set<?> modzuozhi$observers();
    }
    public static final boolean ENABLED=Boolean.getBoolean("dimensionalripper.experimentalMoveGrid");
    private static final ThreadLocal<MoveGrid> LOCAL=new ThreadLocal<>();
    public static void clear(){LOCAL.remove();}
    private final Object identity;
    private final Object[] entries;
    private final BitSet common=new BitSet();
    private final Map<Long,BitSet> buckets=new HashMap<>();
    private final IdentityHashMap<Object,BitSet> observers=new IdentityHashMap<>();
    private final IdentityHashMap<Object,Integer> players=new IdentityHashMap<>();
    private int reach;
    private boolean active;
    private static int cell(double x){return (int)Math.floor(x/128.0);}
    public static boolean crossed(double x,double z,double nextX,double nextZ){
        return cell(x)!=cell(nextX) || cell(z)!=cell(nextZ);
    }
    private static long key(int x,int z){return ((long)x<<32)|(z&0xffffffffL);}
    private MoveGrid(Object identity,Object[] trackers){
        this.identity=identity;
        this.entries=trackers;
        for(int i=0;i<entries.length;i++){
            if(!(entries[i] instanceof Node node) || node.modzuozhi$player()==null){
                common.set(i);continue;
            }
            int radius=node.modzuozhi$radius();
            Object player=node.modzuozhi$player();
            players.put(player,i);
            if(radius<0 || radius>1024 || node.modzuozhi$connection()==null){common.set(i);continue;}
            int x=cell(node.modzuozhi$x()),z=cell(node.modzuozhi$z());
            buckets.computeIfAbsent(key(x,z),k->new BitSet()).set(i);
            reach=Math.max(reach,1+(radius>>7));
        }
        // Dense crowds: avoid transposing a quadratic seenBy matrix.
        if(players.size()<64){small.increment();return;}
        if(buckets.size()<2 || !spread()){dense.increment();return;}
        long links=0;
        for(int i=0;i<entries.length;i++)if(!common.get(i)){
            Node node=(Node)entries[i];
            for(Object connection:node.modzuozhi$observers()){
                if(++links>Math.min(131072L,128L*players.size())){observers.clear();linked.increment();return;}
                observers.computeIfAbsent(connection,k->new BitSet()).set(i);
            }
        }
        built.increment();
        active=true;
    }
    private boolean spread(){
        int minX=Integer.MAX_VALUE,maxX=Integer.MIN_VALUE,minZ=Integer.MAX_VALUE,maxZ=Integer.MIN_VALUE;
        for(long packed:buckets.keySet()){
            int x=(int)(packed>>32),z=(int)packed;
            minX=Math.min(x,minX);maxX=Math.max(x,maxX);
            minZ=Math.min(z,minZ);maxZ=Math.max(z,maxZ);
        }
        return maxX-minX>reach || maxZ-minZ>reach;
    }
    public static MoveGrid acquire(Object snapshot,Collection<?> entries){
        MoveGrid grid=LOCAL.get();
        if(grid==null || grid.identity!=snapshot){
            grid=new MoveGrid(snapshot,entries.toArray());
            LOCAL.set(grid);
        }
        return grid;
    }
    public static void changed(Object player){
        MoveGrid grid=LOCAL.get();
        if(grid!=null && grid.active){
            Integer i=grid.players.get(player);
            if(i!=null)grid.common.set(i);
        }
    }
    public Object entry(int i){return entries[i];}
    public BitSet select(Object viewer,Object connection,double x,double z){
        if(!active || connection==null || !(Math.abs(x)<=3.1e7 && Math.abs(z)<=3.1e7))return null;
        Integer own=players.get(viewer);
        if(own==null){invalid.increment();return null;}
        Node self=(Node)entries[own];
        if(self.modzuozhi$connection()!=connection){invalid.increment();return null;}
        used.increment();
        // A mover crossing a cell or changing range stays visible to every later query.
        int cx=cell(x),cz=cell(z);
        BitSet home=buckets.get(key(cx,cz));
        if(home==null || !home.get(own) || self.modzuozhi$radius()<0)common.set(own);
        var bits=(BitSet)common.clone();
        bits.set(own);
        for(int a=cx-reach;a<=cx+reach;a++)for(int b=cz-reach;b<=cz+reach;b++){
            BitSet cell=buckets.get(key(a,b));
            if(cell!=null)bits.or(cell);
        }
        // Any pair that could have been established earlier must get an exit check.
        BitSet prior=observers.computeIfAbsent(connection,k->new BitSet());
        bits.or(prior);
        prior.or(bits);
        return bits;
    }
}
