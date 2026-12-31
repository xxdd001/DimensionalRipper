package dev.modzuozhi.core.dimthread;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import java.util.List;
public class Adaptive124 {
    static void boundaries(){
        Level own=new net.minecraft.server.level.ServerLevel();
        Thread owner=Thread.currentThread();
        for(int n:new int[]{32,33,128,129,87,10000,32,129}){
            Entity[] entries=EntityRun124.make(own,n);
            for(int tick=0;tick<12;tick++){
                int expected=tick+1;
                EntityRun124.tick(entries,e->{
                    assert e.level()==own;
                    e.count++; assert e.count==expected;
                    boolean worker=FineGrainScheduler.inSubTask();
                    if(n==32)assert !worker;
                    if(n>128 || n>32 && !EntityBatchPolicy.ENABLED)assert worker;
                    Runnable commit=()->{assert Thread.currentThread()==owner; e.commits++;};
                    if(worker)FineGrainScheduler.currentQueue().postWorld((net.minecraft.server.level.ServerLevel)own,commit);
                    else commit.run();
                });
                for(Entity e:entries)assert e.count==expected && e.commits==expected;
            }
        }
        EntityTickParallel.forget(own.dimension());
    }
    public static void main(String[] args) throws Exception{
        EntityBatchPolicy p=new EntityBatchPolicy();
        for(int i=0;i<6;i++){
            boolean direct=p.chooseDirect(87);
            assert direct==(i%2==1);
            p.observe(87,direct,direct?80_000:300_000);
        }
        assert p.chooseDirect(87);
        for(int i=0;i<96;i++)p.observe(87,true,80_000);
        assert !p.chooseDirect(87);
        p.observe(87,false,4_000_000);
        assert p.chooseDirect(87);
        p.observe(87,true,1_600_000);
        assert !p.chooseDirect(87);
        p.reset();
        for(int i=0;i<6;i++){
            boolean direct=p.chooseDirect(90);
            p.observe(90,direct,direct?600_000:200_000);
        }
        assert !p.chooseDirect(90);
        Level level=new Level();
        var small=EntityRun124.make(level,87);
        var large=EntityRun124.make(level,10000);
        var sample=PerfStats.beginSample(List.of(level.dimension()));
        var st=sample.stages(level.dimension());
        PerfStats.OWNER.set(st);
        Thread owner=Thread.currentThread();
        for(int j=0;j<250;j++){
            EntityRun124.tick(small,e->{
                e.count++;
                if(FineGrainScheduler.inSubTask()){
                    FineGrainScheduler.currentQueue().post(()->{assert Thread.currentThread()==owner;e.commits++;});
                }else e.commits++;
            });
        }
        for(Entity e:small)assert e.count==250 && e.commits==250;
        for(int j=0;j<12;j++){
            EntityTickParallel.setSharded(j%2==0);
            EntityRun124.tick(large,e->{assert FineGrainScheduler.inSubTask();e.count++;});
        }
        for(Entity e:large)assert e.count==12;
        assert st.fixedJobs.sum()==24 && st.shardJobs.sum()>0;
        small[0].removed=true;
        EntityTickParallel.setSharded(true);
        EntityRun124.tick(small,e->e.count++);
        assert small[0].count==250 && small[1].count==251;
        st.ticks.add(263);
        assert st.summary().contains("固定批量任务");
        assert FineGrainScheduler.activeSubTasks()==0;
        PerfStats.OWNER.remove();PerfStats.finishSample(sample);
        EntityTickParallel.forget(level.dimension());
        try(var pool=java.util.concurrent.Executors.newFixedThreadPool(3)){
            var a=pool.submit(Adaptive124::boundaries);
            var b=pool.submit(Adaptive124::boundaries);
            var c=pool.submit(Adaptive124::boundaries);
            a.get();b.get();c.get();
        }
        assert FineGrainScheduler.activeSubTasks()==0;
        System.out.println("PASS three concurrent worlds, 32/33/128/129 boundaries, slot reuse and owner commits");
        System.out.println("PASS policy, callbacks, removal, fixed/sharded switching and 10000 entities, adaptive="+EntityBatchPolicy.ENABLED);
    }
}
