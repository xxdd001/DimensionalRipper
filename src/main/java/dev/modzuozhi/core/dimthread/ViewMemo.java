package dev.modzuozhi.core.dimthread;

/** Exact, identity-keyed geometric membership. Never cache pairing, packet readiness or visibility. */
public final class ViewMemo {
    private final Object[] views=new Object[64];
    private final long[] coords=new long[64];
    private final boolean[] values=new boolean[64];
    public static int hash(int x,int z){return (x*31+z)&63;}
    public static long pair(int x,int z){return (long)x<<32 | (z&0xffffffffL);}
    public int read(Object view,int x,int z){
        int i=hash(x,z);
        return views[i]==view && coords[i]==pair(x,z)?(values[i]?1:0):-1;
    }
    public void put(Object view,int x,int z,boolean result){
        int i=hash(x,z);
        coords[i]=pair(x,z);views[i]=view;values[i]=result;
    }
}
