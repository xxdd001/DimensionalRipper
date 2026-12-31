package dev.modzuozhi.core.dimthread;

/** One owner per dimension. World tick deadlines always take precedence over these delays. */
final class TerrainPacing {
    static final boolean ENABLED=!Boolean.getBoolean("dimensionalripper.disableIdleBackoff");
    static final boolean COALESCE=ENABLED && !Boolean.getBoolean("dimensionalripper.disableIdleCoalescing");
    private long lastPoll;
    void polled(long now){lastPoll=now;}
    boolean canCoalesce(long now){
        return COALESCE && quiet>=8 && !retry && lastPoll!=0 && now-lastPoll<50_000_000L;
    }
    private int quiet;
    private long lastScan;
    private boolean retry, roundRetry;
    long delay(boolean pending,boolean online,boolean active) {
        if(pending || active || !ENABLED && online){
            quiet=0;
            return pending?0:2_000_000L;
        }
        if(quiet<12)quiet++;
        if(quiet<=4)return 2_000_000L;
        if(quiet<=8)return 10_000_000L;
        if(online)return 16_000_000L;
        return quiet<12?20_000_000L:32_000_000L;
    }
    boolean shouldScan(long now,boolean demand,boolean partial){
        return !ENABLED || demand || partial || retry || lastScan==0 || now-lastScan>=50_000_000L;
    }
    void scanned(long now,boolean unsent,boolean partial){
        lastScan=now;
        roundRetry|=unsent;
        retry=roundRetry || partial;
        if(!partial)roundRetry=false;
    }
    boolean retry(){return retry;}
}
