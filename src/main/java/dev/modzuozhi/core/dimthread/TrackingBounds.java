package dev.modzuozhi.core.dimthread;

/** Negative tests only. Include both the replication base and the current position. */
public final class TrackingBounds {
    private TrackingBounds(){}
    // After 64 consecutive misses use the unmodified update for 192 pairs, then resample.
    public static boolean probe(int retained){return retained<64;}
    public static int retained(int previous){return (previous+1)&255;}
    public static boolean outside(double x,double z,double px,double pz,int range){
        if(range<0)return false;
        double dx=x-px, dz=z-pz;
        return dx*dx+dz*dz > (double)range*range;
    }
}
