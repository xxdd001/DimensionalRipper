package dev.modzuozhi.core.dimthread;
import java.util.*;
import java.util.function.Consumer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
public class EntityRun124 {
    static void tick(Entity[] entities,Consumer<Entity> action){
        EntityTickParallel.begin();
        for(Entity e:entities)EntityTickParallel.collect(null,action,e);
        EntityTickParallel.end();
    }
    static Entity[] make(Level level,int n){
        Entity[] list=new Entity[n];
        for(int i=0;i<n;i++)list[i]=new Entity(i,level);
        return list;
    }
    public static void main(String[] args){
        for(int size:new int[]{87,10000}){
            Entity[] entities=make(new Level(),size);
            Consumer<Entity> work=e->{long x=e.value;for(int i=0;i<60;i++) x=(x^(x>>>17))*123457L;e.value=x;e.count++;};
            int warm=size==87?1200:200,n=size==87?3000:500;
            for(int i=0;i<warm;i++)tick(entities,work);
            long before=FineGrainScheduler.completed();
            long[] times=new long[n];
            for(int i=0;i<n;i++){
                long start=System.nanoTime();
                tick(entities,work);
                times[i]=System.nanoTime()-start;
            }
            Arrays.sort(times);
            for(Entity e:entities)assert e.count==n+warm;
            assert FineGrainScheduler.activeSubTasks()==0;
            System.out.printf(Locale.ROOT,"PASS synthetic n=%d ticks=%d jobs=%d median=%.2f us p95=%.2f us%n",size,n,FineGrainScheduler.completed()-before,times[n/2]/1e3,times[n*95/100]/1e3);
        }
    }
}
