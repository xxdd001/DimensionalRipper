package dev.modzuozhi.mixin;
import dev.modzuozhi.core.dimthread.*;
import net.minecraft.server.level.ChunkMap;
import it.unimi.dsi.fastutil.longs.LongSet;
import org.spongepowered.asm.mixin.*;
import java.util.Queue;
import java.util.function.BooleanSupplier;

@Mixin(ChunkMap.class)
public abstract class UnloadBudgetMixin implements ChunkMaintenance.Demand {
    @Shadow @Final private LongSet toDrop;
    @Shadow @Final private Queue<Runnable> unloadQueue;
    @Unique private final UnloadBudget modzuozhi_unloadBudget=new UnloadBudget();
    @Override public boolean modzuozhi$maintain(BooleanSupplier budget,boolean spare){
        ChunkMap map=(ChunkMap)(Object)this;
        DistanceManagerLock lock=DistanceManagerLock.of(map.getDistanceManager());
        if(!lock.tryMaintenance())return false;
        try {
            if(!budget.getAsBoolean() || !modzuozhi_unloadBudget.allow(!toDrop.isEmpty() || !unloadQueue.isEmpty(),System.nanoTime(),spare))return false;
            ((ChunkMapUnloadInvoker)(Object)this).modzuozhi$processUnloads(budget);
            return true;
        } finally { lock.unlock(); }
    }
}
