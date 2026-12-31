package dev.modzuozhi.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.modzuozhi.core.dimthread.DistanceManagerLock;
import net.minecraft.server.level.DistanceManager;
import net.minecraft.server.level.ServerChunkCache;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/** 同一把锁覆盖 runAllUpdates 和 runGenerationTasks，保持生成任务的领取和释放次序。 */
@Mixin(ServerChunkCache.class)
public abstract class ServerChunkCacheRunDistanceMixin implements DistanceManagerLock.Owner {
    @Shadow @Final private DistanceManager distanceManager;

    @Override
    public DistanceManagerLock modzuozhi_distanceLock() {
        return DistanceManagerLock.of(distanceManager);
    }

    @WrapMethod(method = "runDistanceManagerUpdates")
    private boolean modzuozhi_syncRunDistanceUpdates(Operation<Boolean> original) {
        DistanceManagerLock lock = modzuozhi_distanceLock();
        var stats = dev.modzuozhi.core.dimthread.PerfStats.owner();
        long start = stats == null ? 0 : System.nanoTime();
        lock.lock();
        try {
            return original.call();
        } finally {
            lock.unlock();
            if (stats != null) stats.distanceWorkNs.add(System.nanoTime() - start);
        }
    }

    @com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation(method = "move",
            at = @org.spongepowered.asm.mixin.injection.At(value = "INVOKE",
                    target = "Lnet/minecraft/server/level/ChunkMap;move(Lnet/minecraft/server/level/ServerPlayer;)V"),
            require = 0)
    private void modzuozhi_measureMove(net.minecraft.server.level.ChunkMap map,
            net.minecraft.server.level.ServerPlayer player, Operation<Void> original) {
        var stats = dev.modzuozhi.core.dimthread.PerfStats.owner();
        if (stats == null || !dev.modzuozhi.core.dimthread.PlayerPacketQueue.isExecuting()) {
            original.call(map, player);
            return;
        }
        long before = System.nanoTime();
        try { original.call(map, player); }
        finally {
            stats.moveNs.add(System.nanoTime() - before);
            stats.moves.increment();
        }
    }
}
