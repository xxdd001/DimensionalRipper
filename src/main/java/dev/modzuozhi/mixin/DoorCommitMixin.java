package dev.modzuozhi.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.modzuozhi.core.dimthread.FineGrainScheduler;
import dev.modzuozhi.core.dimthread.PerfStats;
import dev.modzuozhi.core.dimthread.PostExecuteQueue;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;

/** Commit the whole mob action, including sounds, events and both halves, after workers finish. */
@Mixin(DoorBlock.class)
public abstract class DoorCommitMixin {
    @WrapMethod(method = "setOpen")
    private void modzuozhi_commitDoor(Entity actor, Level world, BlockState observed, BlockPos pos,
                                     boolean open, Operation<Void> original) {
        PostExecuteQueue queue = FineGrainScheduler.currentQueue();
        if (queue == null || !(world instanceof ServerLevel level) || !(actor instanceof Mob)) {
            original.call(actor, world, observed, pos, open);
            return;
        }
        BlockPos key = pos.immutable();
        PerfStats stats = PerfStats.current();
        if (stats != null) stats.doorRequests.increment();
        queue.postWorld(level, () -> {
            // Canonical state identity also invalidates a duplicate after the first successful write.
            if (actor.isRemoved() || actor.level() != level || !actor.isAlive()
                    || !level.hasChunkAt(key) || level.getBlockState(key) != observed) {
                if (stats != null) stats.doorSkipped.increment();
                return;
            }
            original.call(actor, level, observed, key, open);
        });
    }
}
