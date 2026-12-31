package dev.modzuozhi.core.dimthread;
public class Routes123 {
    public static void main(String[] args){
        TerrainPacing p=new TerrainPacing();
        UnloadBudget old=new UnloadBudget(), current=new UnloadBudget();
        int before=0,after=0,oldCalls=0,newCalls=0;
        long time=1;
        while(time<=60_000_000_000L){
            before++;
            if(old.allow(false,time))oldCalls++;
            if(time%50_000_000==1 || !p.canCoalesce(time)){
                after++;
                p.polled(time);
                if(current.allow(false,time,true))newCalls++;
            }
            time=Math.min(time+p.delay(false,true,false),(time/50_000_000+1)*50_000_000+1);
        }
        assert before==4805 && after>=1200 && after<1220;
        assert newCalls==60 && oldCalls==1801;
        System.out.println("PASS simulated 60s idle pump "+before+" -> "+after+" extra empty unload passes "+oldCalls+" -> "+newCalls);
        p.polled(time);
        assert p.canCoalesce(time+1) && !p.canCoalesce(time+50_000_000);
        p.scanned(time,true,false);
        assert !p.canCoalesce(time+1);
        p.scanned(time,false,false);
        p.delay(false,true,true);
        assert !p.canCoalesce(time+1);
        assert current.allow(true,time,true) && current.allow(true,time+1,true);
        assert !current.allow(false,time+25_000_000,true);
        assert current.allow(false,time+25_000_001,false);
        System.out.println("PASS demand overrides empty unload throttle, pressure restores short timer and idle guard expires");
    }
}
