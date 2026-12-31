package dev.modzuozhi.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.modzuozhi.core.dimthread.FineGrainScheduler;
import dev.modzuozhi.core.dimthread.PerfStats;
import dev.modzuozhi.core.dimthread.PostExecuteQueue;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;

/** Keep the vanilla blockChanged and navigation checks together. Never merge state transitions. */
@Mixin(ServerLevel.class)
public abstract class BlockNotificationMixin {
    @WrapMethod(method = "sendBlockUpdated")
    private void modzuozhi_notifyAfterWorkers(BlockPos pos, BlockState before, BlockState after,
                                              int flags, Operation<Void> original) {
        PostExecuteQueue queue = FineGrainScheduler.currentQueue();
        if (queue == null) {
            original.call(pos, before, after, flags);
            return;
        }
        BlockPos key = pos.immutable();
        PerfStats stats = PerfStats.current();
        if (stats != null) stats.blockNotices.increment();
        queue.postWorld((ServerLevel) (Object) this, () -> original.call(key, before, after, flags));
    }
}
