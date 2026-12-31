package dev.modzuozhi.core.dimthread;
import java.util.concurrent.atomic.AtomicLong;
public class Routes122 {
    public static void main(String[] args){
        TerrainPacing p=new TerrainPacing();
        int loops=0,scans=0;
        long now=1;
        while(now<=60_000_000_000L){
            loops++;
            if(p.shouldScan(now,false,false)){scans++;p.scanned(now,false,false);}
            now=Math.min(now+p.delay(false,true,false),(now/50_000_000+1)*50_000_000+1);
        }
        assert loops<5000 && scans<=1200;
        p.scanned(now,false,false);
        assert !p.shouldScan(now+1,false,false) && p.shouldScan(now+1,true,false) && p.shouldScan(now+1,false,true);
        assert p.shouldScan(now+50_000_000,false,false);
        p.scanned(now,true,true);
        p.scanned(now+1,false,false);
        assert p.retry();
        p.scanned(now+2,false,false);
        assert !p.retry();
        p.scanned(now,true,false);
        assert p.shouldScan(now+1,false,false);
        assert p.delay(true,true,false)==0 && p.delay(false,true,true)==2_000_000;
        System.out.println("PASS 60s simulated idle scheduling including tick deadlines: "+loops+" vs 30000, scan decisions "+scans+", immediate demand");
        PacketBody.Demand demand=new PacketBody.Demand();
        for(int i=0;i<74544;i++)assert !demand.admit();
        demand.consumed();
        for(int i=0;i<8;i++)assert demand.admit();
        assert !demand.admit();
        demand.consumed();assert demand.admit();
        System.out.println("PASS no speculative body work before consumer proof, bounded retries and recovery");
        MoveGrid.Admission grid=new MoveGrid.Admission();
        for(int i=0;i<16;i++)grid.useful(1000,996,now);
        assert !grid.allow(now+1) && grid.allow(now+100_000_000);
        now+=100_000_000;
        for(int i=0;i<100;i++)assert grid.useful(1000,100,now) && grid.allow(now);
        grid.noGrid(now);assert !grid.allow(now+1);
        System.out.println("PASS dense grid cooldown, expiry and high yield queries");
        int probes=0,state=0;
        for(int i=0;i<65536;i++){
            if(TrackingBounds.probe(state))probes++;
            state=TrackingBounds.retained(state);
        }
        assert probes==16384 && TrackingBounds.probe(state);
        System.out.println("PASS dense tracker precheck sampling and recovery");
        var clock=new AtomicLong(100);
        var lane=new ProgressLane(clock::get,1_250_000,true);
        lane.pressure(true);
        assert lane.markSend() && lane.begin(clock.get())==180_000;
        lane.end(clock.get()+180_000);
        clock.addAndGet(5_000_000);
        assert !lane.due(clock.get());
        var item=lane.wrap(()->{});
        assert lane.published(item) && lane.begin(clock.get())==350_000;
        assert lane.runReady(Long.MAX_VALUE,()->true)==1;
        System.out.println("PASS overloaded send backoff and FULL priority recovery");
    }
}
